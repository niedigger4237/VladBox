package com.niefigger.hub.database

import com.niefigger.hub.bg.root.RootBootInputs
import java.util.UUID
import java.util.concurrent.Callable

/** Internal staging only. No outbound, intent, public backup decoder or generic profile writer. */
internal class UserAutoSelectStore(private val db: HubDatabase) {
    private val dao get() = db.userAutoSelectDao()

    private fun <T> write(block: () -> T): T = RouteProfiles.withDependencyFence {
        RootBootInputs.fenceTransaction { db.runInTransaction(Callable { block() }) }
    }

    private fun snapshot(sourceId: Long, identify: Set<Long>? = emptySet()): UserSelectionSnapshot {
        check(db.inTransaction())
        val source = requireNotNull(db.groupDao().getById(sourceId))
        val rows = db.proxyDao().getByGroup(sourceId)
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

    fun create(sourceId: Long, definition: UserAutoSelect): UUID = write {
        val key = UUID.randomUUID()
        require(definition.members.none { it.choice == UserChoice.AUTOMATIC })
        requireCurrent(snapshot(sourceId), definition, key)
        check(dao.insert(UserAutoSelectRow(uuid = key.toString(), sourceId = sourceId,
            revision = 1, definition = definition.encode())) > 0)
        key
    }

    private fun requireCurrent(snapshot: UserSelectionSnapshot, definition: UserAutoSelect, key: UUID) {
        require(definition.members.none { it.uuid == key })
        val state = snapshot.resolve(definition)
        require(!state.empty && state.states.values.all {
            it == UserMemberState.PRESENT || it == UserMemberState.EXCLUDED
        })
    }

    data class View(val row: UserAutoSelectRow, val model: UserAutoSelect, val resolution: UserResolution?)

    /** Null resolution denotes an orphan or a source that now uses a selector or proxy hops. */
    fun read(key: UUID): View = db.runInTransaction(Callable {
        val row = requireNotNull(dao.find(key.toString()))
        val model = UserAutoSelect.decode(row.definition)
        require(row.revision > 0 && model.members.none { it.uuid == key })
        val resolution = row.sourceId?.let { source ->
            try { snapshot(source).resolve(model) } catch (_: IllegalArgumentException) { null }
        }
        View(row, model, resolution)
    })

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
        // Removing a choice must leave a tombstone while automatic inclusion is enabled.
        require(previous.members.all { old -> definition.members.any { it.uuid == old.uuid } })
        replace(row, definition)
    }

    private fun replace(row: UserAutoSelectRow, model: UserAutoSelect) {
        check(row.revision in 1 until Long.MAX_VALUE)
        check(dao.replace(row.uuid, requireNotNull(row.sourceId), row.revision, model.encode()) == 1)
    }

    /** Called inside RawUpdater's admitted Room transaction after the physical rows are final. */
    fun afterInsert(source: ProxyGroup, inserted: Set<Long>) {
        check(db.inTransaction())
        if (inserted.isEmpty() || source.isSelector || source.frontProxy > 0 || source.landingProxy > 0) return
        val updates = dao.subscribers(source.id).map { requireNotNull(dao.find(it)) }
            .map { it to UserAutoSelect.decode(it.definition) }.filter { it.second.policy.includeNew }
        if (updates.isEmpty()) return
        val current = snapshot(source.id, inserted)
        for ((row, previous) in updates) {
            val next = current.additions(previous, inserted)
            if (next != previous) replace(row, next)
        }
    }
}
