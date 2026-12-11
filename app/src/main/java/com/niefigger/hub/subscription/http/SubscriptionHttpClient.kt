package com.niefigger.hub.subscription.http

import android.annotation.SuppressLint
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.util.Util
import com.niefigger.hub.util.network.USER_AGENT
import libcore.Libcore
import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import kotlinx.coroutines.CancellationException
import com.niefigger.hub.util.logging.Logs
import android.os.SystemClock
import android.os.Build
import android.provider.Settings
import com.niefigger.hub.util.android.app
import com.niefigger.hub.database.SubscriptionBean

/** Keep response credentials out of generated toString implementations. */
internal class SubscriptionHttpResponse(
    val body: String,
    private val readHeader: (String) -> String,
) {
    fun header(name: String): String = readHeader(name)
}

/** Transport only: no profile parsing or group/database mutation. */
internal object SubscriptionHttpClient {
    fun effectiveUserAgent(custom: String): String =
        custom.takeIf { it.isNotBlank() } ?: USER_AGENT

    @SuppressLint("Recycle", "HardwareIds")
    fun fetch(link: String, subscription: SubscriptionBean): SubscriptionHttpResponse {
        val customUserAgent = subscription.customUserAgent.orEmpty()
        val start = SystemClock.elapsedRealtime()
        Logs.d(SubscriptionDiagnostics.request(customUserAgent.isNotBlank()))
        return try {
        val insecure = DataStore.allowInsecureOnRequest
        val headers = SubscriptionRequestOptions.build(
            link, subscription.requestHeaders.orEmpty(), subscription.sendDeviceId == true,
            subscription.sendDeviceInfo == true, insecure,
            androidId = { Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID) },
            osVersion = { Build.VERSION.RELEASE.orEmpty() }, model = { Build.MODEL.orEmpty() })
        Logs.d("Subscription request options: additionalHeaders=${headers.size} deviceId=${headers.containsKey("X-HWID")} deviceInfo=${headers.containsKey("X-Device-OS")}")
        val response = Libcore.newHttpClient().apply {
            trySocks5(DataStore.mixedPort)
            tryH3Direct()
            when (DataStore.appTLSVersion) {
                "1.3" -> restrictedTLS()
            }
        }.newRequest().apply {
            if (insecure) {
                allowInsecure()
            }
            setURL(link)
            setUserAgent(effectiveUserAgent(customUserAgent))
            headers.forEach { (name, value) -> setScopedHeader(name, value) }
        }.execute()
        SubscriptionHttpResponse(Util.getStringBox(response.contentString)) { header ->
            Util.getStringBox(response.getHeader(header))
        }.also {
            Logs.d(SubscriptionDiagnostics.transportSuccess(SystemClock.elapsedRealtime() - start))
        }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never propagate or log native exception text; it may include credentials.
            val kind = SubscriptionError.fromTransportMessage(e.message)
            Logs.w(SubscriptionDiagnostics.transportFailure(kind, SystemClock.elapsedRealtime() - start))
            throw subscriptionFailure(kind)
        }
    }
}
