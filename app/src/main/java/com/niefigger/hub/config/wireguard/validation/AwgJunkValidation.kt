package com.niefigger.hub.config.wireguard.validation

/** Shared application bounds for exported junk packet parameters. */
internal object AwgJunkValidation {
    fun validate(count: Int, min: Int, max: Int, wireSock: Boolean = false) {
        val limit = if (wireSock) 1280 else 65535
        require(count in 0..128) { "Jc must be between 0 and 128" }
        require(min in 0..limit && max in min..limit) {
            "Jmin and Jmax must be ordered and between 0 and $limit"
        }
    }
}
