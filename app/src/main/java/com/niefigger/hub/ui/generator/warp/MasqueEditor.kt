package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.*

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.niefigger.hub.ui.generator.common.GeneratorCard
import com.niefigger.hub.ui.generator.common.GeneratorChoice
import com.niefigger.hub.ui.generator.common.GeneratorExpandable
import com.niefigger.hub.ui.generator.common.GeneratorField
import com.niefigger.hub.ui.generator.common.GeneratorToggle

private fun checkedAt(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    .format(Date(time))

private fun modeName(mode: MasqueMode) = when (mode) {
    MasqueMode.MANUAL -> awgText("Manual", "Вручную")
    MasqueMode.ADAPTIVE -> awgText("Adaptive", "Адаптивный")
    MasqueMode.EXHAUSTIVE -> awgText("Exhaustive", "Расширенный")
    MasqueMode.RANDOM -> awgText("Random · unverified", "Случайный · без проверки")
}

@Composable
internal fun MasqueEditor(model: WarpViewModel, state: WarpViewModel.State) {
    val o = state.options
    val ms = state.masqueSettings
    val enabled = !state.busy && !state.resetRequested
    val active = model.canVerify(ms)
    var advanced by rememberSaveable { mutableStateOf(false) }
    Hd5Generator(model, state, enabled)
    GeneratorChoice(awgText("Selection", "Подбор"), MasqueMode.entries.filter { active || !it.active },
        o.mode, enabled, { model.options(o.copy(mode = it)) }, display = { modeName(it) })
    if (!active) Text(awgText("Active tests need NF Core export and a native probe. Manual and Random are unverified.",
        "Для проверки нужны экспорт NF Core и встроенная проба. Ручной и случайный режимы без проверки."))
    if (state.hd5 == null && active && o.mode.active && o.automatic && ms.http != MasqueExporter.Http.AUTO) {
        GeneratorToggle(awgText("Only test the selected HTTP version", "Проверять только выбранную версию HTTP"),
            o.onlySelectedHttp, enabled) { model.options(o.copy(onlySelectedHttp = it)) }
    }
    if (state.hd5 == null && o.mode.active && o.automatic && !o.onlySelectedHttp) Text(awgText(
        "Tests the registered edge first, then other endpoints, ports and transports. Custom SNI stays fixed.",
        "Сначала проверяем адрес регистрации, затем другие адреса, порты и транспорты. Свой SNI фиксирован."),
        style = MaterialTheme.typography.bodySmall)
    if (ms.http == MasqueExporter.Http.AUTO) Text(awgText(
        "Auto lets NF Core fall back from H3 to H2. Switching transports reuses the account.",
        "В Auto ядро может переключиться с H3 на H2. Смена транспорта сохраняет аккаунт."))
    GeneratorChoice(awgText("SNI mode", "Режим SNI"), SniMode.entries, o.sniMode, enabled, model::changeSni) {
        when (it) {
            SniMode.DEFAULT -> awgText("Default", "Стандартный")
            SniMode.RANDOM -> awgText("Random", "Случайный")
            SniMode.CUSTOM -> awgText("Custom", "Свой")
        }
    }
    if (o.sniMode == SniMode.CUSTOM) {
        GeneratorField("SNI", ms.sni, enabled) { model.masqueSettings(ms.copy(sni = it)) }
    } else Text("SNI · ${ms.sni}")
    OutlinedButton(onClick = { model.changeSni(SniMode.RANDOM) }, enabled = enabled) {
        Text(awgText("Randomize SNI", "Случайный SNI"))
    }
    model.registeredEndpoint?.let { Text(awgText("Registered", "При регистрации") + " · " + it) }
    if (ms.format == MasqueExporter.Format.NF_CORE && ms.http != MasqueExporter.Http.H3) {
        Text("H2 · ${ms.http2Address}:${ms.http2Port}")
        Text(awgText("TCP uses an independent H2 preset. The registered UDP address may only support H3. Availability is not guaranteed.",
            "Для TCP задан отдельный адрес H2. Адрес регистрации UDP может поддерживать только H3. Доступность не гарантирована."),
            style = MaterialTheme.typography.bodySmall)
    }
    Text(awgText("All candidates retain the registered public key. Only a successful tunnel test confirms compatibility.",
        "Все варианты сохраняют зарегистрированный открытый ключ. Совместимость подтверждает только проверка туннеля."),
        style = MaterialTheme.typography.bodySmall)
    if (active) {
        OutlinedButton(onClick = { model.findMasque(false) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(awgText("Find a working endpoint", "Найти рабочий endpoint"))
        }
    }
    OutlinedButton(onClick = { advanced = !advanced }, enabled = enabled) {
        Text(if (advanced) awgText("Hide advanced settings", "Скрыть параметры")
            else awgText("Advanced MASQUE settings", "Дополнительно · MASQUE"))
    }
    GeneratorExpandable(advanced) {
        if (ms.format == MasqueExporter.Format.NF_CORE && ms.http != MasqueExporter.Http.H3) {
            GeneratorField(awgText("HTTP/2 address", "Адрес HTTP/2"), ms.http2Address, enabled) {
                model.masqueSettings(ms.copy(http2Address = it))
            }
            GeneratorField(awgText("HTTP/2 port", "Порт HTTP/2"), ms.http2Port, enabled) {
                model.masqueSettings(ms.copy(http2Port = it))
            }
        }
        if (ms.format != MasqueExporter.Format.NF_CORE || ms.http != MasqueExporter.Http.H2) {
            GeneratorField(awgText("IPv4:port · empty uses registration", "IPv4:порт · пусто для адреса регистрации"),
                ms.primary, enabled) { model.masqueSettings(ms.copy(primary = it)) }
        }
        GeneratorChoice(awgText("SNI region", "Регион SNI"), MasqueRegion.entries, o.region, enabled,
            { model.options(o.copy(region = it)) }) {
            when (it) {
                MasqueRegion.AUTO -> awgText("Auto · device locale", "Авто · локаль устройства")
                MasqueRegion.GLOBAL -> awgText("Global · no region", "Общий · без региона")
                MasqueRegion.CUSTOM -> awgText("Custom list", "Свой список")
                else -> it.name
            }
        }
        GeneratorField(awgText("SNI list · overrides region", "Список SNI · приоритет перед регионом"),
            o.names ?: model.masqueDefaults(o.region), enabled, false) { model.options(o.copy(names = it)) }
        OutlinedButton(onClick = { model.options(o.copy(names = null, region = MasqueRegion.GLOBAL))
            model.changeSni(SniMode.DEFAULT) }, enabled = enabled) {
            Text(awgText("Restore default SNI list", "Восстановить список SNI"))
        }
        if (o.mode != MasqueMode.MANUAL) {
            GeneratorToggle(awgText("Automatic endpoint selection", "Автоподбор endpoint"), o.automatic, enabled) {
                model.options(o.copy(automatic = it))
            }
        }
        if (active || o.mode == MasqueMode.RANDOM) {
            Text(awgText("Comma-separated IPv4:port. H2 accepts explicit entries in 162.159.198/24 and 162.159.199/24 except .1. H3 accepts .1 and .2 only.",
                "IPv4:порт через запятую. H2 допускает явные адреса из 162.159.198/24 и 162.159.199/24 кроме .1. H3 допускает только .1 и .2."))
            GeneratorField("HTTP/2 · IPv4:port", o.extraH2, enabled, false) { model.options(o.copy(extraH2 = it)) }
            GeneratorField("HTTP/3 · IPv4:port", o.extraH3, enabled, false) { model.options(o.copy(extraH3 = it)) }
            GeneratorField(awgText("TCP ports", "Порты TCP"), o.tcp, enabled) { model.options(o.copy(tcp = it)) }
            GeneratorField(awgText("UDP ports", "Порты UDP"), o.udp, enabled) { model.options(o.copy(udp = it)) }
        }
        OutlinedButton(onClick = {
            model.masqueSettings(ms.copy(primary = "", http2Address = MasqueExporter.DEFAULT_NF_H2_ADDRESS, http2Port = "443"))
            model.options(o.copy(extraH2 = "", extraH3 = "", tcp = "", udp = ""))
        }, enabled = enabled) { Text(awgText("Reset endpoints and ports", "Сбросить адреса и порты")) }
        if (active) {
            GeneratorToggle(awgText("Reuse verified strategies", "Повторно использовать рабочие стратегии"),
                o.reuse, enabled, model::setMasqueReuse)
            if (o.reuse && advanced) {
                var last by remember(model, ms, o, state.cacheNote, state.busy) { mutableStateOf<Long?>(null) }
                LaunchedEffect(model, state.busy, ms, o, state.transport, state.accountAddress, state.cacheNote) {
                    last = null
                    if (enabled) {
                        delay(300)
                        last = model.lastMasqueCheck()
                    }
                }
                Text(awgText("Rechecked on this network. Up to 64 strategies for 7 days. Reopen with the same account.",
                    "Повторная проверка в текущей сети. До 64 стратегий на 7 дней. Для повтора нужен тот же аккаунт."),
                    style = MaterialTheme.typography.bodySmall)
                last?.let {
                    Text(awgText("Last successful check", "Последняя успешная проверка") + " · " + checkedAt(it))
                }
            }
            state.cacheNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            GeneratorChoice(awgText("Exhaustive limit", "Лимит расширенного подбора"), (1..15).toList(),
                o.budget, enabled, { model.options(o.copy(budget = it)) })
            OutlinedButton(onClick = model::clearMasque, enabled = enabled) {
                Text(awgText("Clear MASQUE cache", "Очистить кэш MASQUE"))
            }
            OutlinedButton(onClick = { model.findMasque(true) }, enabled = enabled) {
                Text(awgText("Search without cache · up to 15", "Поиск без кэша · до 15 проб"))
            }
        }
    }
    if (state.result == null) state.attempts.lastOrNull()?.let { event ->
        Text("${event.attempt}/${event.total} · ${masqueStage(event.stage)}\n${event.candidate?.choice?.label().orEmpty()}")
    }
}

@Composable
internal fun MasqueSummary(state: WarpViewModel.State) {
    val result = state.result ?: return
    GeneratorCard(if (result.ms != null) awgText("Connection verified", "Подключение подтверждено")
        else awgText("Created · not tested", "Создано · без проверки")) {
        Text(modeName(result.mode) + " · " + result.candidate.choice.label())
        if (result.observed != null) {
            Text(awgText("Observed during test", "Во время проверки") + " · " + result.observed)
        } else if (result.candidate.choice.http == MasqueExporter.Http.AUTO)
            Text(awgText("Active leg unknown", "Активный транспорт неизвестен"))
        result.ms?.let {
            Text(awgText("Response", "Отклик") + " $it ms · " +
                awgText("Selection", "Подбор") + " ${result.elapsedMs} ms")
            Text(awgText("Passed", "Успешно") + " ${result.successful}/${result.attempts}")
            result.verifiedAt?.let {
                Text(awgText("Last successful check", "Последняя успешная проверка") + " · " + checkedAt(it))
            }
            if (result.previousAt != null) {
                Text(awgText("Saved strategy reused and verified", "Сохранённая стратегия проверена и использована") +
                    " · " + checkedAt(result.previousAt))
            } else if (result.candidate.source == "CACHE") {
                Text(awgText("Session strategy reverified", "Стратегия текущего сеанса проверена повторно"))
            }
            if (state.options.reuse && !result.persisted) {
                Text(awgText("No persistent update. Network identity or secure storage may be unavailable.",
                    "Кэш на устройстве не обновлён. Возможно, не удалось определить сеть или открыть хранилище."),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (result.attempts > 1) {
            var details by rememberSaveable { mutableStateOf(false) }
            OutlinedButton(onClick = { details = !details }) { Text(awgText("Attempts", "Попытки")) }
            if (details) state.attempts.filter { it.attempt > 0 }.forEach {
                Text("${it.attempt} · ${it.candidate?.choice?.label()} · ${masqueStage(it.stage)} ${it.ms ?: ""}")
            }
        }
    }
}
