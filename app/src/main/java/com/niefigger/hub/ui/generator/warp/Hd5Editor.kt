package com.niefigger.hub.ui.generator.warp

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.fmt.config.MasqueHandshake
import com.niefigger.hub.generator.warp.MasqueExporter
import com.niefigger.hub.ui.generator.common.GeneratorChoice
import com.niefigger.hub.ui.generator.common.GeneratorToggle
import com.niefigger.hub.ui.generator.common.GeneratorField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun MasqueExporter.Settings.isHd5Exit() =
    format == MasqueExporter.Format.NF_CORE && http == MasqueExporter.Http.H3

internal fun hd5Warning() = awgText(
    "Select NF Core, fixed H3, a different compatible helper and a valid H2 address.",
    "Выберите NF Core, фиксированный H3, другой совместимый профиль и корректный адрес H2.")

internal data class Hd5Draft(val helper: Long? = null, val settings: MasqueHandshake.Settings = MasqueHandshake.Settings()) {
    fun resolve(): MasqueHandshake.Snapshot {
        MasqueHandshake.checkSettings(settings)
        val row = requireNotNull(HubDatabase.proxyDao.getById(requireNotNull(helper)))
        return MasqueHandshake.snapshot(row.requireBean(), settings.address)
    }
}

@Composable
private fun Hd5Fields(draft: Hd5Draft, stored: Boolean, enabled: Boolean, change: (Hd5Draft) -> Unit) {
    val s = draft.settings
    val valid = runCatching { MasqueHandshake.checkSettings(s) }.isSuccess
    val choices by produceState<Map<Long, String>?>(null, s.address, valid) {
        value = null
        if (!valid) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                HubDatabase.proxyDao.getAll().mapNotNull { row ->
                    runCatching {
                        val via = MasqueHandshake.snapshot(row.requireBean(), s.address).node()
                        val kind = when {
                            via.has("amnezia") -> "AWG"
                            via.opt("type") == "wireguard" -> "WG"
                            via.optBoolean("use_http2") -> "MASQUE H2"
                            else -> "MASQUE H3"
                        }
                        row.id to "${row.displayName()} · $kind"
                    }.getOrNull()
                }.toMap()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyMap() }
        }
    }
    Text(awgText("Helper → temporary H2 → WARP H3. After verification only WARP H3 remains.",
        "Помощник → временный H2 → WARP H3. После проверки остаётся WARP H3."),
        style = MaterialTheme.typography.bodySmall)
    val entries = choices.orEmpty()
    val current = if (stored) awgText("Keep embedded profile", "Оставить встроенный профиль")
        else awgText("Choose a profile", "Выберите профиль")
    GeneratorChoice<Long?>(awgText("TCP helper", "Вспомогательный профиль"), listOf(null) + entries.keys,
        draft.helper, enabled && valid && entries.isNotEmpty(), { change(draft.copy(helper = it)) }) {
        if (it == null) current else entries[it] ?: awgText("Unavailable", "Недоступен")
    }
    if (choices != null && entries.isEmpty()) Text(awgText(
        "No matching profiles. Use a fixed MASQUE H2/H3 or single-peer WG/static AWG with IPv4 and TCP access to the H2 edge.",
        "Подходящих профилей нет. Нужен фиксированный MASQUE H2/H3 либо WG или статический AWG с одним пиром, IPv4 и доступом по TCP к H2."),
        style = MaterialTheme.typography.bodySmall)
    GeneratorField("H2 · IPv4", s.address, enabled) { change(draft.copy(settings = s.copy(address = it.trim()))) }
    GeneratorField(awgText("H2 · port", "H2 · порт"), s.port, enabled) { change(draft.copy(settings = s.copy(port = it.trim()))) }
    if (!valid) Text(hd5Warning(), color = MaterialTheme.colorScheme.error)
    GeneratorToggle(awgText("Warmup · extra direct QUIC handshake", "Прогрев · дополнительный прямой сеанс QUIC"),
        s.warmup, enabled) { change(draft.copy(settings = s.copy(warmup = it))) }
    GeneratorToggle(awgText("Early migration · before CONNECT-IP (Zero Trust)", "Ранний перенос · до CONNECT-IP (Zero Trust)"),
        s.early, enabled) { change(draft.copy(settings = s.copy(early = it))) }
    Text(awgText("Experimental · VPN only. Use a standalone profile with full capture and no custom rules. " +
        "Export and backup contain both profiles’ keys. Later helper edits do not update this copy.",
        "Эксперимент · только VPN. Нужен отдельный профиль, полный захват трафика и отсутствие своих правил. " +
        "Экспорт и резервная копия содержат ключи обоих профилей. Изменения помощника в эту копию не переносятся."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun Hd5Generator(model: WarpViewModel, state: WarpViewModel.State, enabled: Boolean) {
    val exit = state.masqueSettings.isHd5Exit()
    GeneratorToggle("MASQUE Handshake Detour · HD5", state.hd5 != null, enabled && (exit || state.hd5 != null)) {
        model.hd5(if (it) Hd5Draft() else null)
    }
    if (!exit) Text(hd5Warning(), style = MaterialTheme.typography.bodySmall)
    if (exit && state.hd5 != null) {
        Hd5Fields(state.hd5, false, enabled, model::hd5)
        Text(awgText("Selection checks the H3 edge only. Use Manual to skip direct pretests. Verify migration in Logs.",
            "Подбор проверяет только узел H3. Вручную можно пропустить прямые пробы. Перенос проверяйте в журналах."),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun Hd5ProfileEditor(node: JSONObject, save: (JSONObject) -> Unit) {
    val stored = MasqueHandshake.recognizes(node)
    val available = stored || MasqueHandshake.canEnable(node)
    var expanded by remember(node) { mutableStateOf(false) }
    var draft by remember(node) { mutableStateOf(if (stored) Hd5Draft(settings = MasqueHandshake.settings(node)) else Hd5Draft()) }
    var failed by remember(node) { mutableStateOf(false) }
    var working by remember(node) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("MASQUE Handshake Detour · HD5", style = MaterialTheme.typography.titleMedium)
            if (!available) Text(hd5Warning(), style = MaterialTheme.typography.bodySmall)
            else {
                TextButton(onClick = { expanded = !expanded }, enabled = !working) {
                    Text(if (expanded) awgText("Cancel", "Отмена") else if (stored)
                        awgText("Edit detour", "Изменить перенос") else awgText("Set up detour", "Настроить перенос"))
                }
                if (expanded) {
                    Hd5Fields(draft, stored, !working) { draft = it; failed = false }
                    if (failed) Text(hd5Warning(), color = MaterialTheme.colorScheme.error)
                    val latest by rememberUpdatedState(node)
                    Button(enabled = !working && (stored || draft.helper != null), onClick = {
                        working = true
                        scope.launch {
                            try {
                                val via = if (draft.helper == null) null else withContext(Dispatchers.IO) { draft.resolve() }
                                if (latest === node) save(MasqueHandshake.update(node, draft.settings, via))
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
                            finally { working = false }
                        }
                    }) { Text(awgText("Apply to JSON", "Применить к JSON")) }
                }
                if (stored) TextButton(enabled = !working, onClick = { save(MasqueHandshake.disable(node)) }) {
                    Text(awgText("Remove helper and use plain H3", "Убрать помощника и оставить обычный H3"))
                }
            }
        }
    }
}
