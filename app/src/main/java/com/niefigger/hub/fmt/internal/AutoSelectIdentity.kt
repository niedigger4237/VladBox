package com.niefigger.hub.fmt.internal

import java.security.MessageDigest

/** Private Binder identity, not a display or diagnostic value. */
internal object AutoSelectIdentity {
    fun digest(bean: AutoSelectBean): String =
        MessageDigest.getInstance("SHA-256").digest(bean.definition.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
}
