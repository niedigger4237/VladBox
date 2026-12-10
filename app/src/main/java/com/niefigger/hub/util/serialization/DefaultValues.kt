package com.niefigger.hub.util.serialization

import com.niefigger.hub.fmt.Serializable

fun <T : Serializable> T.applyDefaultValues(): T {
    initializeDefaultValues()
    return this
}
