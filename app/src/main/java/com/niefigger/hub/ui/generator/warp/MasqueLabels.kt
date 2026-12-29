package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.generator.warp.MasqueStage

internal fun awgText(en: String, ru: String) =
    if (java.util.Locale.getDefault().language == "ru") ru else en

internal fun awgConflict(s: WarpGenerator.Settings): String? = when {
    !s.ipv6 -> awgText("Enable IPv6 for verification.", "Для проверки включите IPv6.")
    s.excludeLan || s.sites.isNotEmpty() -> awgText("Remove split routes or use Manual.", "Уберите исключения маршрутов или выберите ручной режим.")
    s.endpointMode != WarpPresets.EndpointMode.RANDOM -> awgText("Choose a random endpoint or use Manual.", "Выберите случайный адрес или ручной режим.")
    s.nativeProfile != null || s.domain.isNotBlank() || s.i.any { it.isNotBlank() } ->
        awgText("Custom signatures, domains and profiles require Manual.", "Собственные сигнатуры, домены и профили требуют ручного режима.")
    s.awg31Enabled && (s.randomTrailers || s.disableCookies) ->
        awgText("Disable RandomTrailers and DisableCookies or use Manual.", "Отключите RandomTrailers и DisableCookies или выберите ручной режим.")
    else -> null
}

internal fun masqueStage(stage: MasqueStage) = when (stage) {
    MasqueStage.PROBE -> awgText("Tunnel · DNS · HTTPS", "Туннель · DNS · HTTPS")
    MasqueStage.CONFIG -> awgText("Invalid configuration", "Неверная конфигурация")
    MasqueStage.TLS -> awgText("TLS failure", "Ошибка TLS")
    MasqueStage.CONNECT_IP -> awgText("CONNECT-IP failed", "Ошибка CONNECT-IP")
    MasqueStage.DNS -> awgText("DNS failed", "Ошибка DNS")
    MasqueStage.HTTPS -> awgText("HTTPS failed", "Ошибка HTTPS")
    MasqueStage.TIMEOUT -> awgText("Time limit", "Тайм-аут")
    MasqueStage.NETWORK_CHANGED -> awgText("Network changed", "Сеть сменилась")
    MasqueStage.CONNECTION -> awgText("Connection failed", "Ошибка соединения")
    MasqueStage.EXHAUSTED -> awgText("No verified candidate", "Нет проверенного варианта")
    MasqueStage.CANCELLED -> awgText("Cancelled", "Отменено")
    MasqueStage.CACHE -> awgText("Rechecking cached settings", "Повторная проверка из кэша")
    MasqueStage.VERIFIED, MasqueStage.SELECTED -> awgText("Verified", "Проверено")
    MasqueStage.CREATED -> awgText("Not tested", "Без проверки")
    MasqueStage.START, MasqueStage.CANDIDATE -> awgText("Preparing", "Подготовка")
    MasqueStage.RELEASE -> awgText("Closing", "Закрытие")
}
