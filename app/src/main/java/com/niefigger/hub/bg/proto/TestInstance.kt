package com.niefigger.hub.bg.proto

import com.google.gson.JsonParser
import com.niefigger.hub.generator.warp.MasqueTrace
import com.niefigger.hub.bg.GuardedProcessPool
import com.niefigger.hub.bg.VpnTestStartupBarrier
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.buildConfig
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import com.niefigger.hub.bg.core.LibcoreBox
import libcore.Libcore
import com.niefigger.hub.net.LocalResolverImpl

class TestInstance(profile: ProxyEntity, val link: String, private val timeout: Int) :
    BoxInstance(profile) {

    private var prepared = false

    enum class Phase { CONFIG, START, EXCHANGE }

    suspend fun doTest(onPhase: (Phase) -> Unit = {}): Int = withContext(Dispatchers.IO) {
        // Build once, before admission, so nested chains and JSON overrides
        // are classified from the actual outbound configuration.
        buildConfig()
        val json = JsonParser.parseString(config.config).asJsonObject
        val types = listOf("outbounds", "endpoints").flatMap { key ->
            json.getAsJsonArray(key)?.mapNotNull { item ->
                if (item.isJsonObject) item.asJsonObject.get("type")?.asString else null
            }.orEmpty()
        }
        val heavy = TestConcurrencyPolicy.isHeavy(
            types, config.externalIndex.any { it.chain.isNotEmpty() }, profile.isRawCoreConfig()
        )
        TestCoreAdmission.withSlot(heavy) {
            VpnTestStartupBarrier.gate.acquireTest().use {
                ensureActive()
                // Keep both admission permits until the native call and external
                // plugin guards are finished. Cancellation may not free them early.
                val fatal = CompletableDeferred<java.io.IOException>()
                val pool = GuardedProcessPool {
                    Logs.w(it)
                    fatal.complete(it)
                }
                processes = pool
                try {
                    use {
                        coroutineScope {
                            val worker = async {
                                init()
                                ensureActive()
                                // GuardedProcessPool.start is Main-thread-owned.
                                // Keep the blocking native startup on IO.
                                withContext(Dispatchers.Main.immediate) { launchPlugins() }
                                ensureActive()
                                onPhase(Phase.START)
                                startCore()
                                if (processes.processCount > 0) delay(500)
                                ensureActive()
                                onPhase(Phase.EXCHANGE)
                                val trace = currentCoroutineContext()[MasqueTrace]
                                val latency = if (trace == null) {
                                    box.urlTest(link, timeout)
                                } else {
                                    // Only the isolated MASQUE generator installs this context.
                                    val raw = (box as? LibcoreBox)?.raw ?: error("Missing MASQUE instance")
                                    val result = try {
                                        raw.probeMasque()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        ensureActive()
                                        // A published CONNECT-IP session is evidence of tunnel setup
                                        // only. The failed DNS/HTTPS exchange must never count as a hit.
                                        throw trace.failure(raw.masqueMetrics("proxy"))
                                    }
                                    ensureActive()
                                    trace.accept(result.substringAfter('|', ""))
                                    check(trace.summary != null)
                                    result.substringBefore('|').toInt()
                                }
                                ensureActive()
                                latency
                            }
                            try {
                                select<Int> {
                                    worker.onAwait { it }
                                    fatal.onAwait { throw it }
                                }
                            } finally {
                                worker.cancel()
                                fatal.cancel()
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        // close() cancels the guards asynchronously; wait for their
                        // cleanup before letting the next temporary core start.
                        pool.cancel()
                        pool.coroutineContext[Job]?.join()
                    }
                }
            }
        }
    }

    override fun buildConfig() {
        if (!prepared) {
            config = buildConfig(profile, true)
            prepared = true
        }
    }

    override suspend fun loadConfig() {
        // don't call destroyAllJsi here
        // Never dump credential-bearing test configurations, even in debug builds.
        box = LibcoreBox(Libcore.newSingBoxInstance(config.config, LocalResolverImpl))
    }

}
