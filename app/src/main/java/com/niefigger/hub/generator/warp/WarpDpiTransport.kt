package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.model.WarpAccount
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class WarpDpiTransport(private val context: Context) {
    private companion object {
        val registrationLock = Mutex()
    }

    suspend fun register(
        progress: (Int, Int, DpiStrategySelector.Strategy) -> Unit
    ): WarpAccount = registrationLock.withLock {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val calls = RegistrationCalls()
                continuation.invokeOnCancellation { calls.cancel() }
                try {
                    continuation.resume(register(calls, progress))
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }
    }

    private fun register(
        calls: RegistrationCalls,
        progress: (Int, Int, DpiStrategySelector.Strategy) -> Unit
    ): WarpAccount {
        WarpRateLimit.shared.check()
        val revision = AndroidDpiSettings.revision()
        val settings = AndroidDpiSettings.settings(context)
        val (match, account) = DpiStrategySelector.withWorkingStrategy(
            AndroidDpiSettings.available(context, settings),
            AndroidDpiSettings.preferred(context, settings),
            { strategy ->
                val engine = NativeByeDpi.open(strategy)
                try {
                    ApiSession(engine, calls, settings.timeout)
                } catch (failure: Throwable) {
                    engine.close()
                    throw failure
                }
            },
            calls::checkCancelled, progress,
            ApiSession::probe
        ) { match, api ->
            val result = try {
                WarpRegistration.register { method, endpoint, body, token ->
                    WarpRequestPolicy.execute(method, calls::checkCancelled, WarpRateLimit.shared::check) {
                        val call = api.client.newCall(WarpApi.buildRequest(method, endpoint, body, token))
                        calls.execute(call, WarpApi::readResponse)
                    }
                }
            } catch (e: java.io.IOException) {
                calls.checkCancelled()
                AndroidDpiSettings.forgetFailed(context, match, revision)
                throw e
            }
            match to result
        }
        calls.checkCancelled()
        if (settings.rememberSuccessful) AndroidDpiSettings.remember(context, match, revision)
        return account
    }

    private class ApiSession(
        private val engine: NativeByeDpi,
        private val calls: RegistrationCalls,
        private val probeTimeout: Int
    ) : AutoCloseable {
        val client: OkHttpClient = WarpApi.clientBuilder()
            .proxy(Proxy.NO_PROXY)
            .socketFactory(WarpDpiSocketFactory(engine))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != WarpApi.HOST) throw UnknownHostException(hostname)
                    // Give the app's OkHttp version a single route for the private stream.
                    // Native code resolves the only permitted upstream.
                    return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                }
            })
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()

        fun probe(): Boolean {
            val seconds = probeTimeout.toLong()
            val probeClient = client.newBuilder()
                .connectTimeout(seconds, TimeUnit.SECONDS)
                .readTimeout(seconds, TimeUnit.SECONDS)
                .writeTimeout(seconds, TimeUnit.SECONDS)
                .callTimeout(seconds, TimeUnit.SECONDS)
                .build()
            return DpiProbe.repeat(calls::checkCancelled) {
                WarpRateLimit.shared.check()
                // Use a fresh private stream for each read-only probe.
                val request = WarpApi.buildRequest("GET", "reg", null, null).newBuilder()
                    .header("Connection", "close")
                    .build()
                calls.execute(probeClient.newCall(request)) { response ->
                    WarpApi.checkRateLimit(response)
                    if (!DpiProbe.acceptableStatus(response.code)) false
                    else {
                        DpiResponse.drain(response) {}
                        true
                    }
                }
            }
        }

        override fun close() {
            try {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            } finally {
                engine.close()
            }
        }
    }
}
