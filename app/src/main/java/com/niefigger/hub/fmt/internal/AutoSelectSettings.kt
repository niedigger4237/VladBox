package com.niefigger.hub.fmt.internal

import com.google.re2j.Pattern
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.net.URI

internal fun JSONObject.only(vararg keys: String) {
    require(keys().asSequence().all { it in keys })
}

internal fun JSONObject.text(key: String): String = (get(key) as String).also {
    require(it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl))
}

internal fun JSONArray.items(min: Int = 0): List<Any> {
    require(length() in min..1024)
    return (0 until length()).map { get(it) }
}

private fun JSONObject.integer(key: String, range: IntRange): Int {
    val n = get(key)
    require(n is Int || n is Long)
    return n.toString().toInt().also { require(it in range) }
}

private fun JSONObject.number(key: String) = (get(key) as Number).toDouble().also { require(it.isFinite()) }

internal class MissingConnectivityProxy : IllegalArgumentException(
    "Auto Select connectivity requires an explicit proxy member"
)

/** Translate only checked fields. Keep provider tags for costs and resolve the control tag at emission. */
internal object AutoSelectSettings {
    private val component = Regex("""([0-9]+(?:\.[0-9]+)?)(ns|us|µs|ms|s|m|h)""")
    private val nanos = mapOf("ns" to 1L, "us" to 1000L, "µs" to 1000L, "ms" to 1000000L,
        "s" to 1000000000L, "m" to 60000000000L, "h" to 3600000000000L)
    private const val DAY = 86400000000000L

    private fun duration(value: Any, min: Long = 1, max: Long = DAY): String {
        require(value is String && value.length in 2..64)
        var offset = 0
        var total = BigDecimal.ZERO
        for (part in component.findAll(value)) {
            require(part.range.first == offset)
            total += part.groupValues[1].toBigDecimal() * nanos.getValue(part.groupValues[2]).toBigDecimal()
            offset = part.range.last + 1
        }
        require(offset == value.length && total.longValueExact() in min..max)
        return value
    }

    private fun url(value: Any): String {
        require(value is String && value.length in 1..4096)
        val uri = URI(value)
        require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrEmpty() &&
            uri.userInfo == null && uri.fragment == null && !uri.authority.endsWith(':') &&
            (uri.port == -1 || uri.port in 1..65535))
        return value
    }

    fun load(strategy: JSONObject): LoadPolicy? {
        strategy.only("type", "settings")
        val s = if (strategy.has("settings")) strategy.getJSONObject("settings") else JSONObject()
        if (strategy.text("type") != "leastLoad") {
            require(strategy.text("type") in setOf("leastPing", "random", "roundRobin") && s.length() == 0)
            return null
        }
        s.only("expected", "maxRTT", "tolerance", "baselines", "costs")
        return LoadPolicy(buildMap {
            if (s.has("expected")) put("expected", s.integer("expected", 0..1024))
            if (s.has("maxRTT")) put("max_rtt", duration(s.get("maxRTT"), 0))
            if (s.has("tolerance")) put("tolerance", s.number("tolerance").also { require(it in 0.0..1.0) })
            if (s.has("baselines")) put("baselines", s.getJSONArray("baselines").items().map { duration(it) })
            var budget = 65536
            if (s.has("costs")) put("costs", s.getJSONArray("costs").items().map {
                val cost = it as JSONObject
                cost.only("match", "regexp", "value")
                val match = cost.get("match") as String
                val size = match.toByteArray().size
                budget -= size
                require(size in 1..4096 && budget >= 0)
                val regexp = cost.has("regexp") && cost.get("regexp") as Boolean
                if (regexp) Pattern.compile(match)
                val value = if (cost.has("value")) cost.number("value") else 0.0
                require(value.toFloat().isFinite() && (value == 0.0 || value.toFloat() != 0f))
                mapOf("match" to match, "regexp" to regexp, "value" to value)
            })
        })
    }

    fun normalizeProbe(settings: JSONObject): JSONObject {
        if (!settings.has("probeUrl")) return settings
        val alias = settings.get("probeUrl")
        if (alias !is String || (settings.has("probeURL") && settings.get("probeURL") != alias))
            DefinitionProblem.UNSUPPORTED_OBSERVER.reject()
        return JSONObject(settings.toString()).apply {
            remove("probeUrl")
            put("probeURL", alias)
        }
    }

    fun observer(kind: String, settings: JSONObject, tags: Set<String>): Observation = Observation(buildMap {
        val burst = kind == "BURST"
        val options = if (burst) {
            settings.only("pingConfig")
            put("type", "burstObservatory")
            val ping = if (settings.has("pingConfig")) settings.getJSONObject("pingConfig") else JSONObject()
            ping.only("destination", "interval", "timeout", "parallelism", "sampling", "httpMethod",
                "connectivity", "connectivityOutbound")
            val sampling = if (ping.has("sampling")) ping.integer("sampling", 1..1024) else 10
            require(sampling * tags.size <= 65536)
            put("sampling", sampling)
            if (ping.has("destination")) put("destination", url(ping.get("destination")))
            if (ping.has("interval")) put("interval", duration(ping.get("interval"), 10000000000L, 31 * DAY))
            if (ping.has("httpMethod")) put("http_method", ping.text("httpMethod").also {
                require(it == "HEAD" || it == "GET")
            })
            val target = if (ping.has("connectivity")) ping.get("connectivity") as String else ""
            if (target.isNotEmpty()) {
                val control = ping.opt("connectivityOutbound") as? String
                if (control == null || control !in tags) throw MissingConnectivityProxy()
                put("connectivity", url(target))
                put("connectivity_outbound", control)
            } else require(!ping.has("connectivityOutbound"))
            ping
        } else {
            require(kind == "OBSERVATORY")
            val standard = normalizeProbe(settings)
            standard.only("probeURL", "probeInterval", "enableConcurrency", "timeout", "parallelism")
            put("type", "observatory")
            if (standard.has("probeURL")) put("destination", url(standard.get("probeURL")))
            if (standard.has("probeInterval")) put("interval", duration(standard.get("probeInterval"), 1000000L, 31 * DAY))
            if (standard.has("enableConcurrency")) put("enable_concurrency", standard.get("enableConcurrency") as Boolean)
            standard
        }
        if (options.has("timeout")) put("timeout", duration(options.get("timeout"), 1000000L))
        if (options.has("parallelism")) put("parallelism", options.integer("parallelism", 1..32))
    })
}

/** Only native v2 definitions may express weights. Order follows original members. */
internal class SelectionWeights private constructor(val entries: List<Entry>) {
    class Entry(val tag: String, val weight: Int)

    fun native() = entries.map { mapOf("tag" to it.tag, "weight" to it.weight) }

    companion object {
        fun read(source: JSONArray, tags: Set<String>): SelectionWeights {
            val explicit = mutableMapOf<String, Int>()
            for (item in source.items(1)) {
                val row = item as JSONObject
                row.only("tag", "weight")
                val tag = row.text("tag")
                require(tag in tags && tag !in explicit)
                explicit[tag] = row.integer("weight", 1..1_000_000)
            }
            val entries = tags.map { Entry(it, explicit[it] ?: 1) }
            require(entries.sumOf { it.weight.toLong() } <= 1_000_000_000L)
            return SelectionWeights(entries)
        }
    }
}
