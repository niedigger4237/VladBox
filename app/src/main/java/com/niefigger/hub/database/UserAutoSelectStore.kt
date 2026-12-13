package com.niefigger.hub.database

import com.niefigger.hub.bg.root.RootBootInputs
import java.util.UUID
import java.util.concurrent.Callable

/** Internal staging only. No outbound, intent, public backup decoder or generic profile writer. */
internal object UserAutoSelectStore {
    private val db get() = HubDatabase.instance
    private val dao get() = db.userAutoSelectDao()

    private fun <T> write(block: () -> T): T = RouteProfiles.withDependencyFence {
        RootBootInputs.fenceTransaction { db.runInTransaction(Callable { block() }) }
    }

    private fun snapshot(sourceId: Long, identify: Set<Long>? = emptySet()): UserSelectionSnapshot {
        check(db.inTransaction())
        val source = requireNotNull(HubDatabase.groupDao.getById(sourceId))
        val rows = HubDatabase.proxyDao.getByGroup(sourceId)
        for (row in rows) {
            if (row.uuid.isEmpty() && (identify == null || row.id in identify)) {
                val key = UUID.randomUUID().toString()
                check(dao.identify(sourceId, row.id, key) == 1)
                row.uuid = key
            }
        }
        return UserSelectionSnapshot(source, rows)
    }

    /** One-time lazy backfill of legacy empty UUIDs. No credential or routing field is written. */
    fun candidates(sourceId: Long) = write { snapshot(sourceId, identify = null) }

    fun create(sourceId: Long, definition: UserAutoSelect, destinationId: Long): UUID = write {
        val key = UUID.randomUUID()
        require(definition.members.none { it.choice == UserChoice.AUTOMATIC })
        requireCurrent(snapshot(sourceId), definition, key)
        check(dao.insert(UserAutoSelectRow(uuid = key.toString(), sourceId = sourceId,
            revision = 1, definition = definition.encode())) > 0)
        attachWithinTransaction(key, destinationId)
        key
    }

    fun linkedSources(): Map<Long, Long> = readSnapshot {
        dao.all().mapNotNull { row ->
            val id = row.logicalId ?: return@mapNotNull null
            id to (row.sourceId ?: return@mapNotNull null)
        }.toMap()
    }

    class LinkedProfiles(val links: Map<Long, Long>, val owners: List<ProxyEntity>, val stored: List<ProxyEntity>)

    fun linkedProfiles(source: Long? = null) = readSnapshot {
        val attached = dao.all()
            .filter { it.logicalId != null && it.sourceId != null }.associateBy { requireNotNull(it.logicalId) }
        val owners = attached.keys.chunked(500).flatMap { HubDatabase.proxyDao.getEntities(it) }
            .filter { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT && it.uuid == attached[it.id]?.uuid }
            .sortedBy { it.id }
        val links = owners.associate { it.id to requireNotNull(attached.getValue(it.id).sourceId) }
        for (id in attached.keys - links.keys) com.niefigger.hub.util.logging.Logs.w(
            "UI_PROJECTION_MISSING sourceId=${attached.getValue(id).sourceId} logicalId=$id")
        LinkedProfiles(links, owners, source?.let(HubDatabase.proxyDao::getByGroup).orEmpty())
    }

    fun markDeleted(profiles: List<ProxyEntity>) {
        check(db.inTransaction())
        for (profile in profiles.filter { it.type == ProxyEntity.TYPE_USER_AUTO_SELECT }) {
            val source = dao.find(profile.uuid)?.sourceId?.let { HubDatabase.groupDao.getById(it) } ?: continue
            val sub = source.subscription ?: continue
            if (sub.generalSelection == profile.uuid) {
                sub.generalSelection = ""
                sub.selectionMode = SelectionDefaults.OFF
                HubDatabase.groupDao.updateGroup(source)
            }
        }
    }

    /** Only a verified owner can suppress creation. Never adopt a similarly named profile. */
    fun validatedGeneral(source: ProxyGroup): ProxyEntity? {
        check(db.inTransaction())
        val sub = requireNotNull(source.subscription)
        val key = sub.generalSelection
        if (key.isEmpty()) return null
        val row = dao.find(key)
        val profile = row?.takeIf { it.sourceId == source.id }?.logicalId?.let(HubDatabase.proxyDao::getById)
        if (profile?.uuid == key && profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT) return profile
        sub.generalSelection = ""
        return null
    }

    /** A missing automatic cohort may be rebuilt from this source only. Never approve
     * changed identities or override manual membership, exclusions or disabled expansion. */
    fun recoverMissingGeneral(source: ProxyGroup): Boolean {
        check(db.inTransaction())
        val profile = validatedGeneral(source) ?: return false
        val owner = requireNotNull(dao.find(profile.uuid))
        val previous = UserAutoSelect.decode(owner.definition)
        if (!previous.policy.includeNew || previous.members.any { it.choice != UserChoice.AUTOMATIC }) return false
        val current = snapshot(source.id, identify = null)
        if (!current.resolve(previous).states.values.all { it == UserMemberState.MISSING }) return false
        val members = current.automaticMembers(previous.policy)
        if (members.size !in 2..UserAutoSelect.MAX_MEMBERS) return false
        val repaired = previous.copy(members = members)
        try {
            repaired.validate()
        } catch (_: IllegalArgumentException) {
            return false
        }
        replace(owner, repaired)
        return true
    }

    fun hasSubscribers(sourceId: Long): Boolean {
        check(db.inTransaction())
        return dao.subscribers(sourceId).isNotEmpty()
    }

    /** Read only this source, after the physical mutation. Neither a name nor a saved
     * marker is proof that a logical profile can actually use the refreshed rows. */
    fun cleanupReplacement(source: ProxyGroup): Pair<Long, Int> {
        check(db.inTransaction())
        val rows = HubDatabase.proxyDao.getByGroup(source.id)
        for (key in dao.subscribers(source.id)) {
            val owner = dao.find(key) ?: continue
            if (owner.sourceId != source.id) continue
            val profile = owner.logicalId?.let(HubDatabase.proxyDao::getById) ?: continue
            if (profile.type != ProxyEntity.TYPE_USER_AUTO_SELECT || profile.uuid != key) continue
            val destination = HubDatabase.groupDao.getById(profile.groupId) ?: continue
            val resolved = try {
                UserRuntimePlan.resolve(profile, owner, destination, source, rows)
            } catch (_: IllegalArgumentException) { continue }
            if (resolved.sourceId == source.id && resolved.dependencies.isNotEmpty())
                return profile.id to resolved.dependencies.size
        }
        throw SelectionRetry(SelectionFailure.NO_USABLE_REPLACEMENT)
    }

    /** Called after applying physical rows, before committing the same Room transaction. */
    fun reconcile(source: ProxyGroup, decision: SelectionDecision, recovered: Boolean = false): ImportedSelection? {
        check(db.inTransaction())
        val settings = requireNotNull(source.subscription)
        if (!recovered && !decision.create) return null
        var reason = SelectionFailure.OWNER_CREATION_FAILED
        try {
            val result = if (decision.create) createGeneral(source) else null
            reason = SelectionFailure.RUNTIME_VALIDATION_FAILED
            val owner = requireNotNull(dao.find(settings.generalSelection))
            require(owner.sourceId == source.id)
            val entity = requireNotNull(HubDatabase.proxyDao.getById(requireNotNull(owner.logicalId)))
            require(entity.uuid == owner.uuid)
            resolveCurrent(entity)
            return result
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { throw SelectionRetry(reason) }
    }

    fun createGeneralNow(sourceId: Long): ImportedSelection = write {
        val source = requireNotNull(HubDatabase.groupDao.getById(sourceId))
        val settings = requireNotNull(source.subscription)
        if (validatedGeneral(source) != null) return@write ImportedSelection(ImportOutcome.EXISTS)
        val model = snapshot(sourceId, identify = null).automaticMembers(SelectionImport().policy())
        if (model.size < 2) return@write ImportedSelection(ImportOutcome.EMPTY)
        if (model.size > UserAutoSelect.MAX_MEMBERS) return@write ImportedSelection(ImportOutcome.LIMIT)
        val result = createGeneral(source)
        resolveCurrent(requireNotNull(result.profile))
        HubDatabase.groupDao.updateGroup(source)
        result
    }

    private fun createGeneral(source: ProxyGroup): ImportedSelection {
        val groups = HubDatabase.groupDao
        val sub = requireNotNull(source.subscription)
        require(sub.generalSelection.isEmpty())
        val request = SelectionImport(includeNew = true, alongsideProvider = true)
        val model = UserAutoSelect(request.policy(), snapshot(source.id, identify = null).automaticMembers(request.policy()))
        require(model.members.size in 2..UserAutoSelect.MAX_MEMBERS)
        val existing = request.destination(groups.allGroups())
        val target = existing ?: ProxyGroup(name = "Auto Select").also {
            com.niefigger.hub.data.group.GroupPersistence.create(it, groups::nextOrder, groups::createGroup)
        }
        val key = UUID.randomUUID()
        check(dao.insert(UserAutoSelectRow(uuid = key.toString(), sourceId = source.id,
            revision = 1, definition = model.encode())) > 0)
        val id = attachWithinTransaction(key, target.id)
        val profile = requireNotNull(HubDatabase.proxyDao.getById(id))
        profile.selectionName = "Auto Select"
        sub.generalSelection = key.toString()
        check(HubDatabase.proxyDao.updateProxy(profile) == 1)
        return ImportedSelection(ImportOutcome.CREATED, profile, target.takeIf { existing == null }, model.members.size)
    }

    /** Explicit promotion only. Dormant v8 rows are never auto-published on upgrade. */
    fun attach(key: UUID, destinationId: Long): Long = write { attachWithinTransaction(key, destinationId) }

    private fun attachWithinTransaction(key: UUID, destinationId: Long): Long {
        val row = requireNotNull(dao.find(key.toString()))
        require(row.logicalId == null && row.tx >= 0 && row.rx >= 0)
        val destination = requireNotNull(HubDatabase.groupDao.getById(destinationId))
        require(destination.type == com.niefigger.hub.GroupType.BASIC &&
            destination.frontProxy <= 0 && destination.landingProxy <= 0)
        requireCurrent(snapshot(requireNotNull(row.sourceId)), UserAutoSelect.decode(row.definition), key)
        val entity = ProxyEntity(groupId = destinationId, type = ProxyEntity.TYPE_USER_AUTO_SELECT,
            uuid = key.toString(), tx = row.tx, rx = row.rx,
            userOrder = HubDatabase.proxyDao.nextOrder(destinationId) ?: 1L)
        val id = HubDatabase.proxyDao.addProxy(entity)
        check(id > 0 && dao.attach(row.uuid, id) == 1)
        return id
    }

    private fun requireCurrent(snapshot: UserSelectionSnapshot, definition: UserAutoSelect, key: UUID) {
        require(definition.members.none { it.uuid == key })
        val eligible = snapshot.eligible().values.toSet()
        require(definition.members.all { it.uuid in eligible })
        val state = snapshot.resolve(definition)
        require(!state.empty && state.states.values.all {
            it == UserMemberState.PRESENT || it == UserMemberState.EXCLUDED
        })
    }

    data class View(val row: UserAutoSelectRow, val model: UserAutoSelect, val resolution: UserResolution?)

    /** Null resolution denotes an orphan or a source that now uses a selector or proxy hops. */
    private fun <T> readSnapshot(block: () -> T): T = db.runInTransaction(Callable { block() })

    fun totals(id: Long, uuid: String) = dao.totals(id, uuid, ProxyEntity.TYPE_USER_AUTO_SELECT)

    fun credit(profile: ProxyEntity, rx: Long, tx: Long): Int {
        require(profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT && rx >= 0 && tx >= 0)
        return dao.credit(profile.id, profile.uuid, profile.type, rx, tx)
    }

    fun runtime(profile: ProxyEntity): UserRuntimePlan = readSnapshot { resolveCurrent(profile) }

    private fun resolveCurrent(profile: ProxyEntity): UserRuntimePlan {
        val current = requireNotNull(HubDatabase.proxyDao.getById(profile.id))
        require(current.uuid == profile.uuid && current.groupId == profile.groupId &&
            current.type == profile.type)
        val owner = requireNotNull(dao.find(current.uuid))
        val source = requireNotNull(owner.sourceId)
        return UserRuntimePlan.resolve(current, owner,
            requireNotNull(HubDatabase.groupDao.getById(current.groupId)),
            requireNotNull(HubDatabase.groupDao.getById(source)),
            HubDatabase.proxyDao.getByGroup(source))
    }

    fun matches(digests: Map<Long, String>, validation: SelectionValidation? = null): Boolean {
        if (digests.isEmpty()) return true
        return try {
            readSnapshot {
                digests.all { (id, expected) ->
                    fun resolve() = resolveCurrent(requireNotNull(HubDatabase.proxyDao.getById(id))).digest
                    if (validation == null) resolve() == expected else {
                        val digest = java.security.MessageDigest.getInstance("SHA-256")
                        dao.ownerInputs(id).selectionStamp(digest)
                        dao.sourceInputs(id).selectionStamp(digest)
                        validation.matches(id, expected, digest.digest(), ::resolve)
                    }
                }
            }
        } catch (_: Exception) { false }
    }

    fun read(key: UUID): View = readSnapshot {
        val row = requireNotNull(dao.find(key.toString()))
        val model = UserAutoSelect.decode(row.definition)
        require(row.revision > 0 && model.members.none { it.uuid == key })
        val resolution = row.sourceId?.let { source ->
            try { snapshot(source).resolve(model) } catch (_: IllegalArgumentException) { null }
        }
        View(row, model, resolution)
    }

    fun form(id: Long, requested: Long? = null): SelectionForm = write {
        val entity = if (id == 0L) null else requireNotNull(HubDatabase.proxyDao.getById(id)).also {
            require(it.type == ProxyEntity.TYPE_USER_AUTO_SELECT)
        }
        val owner = entity?.let { UUID.fromString(it.uuid) }
        val row = owner?.let { requireNotNull(dao.find(it.toString())).also { r -> require(r.logicalId == id) } }
        val sources = sources()
        val source = row?.sourceId ?: requested?.takeIf { key -> sources.any { it.id == key } }
        val destinations = HubDatabase.groupDao.allGroups().filter {
            it.type == com.niefigger.hub.GroupType.BASIC && it.frontProxy <= 0 && it.landingProxy <= 0
        }.map { SelectionSource(it.id, it.name.orEmpty()) }
        val lines = if (source == null || sources.none { it.id == source }) emptyList() else {
            val candidates = snapshot(source, identify = null).choices().associateBy { it.id }
            val rows = HubDatabase.proxyDao.getByGroup(source)
            val counts = rows.groupingBy { UserSelectionSnapshot.identity(it.uuid) }.eachCount()
            rows.map { profile ->
                val key = UserSelectionSnapshot.identity(profile.uuid)
                val candidate = candidates[profile.id]
                val bean = runCatching { profile.requireBean() }.getOrNull()
                val block = when {
                    candidate != null -> null
                    counts[key] != 1 -> SelectionBlock.DUPLICATE
                    com.niefigger.hub.subscription.http.SubscriptionPayloadShape.isLoopback(
                        bean?.serverAddress.orEmpty()) -> SelectionBlock.LOOPBACK
                    else -> SelectionBlock.INCOMPATIBLE
                }
                SelectionLine(profile.id, safeSelectionLabel(bean?.name.orEmpty()),
                    runCatching { profile.protocolDetails().protocol }.getOrDefault("—"), candidate, block, key)
            }
        }
        SelectionForm(id, owner, entity?.displayName().orEmpty(), entity?.groupId, sources, destinations,
            owner?.let { details(it) }, source, lines)
    }

    fun saveForm(form: SelectionForm, label: String, destination: Long, policy: UserPolicy,
                 edits: List<SelectionEdit>): ProxyEntity = write {
        val name = label.trim()
        require(name.length in 1..128 && name.none { it.isISOControl() })
        val source = requireNotNull(form.source)
        val current = snapshot(source)
        val owner = form.owner ?: UUID.randomUUID()
        val row = dao.find(owner.toString())
        if (form.owner != null && (row == null || row.logicalId != form.id ||
                row.revision != form.details?.revision || row.sourceId != form.details?.source ||
                form.destination != destination)) throw SelectionConflict()
        val previous = if (row?.sourceId != null) UserAutoSelect.decode(row.definition)
            else UserAutoSelect(UserPolicy(UserStrategy.random), emptyList())
        if (row?.sourceId != null && current.resolve(previous).states != form.details?.members)
            throw SelectionConflict()
        // Unselected inserts cannot invalidate a draft. New or changed choices
        // carry their own receipts checked by commitChoices.
        current.verifySelected(form.details, form.lines)
        val next = current.commitChoices(previous, edits, policy)
        require(next.members.none { it.uuid == owner })
        val id = if (form.owner == null) {
            require(row == null && form.id == 0L)
            check(dao.insert(UserAutoSelectRow(uuid = owner.toString(), sourceId = source,
                revision = 1, definition = next.encode())) > 0)
            attachWithinTransaction(owner, destination)
        } else {
            val prior = requireNotNull(row)
            if (prior.sourceId == null) {
                requireCurrent(current, next, owner)
                check(dao.undoDetach(prior.uuid, prior.revision, source) == 1)
            }
            replace(prior.copy(sourceId = source), next)
            form.id
        }
        val profile = requireNotNull(HubDatabase.proxyDao.getById(id))
        require(profile.uuid == owner.toString() && profile.type == ProxyEntity.TYPE_USER_AUTO_SELECT &&
            profile.groupId == destination)
        val group = requireNotNull(HubDatabase.groupDao.getById(destination))
        require(group.type == com.niefigger.hub.GroupType.BASIC && group.frontProxy <= 0 && group.landingProxy <= 0)
        profile.selectionName = name
        check(HubDatabase.proxyDao.updateProxy(profile) == 1)
        profile
    }

    fun transfer(form: SelectionForm, target: Long, action: SelectionTransfer, copyName: String) = write {
        val profile = requireNotNull(HubDatabase.proxyDao.getById(form.id))
        val row = requireNotNull(dao.find(requireNotNull(form.owner).toString()))
        if (row.revision != form.details?.revision || profile.groupId != form.destination ||
            row.sourceId != form.details?.source) throw SelectionConflict()
        val destination = requireNotNull(HubDatabase.groupDao.getById(target))
        val (result, next) = transferSelection(profile, row, destination,
            HubDatabase.proxyDao.nextOrder(target) ?: 1L, action, copyName) {
            HubDatabase.proxyDao.addProxy(it)
        }
        if (action == SelectionTransfer.COPY) check(dao.insert(next) > 0)
        else check(HubDatabase.proxyDao.updateProxy(result) == 1)
        result
    }

    fun sources(): List<SelectionSource> = readSnapshot {
        HubDatabase.groupDao.allGroups().filter {
            it.type == com.niefigger.hub.GroupType.SUBSCRIPTION && it.subscription != null &&
                !it.isSelector && it.frontProxy <= 0 && it.landingProxy <= 0
        }.map { SelectionSource(it.id, it.name.orEmpty()) }
    }

    fun details(key: UUID): SelectionDetails = readSnapshot {
        val row = requireNotNull(dao.find(key.toString()))
        val model = UserAutoSelect.decode(row.definition)
        val current = row.sourceId?.let {
            try { snapshot(it) } catch (_: IllegalArgumentException) { null }
        }
        val result = current?.resolve(model)
        val issue = when {
            row.sourceId == null -> SelectionIssue.SOURCE_REMOVED
            result == null -> SelectionIssue.SOURCE_INCOMPATIBLE
            result.missingControl -> SelectionIssue.CONTROL_MISSING
            result.empty -> SelectionIssue.NO_MEMBERS
            else -> null
        }
        val states = result?.states ?: model.members.associate {
            it.uuid to if (it.choice == UserChoice.EXCLUDED) UserMemberState.EXCLUDED else UserMemberState.MISSING
        }
        SelectionDetails(row.revision, row.sourceId, model.policy, states, current?.choices().orEmpty(), issue)
    }

    fun apply(key: UUID, revision: Long, edit: SelectionEdit) = write {
        val row = requireNotNull(dao.find(key.toString()))
        require(row.revision == revision)
        val previous = UserAutoSelect.decode(row.definition)
        val next = snapshot(requireNotNull(row.sourceId)).applyEdit(previous, edit)
        require(next.members.none { it.uuid == key })
        if (next != previous) replace(row, next)
    }

    fun edit(key: UUID, revision: Long, definition: UserAutoSelect) = write {
        val row = requireNotNull(dao.find(key.toString()))
        val source = requireNotNull(row.sourceId)
        require(row.revision == revision && revision in 1 until Long.MAX_VALUE)
        val previous = UserAutoSelect.decode(row.definition)
        val existing = previous.members.associateBy { it.uuid }
        require(definition.members.none { it.uuid == key })
        val current = snapshot(source)
        val state = current.resolve(definition)
        for (ref in definition.members) {
            val prior = existing[ref.uuid]
            if (ref == prior) continue
            require(ref.choice != UserChoice.AUTOMATIC)
            if (ref.choice == UserChoice.EXCLUDED) require(prior?.digest == ref.digest ||
                current.select(UserPolicy(UserStrategy.random), listOf(ref.uuid)).members.single().digest == ref.digest)
            else require(state.states[ref.uuid] == UserMemberState.PRESENT)
        }
        // Preserve every prior choice as an explicit reference or exclusion.
        require(previous.members.all { old -> definition.members.any { it.uuid == old.uuid } })
        replace(row, definition)
    }

    private fun replace(row: UserAutoSelectRow, model: UserAutoSelect) {
        check(row.revision in 1 until Long.MAX_VALUE)
        RootBootInputs.change {
            check(dao.replace(row.uuid, requireNotNull(row.sourceId), row.revision, model.encode()) == 1)
        }
    }

    /** Local typed checkpoint. Never decode rows from public backup JSON or match a source by name. */
    fun hasAttached() = readSnapshot { dao.all().any { it.logicalId != null } }

    fun checkpoint(): List<UserAutoSelectRow> {
        check(db.inTransaction())
        return dao.all()
    }

    fun installCheckpoint(rows: List<UserAutoSelectRow>) {
        check(db.inTransaction())
        dao.clearForRestore()
        rows.forEach { check(dao.insert(it) == it.id) }
    }

    fun undoDetach(rows: List<UserAutoSelectRow>) {
        check(db.inTransaction())
        for (row in rows) {
            if (row.logicalId != null) {
                check(dao.insert(row) == row.id)
                continue
            }
            val source = row.sourceId ?: continue
            check(dao.undoDetach(row.uuid, row.revision, source) == 1)
        }
    }

    /** Restore into an empty logical namespace after the caller has restored physical profiles.
     * A missing explicit source mapping leaves the profile detached, even on numeric ID reuse. */
    fun restore(rows: List<UserAutoSelectRow>, sources: Map<Long, Long>) = write {
        require(dao.all().isEmpty())
        val restored = validateCheckpoint(rows, sources)
        val snapshots = mutableMapOf<Long, UserSelectionSnapshot>()
        for (row in restored) {
            row.sourceId?.let { source ->
                val current = snapshots.getOrPut(source) { snapshot(source) }
                val state = current.resolve(UserAutoSelect.decode(row.definition))
                require(UserMemberState.AMBIGUOUS !in state.states.values)
            }
            check(dao.insert(row) == row.id)
        }
    }

    internal fun validateCheckpoint(rows: List<UserAutoSelectRow>, sources: Map<Long, Long>): List<UserAutoSelectRow> {
        require(sources.keys.all { it > 0 } && sources.values.all { it > 0 })
        require(sources.values.distinct().size == sources.size)
        val owners = rows.map { requireNotNull(UserSelectionSnapshot.identity(it.uuid)) }.toSet()
        require(owners.size == rows.size && rows.distinctBy { it.id }.size == rows.size)
        return rows.map { row ->
            require(row.id > 0 && row.revision in 1 until Long.MAX_VALUE && row.tx >= 0 && row.rx >= 0)
            require(row.sourceId == null || row.sourceId > 0)
            val model = UserAutoSelect.decode(row.definition)
            require(model.members.none { it.uuid in owners })
            require(row.logicalId == null) { "Attached selections require their logical profile" }
            row.copy(sourceId = row.sourceId?.let(sources::get), definition = model.encode())
        }
    }

    /** Called inside RawUpdater's admitted Room transaction after the physical rows are final. */
    fun afterRefresh(source: ProxyGroup, inserted: Set<Long>) {
        check(db.inTransaction())
        if (source.isSelector || source.frontProxy > 0 || source.landingProxy > 0) return
        val updates = dao.subscribers(source.id).map { requireNotNull(dao.find(it)) }
            .map { it to UserAutoSelect.decode(it.definition) }
        if (updates.isEmpty()) return
        // Include legacy rows when counting duplicate connection identities. Only this
        // transaction's INSERTs may expand a group, never an update or a backfill.
        val current = snapshot(source.id, identify = null)
        for ((row, previous) in updates) {
            // Removal and rotation are resolved dynamically from the committed rows.
            // Never rewrite a missing reference or approve an updated digest on refresh.
            val next = current.additions(previous, inserted)
            if (next != previous) replace(row, next)
        }
    }
}
