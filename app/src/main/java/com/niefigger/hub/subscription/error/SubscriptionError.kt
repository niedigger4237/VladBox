package com.niefigger.hub.subscription.error

import com.niefigger.hub.R
import com.niefigger.hub.util.android.app

internal enum class SubscriptionError(val messageRes: Int) {
    HTML_RESPONSE(R.string.subscription_html_response),
    EMPTY_RESPONSE(R.string.subscription_empty_response),
    HTTP_FAILURE(R.string.subscription_http_failure),
    RESPONSE_TOO_LARGE(R.string.subscription_response_too_large),
    IDENTITY_STORAGE_FAILURE(R.string.subscription_identity_storage_failure),
    ACCESS_DENIED(R.string.subscription_access_denied),
    XHTTP_MODE(R.string.as_xhttp_mode),
    XHTTP_EXTRA(R.string.as_xhttp_extra),
    XHTTP_DOWNLOAD(R.string.as_xhttp_download),
    XHTTP_TLS(R.string.as_xhttp_tls),
    XHTTP_NETWORK(R.string.as_xhttp_network),
    XHTTP_RUNTIME(R.string.as_xhttp_runtime),
    XHTTP_ADDRESS(R.string.as_xhttp_address),
    INVALID_CONFIG(R.string.subscription_invalid_config),
    XRAY_JSON_REQUIRED(R.string.subscription_xray_json_required),
    AUTO_SELECT_REFRESH_LOSS(R.string.subscription_auto_select_refresh_loss),
    NO_PROFILES(R.string.no_proxies_found),
    UNAVAILABLE_PROFILES(R.string.subscription_unavailable_response),
    HAPP_ENCRYPTED_UNAVAILABLE(R.string.happ_local_missing),
    HAPP_INVALID_LINK(R.string.happ_invalid_subscription),
    INCY_INVALID_LINK(R.string.incy_invalid_subscription);

    companion object {
        // Only the direct status prefix produced by Libcore is recognized.
        // Combined H3 errors or arbitrary response content are not interpreted.
        fun fromTransportMessage(message: String?): SubscriptionError =
            when {
                message == "HTTP response exceeds size limit" -> RESPONSE_TOO_LARGE
                message?.let { Regex("^HTTP (401|403)(?: |:|$)").containsMatchIn(it) } == true -> ACCESS_DENIED
                else -> HTTP_FAILURE
            }
    }
}

internal class SubscriptionFailure(val kind: SubscriptionError, message: String) :
    IllegalStateException(message)

internal fun subscriptionFailure(kind: SubscriptionError): SubscriptionFailure =
    SubscriptionFailure(kind, app.getString(kind.messageRes))
