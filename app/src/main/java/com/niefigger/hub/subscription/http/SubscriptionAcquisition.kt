package com.niefigger.hub.subscription.http

import com.niefigger.hub.subscription.parse.SubscriptionFormatParser
import com.niefigger.hub.fmt.internal.DefinitionFailure
import com.niefigger.hub.fmt.internal.DefinitionProblem
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.parse.SubscriptionResponsePolicy
import com.niefigger.hub.subscription.parse.SubscriptionResponseClassifier
import com.niefigger.hub.subscription.error.SubscriptionError
import com.niefigger.hub.subscription.error.subscriptionFailure
import kotlinx.coroutines.CancellationException
import com.niefigger.hub.util.logging.Logs
import androidx.core.net.toUri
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
        group: ProxyGroup, subscription: SubscriptionBean, allowDeviceRetry: Boolean, review: com.niefigger.hub.subscription.parse.ReviewDecision? = null,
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
                loadResolved(group, subscription, resolved, review)
            } finally {
                subscription.sendDeviceId = previous
            }
        }
        subscription.sendDeviceId = result.enabled
        return result.value
    }

    private suspend fun loadResolved(
        proxyGroup: ProxyGroup, subscription: SubscriptionBean, resolvedLink: String, review: com.niefigger.hub.subscription.parse.ReviewDecision? = null,
    ): Loaded {
        val audit = SubscriptionAudit(proxyGroup.id, subscription.responseFormat, resolvedLink.startsWith("content://"))
        return try {
            readResponse(proxyGroup, subscription, resolvedLink, audit, review).also { audit.accepted(it.proxies) }
        } catch (e: Exception) {
            audit.failed(e)
            throw e
        } finally {
            Logs.i(audit.summary())
        }
    }

    private suspend fun readResponse(proxyGroup: ProxyGroup, subscription: SubscriptionBean,
        resolvedLink: String, audit: SubscriptionAudit, review: com.niefigger.hub.subscription.parse.ReviewDecision?): Loaded {
        val proxies: List<AbstractBean>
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

            proxies = parseResponse(contentText ?: throw subscriptionFailure(SubscriptionError.NO_PROFILES),
                resolvedLink, subscription, audit, "", review)
            requireUsable(proxies)
        } else {

            val response = SubscriptionHttpClient.fetch(resolvedLink, subscription)
            currentCoroutineContext().ensureActive()
            Logs.d(SubscriptionDiagnostics.response(response))
            // Diagnostics must never affect the result of a valid import.
            Logs.d(SubscriptionDiagnostics.structure(response))
            proxies = parseResponse(response.body, resolvedLink, subscription, audit, response.header("Content-Type"), review)
            requireUsable(proxies)
            metadata = SubscriptionResponseMetadata.read(proxyGroup.name, response::header)
        }
        return Loaded(proxies, metadata)
    }

    private suspend fun parseResponse(body: String, link: String, subscription: SubscriptionBean,
        audit: SubscriptionAudit, media: String, review: com.niefigger.hub.subscription.parse.ReviewDecision?): List<AbstractBean> {
        val proxies = try {
            audit.response(body, media)
            SubscriptionResponseClassifier.problem(body)?.let { throw subscriptionFailure(it) }
            val expected = SubscriptionFormatNegotiation.expectation(link, subscription.responseFormat)
            SubscriptionFormatParser.parseRaw(body, allowAutoSelectDefinitions = true, audit = audit, review = review,
                requireXray = expected == SubscriptionFormatNegotiation.Expectation.XRAY_JSON)
                ?: throw subscriptionFailure(SubscriptionError.NO_PROFILES)
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.niefigger.hub.subscription.error.SubscriptionFailure) {
            Logs.w(SubscriptionDiagnostics.rejected(e.kind))
            throw e
        } catch (e: Exception) {
            val kind = when ((e as? DefinitionFailure)?.problem) {
                DefinitionProblem.FORMAT_MISMATCH -> SubscriptionError.XRAY_JSON_REQUIRED
                DefinitionProblem.XHTTP_MODE -> SubscriptionError.XHTTP_MODE
                DefinitionProblem.XHTTP_EXTRA -> SubscriptionError.XHTTP_EXTRA
                DefinitionProblem.XHTTP_DOWNLOAD -> SubscriptionError.XHTTP_DOWNLOAD
                DefinitionProblem.XHTTP_TLS -> SubscriptionError.XHTTP_TLS
                DefinitionProblem.XHTTP_NETWORK -> SubscriptionError.XHTTP_NETWORK
                DefinitionProblem.XHTTP_RUNTIME -> SubscriptionError.XHTTP_RUNTIME
                DefinitionProblem.XHTTP_ADDRESS -> SubscriptionError.XHTTP_ADDRESS
                else -> SubscriptionError.INVALID_CONFIG
            }
            Logs.w(SubscriptionDiagnostics.rejected(kind))
            audit.failed(e)
            throw subscriptionFailure(kind)
        }
        currentCoroutineContext().ensureActive()
        Logs.d(SubscriptionDiagnostics.parsed(proxies.size,
            SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)))
        Logs.d(SubscriptionDiagnostics.topology(proxies))
        Logs.d(SubscriptionDiagnostics.autoSelect(proxies))
        return proxies
    }

    private fun requireUsable(proxies: List<AbstractBean>) {
        if (proxies.isEmpty()) throw subscriptionFailure(SubscriptionError.NO_PROFILES)
        proxies.forEach(com.niefigger.hub.fmt.internal.AutoSelectAdmission::checkProfile)
        if (SubscriptionResponsePolicy.containsOnlyUnavailableSentinels(proxies)) {
            Logs.w("Subscription response rejected: only unavailable VLESS sentinels")
            throw subscriptionFailure(SubscriptionError.UNAVAILABLE_PROFILES)
        }
    }
}
