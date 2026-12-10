package com.niefigger.hub.fmt

import com.niefigger.hub.SingBoxOptions.MyOptions
import com.niefigger.hub.util.JavaUtil.gson
import com.niefigger.hub.util.Util

/** Serialize generated options (including global Custom JSON), then apply the profile override. */
internal fun serializeManagedConfig(options: MyOptions, profileCustomJson: () -> String): String {
    val configMap = options.asMap()
    Util.mergeJSON(configMap, profileCustomJson())
    return gson.toJson(configMap)
}
