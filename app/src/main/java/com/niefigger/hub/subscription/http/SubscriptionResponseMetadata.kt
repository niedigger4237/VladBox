package com.niefigger.hub.subscription.http

import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.utils.Util

/** Apply HTTP metadata after parsing, reading optional headers only when needed. */
internal object SubscriptionResponseMetadata {
    fun apply(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        readHeader: (String) -> String,
    ) {
        subscription.subscriptionUserinfo =
            readHeader("Subscription-Userinfo")

        // 修改默认名字
        if (proxyGroup.name?.startsWith("Subscription #") == true) {
            var remoteName = readHeader("content-disposition")
            if (remoteName.isNotBlank()) {
                remoteName = Util.decodeFilename(remoteName)
                if (remoteName.isNotBlank()) {
                    proxyGroup.name = remoteName
                }
            }
        }
    }
}
