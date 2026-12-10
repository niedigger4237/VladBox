package com.niefigger.hub.data.preferences

import com.niefigger.hub.Key
import com.niefigger.hub.util.network.parsePort

/** Global preference initialization and local port encoding; storage remains owned by DataStore. */
internal object GlobalSettingsPolicy {
    fun initGlobal(
        readString: (String) -> String?,
        writeSpeedInterval: (Int) -> Unit,
        readMixedPort: () -> Int,
        writeMixedPort: (Int) -> Unit,
    ) {
        if (readString(Key.SPEED_INTERVAL) == null) {
            writeSpeedInterval(1000)
        }
        if (readString(Key.MIXED_PORT) == null) {
            writeMixedPort(readMixedPort())
        }
    }


    fun getLocalPort(
        key: String,
        default: Int,
        readString: (String) -> String?,
        readUserIndex: () -> Int,
    ): Int {
        return parsePort(readString(key), default + readUserIndex())
    }

    fun saveLocalPort(
        key: String,
        value: Int,
        writeString: (String, String) -> Unit,
    ) {
        writeString(key, "$value")
    }
}
