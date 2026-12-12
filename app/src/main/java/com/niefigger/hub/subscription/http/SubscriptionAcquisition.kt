package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.parse.SubscriptionResponsePolicy
import com.niefigger.hub.subscription.parse.SubscriptionResponseClassifier
import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import kotlinx.coroutines.CancellationException
import com.niefigger.hub.util.logging.Logs
import androidx.core.net.toUri
import com.niefigger.hub.R
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.database.DataStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.util.android.app

/** Acquire and parse subscription content before refresh preparation or persistence. */
internal object SubscriptionAcquisition {
    class Loaded(val proxies: List<AbstractBean>, val metadata: SubscriptionResponseMetadata.Snapshot?)

    suspend fun load(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, link: String,
    ): Loaded = loadResolved(proxyGroup, subscription, SubscriptionResolver.resolve(link))

    /** A confirmed first import may negotiate a stable identifier once.
     * Never change an existing group's settings on refresh. */
    suspend fun loadForImport(
        group: ProxyGroup, subscription: SubscriptionBean, allowDeviceRetry: Boolean,
    ): Loaded {
        require(group.id == 0L)
        val resolved = SubscriptionResolver.resolve(subscription.link)
        val previous = subscription.sendDeviceId == true
        val result = SubscriptionHwidRetry.load(previous, {
            allowDeviceRetry && !DataStore.allowInsecureOnRequest &&
                SubscriptionRequestOptions.origin(resolved) != null
        }) { enabled ->
            currentCoroutineContext().ensureActive()
            subscription.sendDeviceId = enabled
            try {
                loadResolved(group, subscription, resolved)
            } finally {
                subscription.sendDeviceId = previous
            }
        }
        subscription.sendDeviceId = result.enabled
        return result.value
    }

    private suspend fun loadResolved(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, resolvedLink: String,
    ): Loaded {
        var proxies: List<AbstractBean>
        var metadata: SubscriptionResponseMetadata.Snapshot? = null
        if (resolvedLink.startsWith("content://")) {
            val context = currentCoroutineContext()
            val contentText = try {
                app.contentResolver.openInputStream(resolvedLink.toUri())?.use {
                    SubscriptionBodyLimit.read(it) { context.ensureActive() }
                }
            } catch (_: SubscriptionBodyTooLarge) {
                throw subscriptionFailure(SubscriptionError.RESPONSE_TOO_LARGE)
            }

            proxies = contentText?.let {
                val body = validatedBody(it, resolvedLink, subscription)
                SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true)
            }
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
        } else {

            val response = SubscriptionHttpClient.fetch(resolvedLink, subscription)
            currentCoroutineContext().ensureActive()
            Logs.d(SubscriptionDiagnostics.response(response))
            SubscriptionResponseClassifier.problem(response.body)?.let {
                Logs.w(SubscriptionDiagnostics.rejected(it))
                throw subscriptionFailure(it)
            }
            // Diagnostics must never affect the result of a valid import.
            Logs.d(SubscriptionDiagnostics.structure(response))
            proxies = try {
                val body = validatedBody(response.body, resolvedLink, subscription)
                SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true)
                    ?: throw subscriptionFailure(SubscriptionError.NO_PROFILES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: com.niefigger.hub.subscription.error.SubscriptionFailure) {
                Logs.w(SubscriptionDiagnostics.rejected(e.kind))
                throw e
            } catch (_: Exception) {
                Logs.w(SubscriptionDiagnostics.rejected(SubscriptionError.INVALID_CONFIG))
                throw subscriptionFailure(SubscriptionError.INVALID_CONFIG)
            }
            Logs.d(SubscriptionDiagnostics.parsed(proxies.size,
                SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)))
            Logs.d(SubscriptionDiagnostics.topology(proxies))
            Logs.d(SubscriptionDiagnostics.autoSelect(proxies))
            requireUsable(proxies)
            metadata = SubscriptionResponseMetadata.read(proxyGroup.name, response::header)
        }
        requireUsable(proxies)
        return Loaded(proxies, metadata)
    }

    private fun validatedBody(body: String, link: String, subscription: SubscriptionBean): String =
        when (SubscriptionFormatNegotiation.expectation(link, subscription.responseFormat)) {
            SubscriptionFormatNegotiation.Expectation.AUTO -> body
            SubscriptionFormatNegotiation.Expectation.XRAY_JSON -> {
                val document = SubscriptionFormatNegotiation.xrayDocument(body)
                Logs.d(SubscriptionDiagnostics.format(SubscriptionFormatNegotiation.Expectation.XRAY_JSON, document != null))
                document ?: throw subscriptionFailure(SubscriptionError.XRAY_JSON_REQUIRED)
            }
        }

    private fun requireUsable(proxies: List<AbstractBean>) {
        if (proxies.isEmpty()) throw subscriptionFailure(SubscriptionError.NO_PROFILES)
        if (proxies.any { it is com.niefigger.hub.fmt.internal.AutoSelectBean }) {
            Logs.w(SubscriptionDiagnostics.rejected(SubscriptionError.AUTO_SELECT_NOT_READY))
            throw subscriptionFailure(SubscriptionError.AUTO_SELECT_NOT_READY)
        }
        if (SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)) {
            Logs.w("Subscription response rejected: only unavailable VLESS sentinels")
            throw subscriptionFailure(SubscriptionError.UNAVAILABLE_PROFILES)
        }
    }
}
