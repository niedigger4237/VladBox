package com.niefigger.hub.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.R
import com.niefigger.hub.database.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.niefigger.hub.util.logging.Logs

/** Keep unsaved choices in memory across rotation. No connection data in saved state. */
internal class SelectionEditorModel : ViewModel() {
    var draft by mutableStateOf<AutoSelectDraft?>(null)
    var busy by mutableStateOf(false)
    var error by mutableIntStateOf(0)
    var saved by mutableStateOf(false)
    var page by mutableIntStateOf(0)

    private fun submit(block: suspend () -> Unit) {
        if (busy || saved) return
        busy = true
        error = 0
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: SelectionConflict) { error = R.string.ase_conflict; Logs.w("Auto Select: revision conflict") }
            catch (_: Exception) { error = R.string.ase_invalid; Logs.w("Auto Select: storage operation failed") }
            finally { busy = false }
        }
    }

    fun load(id: Long, source: Long?) = submit {
        val form = withContext(Dispatchers.IO) { UserAutoSelectStore.form(id, source) }
        val previous = draft
        draft = AutoSelectDraft(form).apply {
            if (previous != null && previous.form.source != source && previous.form.id == id) {
                name = previous.name
                destination = previous.destination
            }
        }
        page = 0
    }

    fun transfer(d: AutoSelectDraft, target: Long, action: SelectionTransfer, name: String) = submit {
        val original = requireNotNull(d.form.destination)
        val profile = withContext(Dispatchers.IO) { UserAutoSelectStore.transfer(d.form, target, action, name) }
        try {
            withContext(Dispatchers.IO) {
                val groups = if (action == SelectionTransfer.MOVE) listOf(original, target) else listOf(target)
                NieFiggerHub.notifySelectorChanged(groups, listOf(profile.id))
                groups.forEach { GroupManager.postReload(it) }
            }
        } finally { saved = true }
    }

    fun save(d: AutoSelectDraft) = submit {
        d.issue()?.let { issue ->
            error = when (issue) {
                DraftIssue.NAME -> R.string.ase_error_name
                DraftIssue.SOURCE -> R.string.ase_error_source
                DraftIssue.DESTINATION -> R.string.ase_error_destination
                DraftIssue.MEMBERS -> R.string.ase_error_members
                DraftIssue.CONTROL -> R.string.ase_error_control
                DraftIssue.OBSERVER -> R.string.ase_error_observer
                DraftIssue.LOAD -> R.string.ase_error_load
                DraftIssue.LIMIT -> R.string.ase_error_limit
                DraftIssue.PARALLEL -> R.string.ase_error_parallel
                DraftIssue.SAMPLES -> R.string.ase_error_samples
            }
            Logs.w("Auto Select save: validation=$issue")
            return@submit
        }
        val policy = d.policy()
        val edits = d.orderedEdits()
        val destination = requireNotNull(d.destination)
        val name = d.name
        val profile = withContext(Dispatchers.IO) {
            UserAutoSelectStore.saveForm(d.form, name, destination, policy, edits)
        }
        Logs.i("Auto Select save: committed, strategy=${policy.strategy}, edits=${edits.size}")
        // The transaction has committed. Do not offer a second create if a listener exits.
        try {
            withContext(Dispatchers.IO) {
                NieFiggerHub.notifySelectorChanged(listOf(profile.groupId), listOf(profile.id))
                if (d.form.id == 0L) ProfileManager.iterator { onAdd(profile) }
                else ProfileManager.postUpdate(profile)
            }
        } finally { saved = true }
    }
}

@Composable
private fun Field(label: String, value: String, update: (String) -> Unit) {
    OutlinedTextField(value, update, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
}

@Composable
private fun SwitchLine(label: Int, value: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(value, update)
    }
}

@Composable
private fun <K> Pick(label: Int, value: K?, options: List<Pair<K, String>>, update: (K) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { show = true }, enabled = options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(label) + " · " + (options.firstOrNull { it.first == value }?.second
            ?: stringResource(R.string.ase_choose)))
    }
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text(stringResource(label)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(options) { (key, title) ->
                    Text(title, Modifier.fillMaxWidth().clickable { show = false; update(key) }.padding(14.dp))
                }
            }
        }, confirmButton = {
            TextButton(onClick = { show = false }) { Text(stringResource(android.R.string.cancel)) }
        })
}

@Composable
internal fun AutoSelectEditor(vm: SelectionEditorModel, id: Long, source: Long?, finish: () -> Unit) {
    var discard by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (vm.draft == null) vm.load(id, source) }
    LaunchedEffect(vm.saved) { if (vm.saved) finish() }
    BackHandler { if (!vm.busy) discard = true }
    if (discard) AlertDialog(onDismissRequest = { discard = false },
        title = { Text(stringResource(R.string.ase_discard)) },
        dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { TextButton(onClick = finish) { Text(stringResource(android.R.string.ok)) } })
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !vm.busy, onClick = { discard = true }) { Text(stringResource(android.R.string.cancel)) }
            Button(enabled = !vm.busy && vm.draft?.form?.source != null,
                onClick = { vm.draft?.let(vm::save) }) { Text(stringResource(R.string.save)) }
        }
        if (vm.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
        val d = vm.draft
        if (vm.error != 0) {
            Text(stringResource(vm.error), color = MaterialTheme.colorScheme.error)
            if (vm.error == R.string.ase_conflict || d == null)
                TextButton(onClick = { vm.load(id, d?.form?.source ?: source) }) { Text(stringResource(R.string.ase_reload)) }
        }
        if (d == null) return@Column
        val selected = d.candidates.keys.filter { d.selected(it) }
        val tabs = listOf(R.string.ase_mine, R.string.ase_members, R.string.ase_strategy, R.string.ase_observer)
        ScrollableTabRow(selectedTabIndex = vm.page, edgePadding = 0.dp) {
            tabs.forEachIndexed { index, title ->
                Tab(selected = vm.page == index, onClick = { vm.page = index }, text = { Text(stringResource(title)) })
            }
        }
        Text(pluralStringResource(R.plurals.ase_selected, selected.size, selected.size),
            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
        key(vm.page, d) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 32.dp)) {
                when (vm.page) {
                    0 -> item { General(d, vm) }
                    1 -> {
                        item { MemberFilter(d) }
                        val shown = d.form.lines.filter {
                            (d.protocol.isEmpty() || d.protocol == it.protocol) && it.title().contains(d.search, true)
                        }
                        if (shown.isEmpty()) item { Text(stringResource(R.string.ase_nothing)) }
                        items(shown, key = { it.id }) { line -> MemberRow(d, line, line.key) }
                        items(d.original.keys.filterNot { it in d.visible }) { key -> MemberRow(d, null, key) }
                    }
                    2 -> item { Strategy(d, selected) }
                    3 -> item { Observer(d, selected) }
                }
            }
        }
    }
}

@Composable
private fun General(d: AutoSelectDraft, vm: SelectionEditorModel) {
    val f = d.form
    val default = stringResource(R.string.group_default)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(stringResource(R.string.profile_name), d.name) { d.name = it.take(128) }
        f.details?.issue?.let { Text(stringResource(issueText(it)), color = MaterialTheme.colorScheme.error) }
        if (f.sources.isEmpty()) Text(stringResource(R.string.ase_empty_source))
        if (f.details?.source == null)
            Pick(R.string.ase_source, f.source, f.sources.map { it.id to it.name.ifBlank { default } }) {
                if (it != f.source) vm.load(f.id, it)
            }
        else Text(stringResource(R.string.ase_source) + " · " + f.sources.find { it.id == f.source }?.name.orEmpty())
        if (f.destinations.isEmpty()) Text(stringResource(R.string.ase_empty_target))
        if (f.id == 0L) Pick(R.string.ase_target, d.destination,
            f.destinations.map { it.id to it.name.ifBlank { default } }) { d.destination = it }
        else Text(stringResource(R.string.ase_target) + " · " +
            f.destinations.find { it.id == f.destination }?.name.orEmpty().ifBlank { default })
        SwitchLine(R.string.ase_automatic, d.automatic) { d.automatic = it }
        Text(stringResource(R.string.ase_hint), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.auto_select_fail_closed))
        Text(stringResource(R.string.ase_backup), style = MaterialTheme.typography.bodySmall)
    }
}

internal fun issueText(issue: SelectionIssue) = when (issue) {
    SelectionIssue.SOURCE_REMOVED -> R.string.ase_orphan
    SelectionIssue.SOURCE_INCOMPATIBLE -> R.string.ase_invalid_source
    SelectionIssue.NO_MEMBERS -> R.string.ase_empty
    SelectionIssue.CONTROL_MISSING -> R.string.ase_no_control
}

@Composable
private fun MemberFilter(d: AutoSelectDraft) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Field(stringResource(R.string.ase_search), d.search) { d.search = it }
        Pick(R.string.ase_protocol, d.protocol, listOf("" to stringResource(R.string.ase_all)) +
            d.form.lines.map { it.protocol }.distinct().sorted().map { it to it }) { d.protocol = it }
        TextButton(onClick = {
            d.form.lines.forEach { line ->
                val key = line.candidate?.uuid ?: return@forEach
                if (d.original[key] in listOf(null, UserMemberState.PRESENT) &&
                    (d.protocol.isEmpty() || d.protocol == line.protocol) && line.title().contains(d.search, true))
                    d.toggle(key, true)
            }
        }) { Text(stringResource(R.string.ase_select)) }
        TextButton(onClick = {
            d.edits.clear()
            d.original.filterValues { it == UserMemberState.PRESENT }.keys.forEach { d.toggle(it, false) }
        }) { Text(stringResource(R.string.ase_clear)) }
        Text(stringResource(R.string.ase_bulk), style = MaterialTheme.typography.bodySmall)
    }
}

internal fun stateText(state: UserMemberState) = when (state) {
    UserMemberState.PRESENT -> R.string.ase_present
    UserMemberState.CHANGED -> R.string.ase_changed
    UserMemberState.MISSING -> R.string.ase_missing
    UserMemberState.AMBIGUOUS -> R.string.ase_ambiguous
    UserMemberState.EXCLUDED -> R.string.ase_excluded
    UserMemberState.UNSUPPORTED -> R.string.ase_unsupported
}

@Composable
private fun MemberRow(d: AutoSelectDraft, line: SelectionLine?, key: UUID?) {
    val state = d.original[key]
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line?.title() ?: stringResource(R.string.auto_select_member_index,
                    d.original.keys.indexOf(key) + 1), Modifier.weight(1f))
                if (line?.candidate != null && key != null && state != UserMemberState.CHANGED)
                    Checkbox(d.selected(key), { d.toggle(key, it) })
            }
            if (line != null) Text(line.protocol, style = MaterialTheme.typography.labelMedium)
            line?.block?.let {
                Text(stringResource(when (it) {
                    SelectionBlock.LOOPBACK -> R.string.ase_local
                    SelectionBlock.DUPLICATE -> R.string.ase_ambiguous
                    SelectionBlock.INCOMPATIBLE -> R.string.ase_unsafe
                }), color = MaterialTheme.colorScheme.error)
            }
            if (state != null && key != null) {
                Text(stringResource(stateText(state)))
                val edit = d.edits[key]
                if (edit != null) {
                    if (edit is SelectionEdit.Confirm) Text(stringResource(R.string.ase_accepted))
                    if (edit is SelectionEdit.Replace) Text(d.labels[edit.candidate.uuid].orEmpty())
                    TextButton(onClick = { d.edits.remove(key) }) { Text(stringResource(R.string.ase_undo)) }
                } else if (state != UserMemberState.PRESENT && (state != UserMemberState.EXCLUDED || line?.candidate == null)) {
                    if (state == UserMemberState.CHANGED && line?.candidate != null)
                        TextButton(onClick = { d.toggle(key, true) }) { Text(stringResource(R.string.ase_confirm)) }
                    val options = d.candidates.keys.filter { it !in d.original && !d.selected(it) &&
                        d.edits.values.none { edit -> (edit as? SelectionEdit.Replace)?.candidate?.uuid == it } }
                    if (options.isNotEmpty()) Pick(R.string.ase_replace, null, options.map { it to d.labels.getValue(it) }) {
                        d.edits[key] = SelectionEdit.Replace(key, d.candidates.getValue(it))
                    }
                }
            }
        }
    }
}

@Composable
private fun Strategy(d: AutoSelectDraft, selected: List<UUID>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Pick(R.string.ase_strategy, d.strategy, listOf(
            UserStrategy.leastPing to stringResource(R.string.ase_ping),
            UserStrategy.leastLoad to stringResource(R.string.ase_load),
            UserStrategy.random to stringResource(R.string.ase_random),
            UserStrategy.roundRobin to stringResource(R.string.ase_round))) {
            d.strategy = it
            if (d.monitor == UserMonitor.NONE && it in listOf(UserStrategy.leastPing, UserStrategy.leastLoad))
                d.monitor = if (it == UserStrategy.leastLoad) UserMonitor.BURST else UserMonitor.OBSERVATORY
        }
        if (d.strategy == UserStrategy.leastLoad) {
            Field(stringResource(R.string.ase_max), d.maxRtt) { d.maxRtt = it }
            Field(stringResource(R.string.ase_expected), d.expected) { d.expected = it }
            Field(stringResource(R.string.ase_baseline), d.baselines) { d.baselines = it }
            Field(stringResource(R.string.ase_tolerance), d.tolerance) { d.tolerance = it }
            d.costs.forEachIndexed { index, cost ->
                HorizontalDivider()
                Pick(R.string.ase_members, cost.target, selected.map { it to d.labels.getValue(it) }) {
                    d.costs[index] = SelectionCost(it, "", false, cost.value)
                }
                if (cost.target == null) {
                    Field(stringResource(R.string.ase_match), cost.pattern) {
                        d.costs[index] = SelectionCost(null, it, cost.regex, cost.value)
                    }
                    SwitchLine(R.string.ase_regex, cost.regex) {
                        d.costs[index] = SelectionCost(null, cost.pattern, it, cost.value)
                    }
                }
                Field(stringResource(R.string.ase_cost), cost.value) {
                    d.costs[index] = SelectionCost(cost.target, cost.pattern, cost.regex, it)
                }
                TextButton(onClick = { d.costs.removeAt(index) }) { Text(stringResource(R.string.delete)) }
            }
            OutlinedButton(onClick = { d.costs.add(SelectionCost(null, "", false, "")) }) {
                Text(stringResource(R.string.ase_add_cost))
            }
        }
    }
}

@Composable
private fun Observer(d: AutoSelectDraft, selected: List<UUID>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val observers = listOf(UserMonitor.OBSERVATORY to "Observatory", UserMonitor.BURST to "Burst Observatory")
        Pick(R.string.ase_observer, d.monitor, if (d.strategy in listOf(UserStrategy.random, UserStrategy.roundRobin))
            observers + (UserMonitor.NONE to stringResource(R.string.ase_none)) else observers) { d.monitor = it }
        if (d.monitor != UserMonitor.NONE) {
            Text(stringResource(R.string.ase_optional), style = MaterialTheme.typography.bodySmall)
            Field(stringResource(R.string.ase_probe), d.url) { d.url = it }
            Field(stringResource(R.string.ase_interval), d.interval) { d.interval = it }
            Field(stringResource(R.string.ase_timeout), d.timeout) { d.timeout = it }
            Field(stringResource(R.string.ase_parallel), d.parallel) { d.parallel = it }
            if (d.monitor == UserMonitor.OBSERVATORY) {
                SwitchLine(R.string.ase_concurrent, d.concurrent) { d.concurrent = it }
            } else {
                Field(stringResource(R.string.ase_samples), d.sampling) { d.sampling = it }
                Pick(R.string.ase_method, d.method, listOf("" to stringResource(R.string.auto_select_default_value),
                    "GET" to "GET", "HEAD" to "HEAD")) { d.method = it }
                Field(stringResource(R.string.ase_check), d.connectivity) { d.connectivity = it }
                if (d.connectivity.isNotBlank())
                    Pick(R.string.ase_via, d.control, selected.map { it to d.labels.getValue(it) }) { d.control = it }
            }
        }
    }
}

@Composable
internal fun SelectionPlacement(vm: SelectionEditorModel, id: Long, action: SelectionTransfer, finish: () -> Unit) {
    LaunchedEffect(Unit) { if (vm.draft == null) vm.load(id, null) }
    LaunchedEffect(vm.saved) { if (vm.saved) finish() }
    BackHandler { if (!vm.busy) finish() }
    val copy = action == SelectionTransfer.COPY
    val title = stringResource(if (copy) R.string.ase_copy else R.string.ase_move)
    LazyColumn(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = finish, enabled = !vm.busy) { Text(stringResource(android.R.string.cancel)) }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.error != 0) Text(stringResource(vm.error), color = MaterialTheme.colorScheme.error)
        }
        val d = vm.draft
        if (d != null) item {
            val fallback = stringResource(R.string.group_default)
            val options = d.form.destinations.filter { copy || it.id != d.form.destination }
                .map { it.id to it.name.ifBlank { fallback } }
            if (copy) Field(stringResource(R.string.profile_name), d.name) { d.name = it.take(128) }
            else Text(d.name)
            if (options.isEmpty()) Text(stringResource(R.string.ase_empty_target))
            Pick(R.string.ase_target, d.destination, options) { d.destination = it }
            Button(onClick = { vm.transfer(d, requireNotNull(d.destination), action, d.name) },
                enabled = !vm.busy && options.any { it.first == d.destination } && d.name.isNotBlank()) { Text(title) }
        }
    }
}
