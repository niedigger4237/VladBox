package com.niefigger.hub.subscription.parse

import java.security.PrivateKey

/**
 * Explicitly supplied, authorized keys only. There is no shared key table,
 * network lookup or built-in third-party key material.
 */
internal interface HappKeyProvider {
    fun legacyKey(generation: Int): PrivateKey?
    fun crypt5Key(marker: String): PrivateKey?

    object None : HappKeyProvider {
        override fun legacyKey(generation: Int): PrivateKey? = null
        override fun crypt5Key(marker: String): PrivateKey? = null
    }
}
