package com.niefigger.hub.config.wireguard.proton

import org.json.JSONObject

/** Declarative NF Core I1 settings for the managed WARP outer endpoint only. */
internal object ProtonNativeAwg {
    enum class Profile(val protocol: String, val browser: String = "") {
        QUIC("quic"), CHROME("quic", "chrome"), FIREFOX("quic", "firefox"),
        DNS("dns"), STUN("stun"), SIP("sip")
    }

    private val label = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private fun validDomain(value: String): Boolean {
        val name = value.removeSuffix(".")
        return name.length in 1..253 && name.split('.').all { label.matches(it) } &&
            !name.matches(Regex("[0-9]+(?:\\.[0-9]+){3}"))
    }

    /** Generated legacy I1/I2 are replaced together; explicit user profiles are never rewritten. */
    fun applyGenerated(options: JSONObject, profile: Profile, domain: String) {
        require(profile == Profile.STUN || validDomain(domain)) { "Invalid native AWG domain" }
        options.remove("i1")
        options.remove("i2")
        options.put("ip", profile.protocol)
        if (profile == Profile.STUN) options.remove("id") else options.put("id", domain.removeSuffix("."))
        if (profile.browser.isEmpty()) options.remove("ib") else options.put("ib", profile.browser)
        validate(options)
    }

    fun validate(options: JSONObject) {
        if (!options.has("ip") && !options.has("id") && !options.has("ib")) return
        fun field(key: String): String {
            if (!options.has(key)) return ""
            return options.opt(key) as? String ?: throw IllegalArgumentException("Invalid native AWG field")
        }
        val protocol = field("ip")
        val domain = field("id")
        val browser = field("ib")
        require(Profile.entries.any { it.protocol == protocol && it.browser == browser }) {
            "Unsupported native AWG profile"
        }
        require(field("i1").isEmpty()) { "Native AWG conflicts with explicit I1" }
        require(if (protocol == "stun") domain.isEmpty() || validDomain(domain) else validDomain(domain)) {
            "Invalid native AWG domain"
        }
    }
}
