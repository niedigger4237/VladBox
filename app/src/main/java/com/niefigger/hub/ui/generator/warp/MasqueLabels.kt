package com.niefigger.hub.ui.generator.warp

import com.niefigger.hub.generator.warp.WarpGenerator
import com.niefigger.hub.generator.warp.WarpPresets
import com.niefigger.hub.generator.warp.MasqueStage
import com.niefigger.hub.generator.warp.WarpRegistrationTrace
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Code
import com.niefigger.hub.generator.warp.WarpRegistrationTrace.Step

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
    MasqueStage.HTTPS -> awgText("Tunnel data check failed (DNS/HTTPS)", "Ошибка передачи через туннель (DNS/HTTPS)")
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

internal fun registrationError(event: WarpRegistrationTrace.Event, masque: Boolean): String {
    val action = when (event.step) {
        Step.INIT -> awgText("Starting registration", "Начало регистрации")
        Step.GET -> awgText("GET API preflight", "GET проверка API")
        Step.POST -> awgText("POST registration", "POST регистрация")
        Step.PATCH -> if (masque) awgText("PATCH enrollment", "PATCH привязка MASQUE")
            else awgText("PATCH activation", "PATCH активация WARP")
    }
    val reason = when (event.code) {
        Code.DNS -> awgText("DNS lookup failed", "Ошибка DNS")
        Code.TLS -> awgText("TLS failed", "Ошибка TLS")
        Code.TIMEOUT -> awgText("Timed out", "Истекло время ожидания")
        Code.NETWORK, Code.CONNECT -> awgText("Connection failed", "Ошибка соединения")
        Code.HTTP -> awgText("API refused the request", "API отклонил запрос")
        Code.RATE_LIMIT -> awgText("Registration rate limit", "Лимит регистраций")
        Code.INCOMPLETE_RESPONSE -> awgText("Could not read the complete response", "Не удалось прочитать ответ целиком")
        Code.INVALID_JSON -> awgText("Invalid JSON response", "Некорректный ответ JSON")
        Code.API_REJECTED -> awgText("API error or missing result", "Ошибка API или отсутствует результат")
        Code.INVALID_CREDENTIALS -> awgText("Invalid registration credentials", "Некорректные данные регистрации")
        Code.INVALID_CONFIG, Code.INVALID_ADDRESSES, Code.INVALID_PEER, Code.INVALID_ENDPOINT,
        Code.INVALID_PUBLIC_KEY -> awgText("Invalid enrollment parameters", "Некорректные параметры привязки")
        Code.KEY_GENERATION -> awgText("Could not prepare keys", "Не удалось подготовить ключи")
        else -> awgText("Registration failed", "Ошибка регистрации")
    }
    return buildList {
        add(action)
        add(reason)
        event.host?.let { add(it) }
        add(event.route.name)
        add(event.phase.name)
        event.status?.let { add("HTTP $it") }
        event.apiHttp?.let { add("API $it") }
        event.body?.let {
            val size = "${it.received}/${it.expected ?: "?"}"
            add(awgText("$size bytes", "$size байт"))
        }
        event.retryAt?.let { deadline ->
            val seconds = (deadline - System.currentTimeMillis()).coerceAtLeast(0) / 1000 + 1
            add(awgText("Retry in $seconds s", "Повтор через $seconds с"))
        }
        if (event.step == Step.PATCH && event.phase in setOf(WarpRegistrationTrace.Phase.SEND,
                WarpRegistrationTrace.Phase.HEADERS, WarpRegistrationTrace.Phase.READ)) {
            add(awgText("Activation may have reached the server. No automatic retry.",
                "Запрос активации мог дойти до сервера. Автоповтора нет."))
        }
        if (event.step == Step.POST && event.phase != WarpRegistrationTrace.Phase.KEY_GENERATION &&
            event.code !in setOf(Code.HTTP, Code.RATE_LIMIT, Code.API_REJECTED)) {
            add(awgText("The device may already be registered. No automatic retry.",
                "Устройство могло зарегистрироваться. Автоповтора нет."))
        }
    }.joinToString(" · ")
}
