package com.niefigger.hub.generator.warp

import com.niefigger.hub.config.wireguard.WarpConfExporter
import com.niefigger.hub.config.wireguard.proton.ProtonDiagnostics
import com.niefigger.hub.config.wireguard.proton.ProtonWarpProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal enum class MasqueStage {
    START, CACHE, CANDIDATE, PROBE, RELEASE, VERIFIED, CONFIG, TLS, CONNECT_IP, DNS, HTTPS,
    CONNECTION, TIMEOUT, NETWORK_CHANGED, CANCELLED, EXHAUSTED, SELECTED, CREATED
}

internal data class MasqueEvent(val stage: MasqueStage, val attempt: Int, val total: Int,
                               val candidate: MasqueCandidate? = null, val ms: Int? = null) {
    // Log fields are all closed vocabulary or bounded numbers. Do not log the display label.
    fun line() = buildString {
        append("MASQUE_").append(stage.name)
        append(" attempt=").append(attempt).append('/').append(total)
        candidate?.let { append(" http=").append(it.choice.http.name).append(" source=").append(it.source) }
        ms?.let { append(" ms=").append(it) }
    }
}

internal data class MasqueResult(
    val mode: MasqueMode, val candidate: MasqueCandidate, val attempts: Int, val ms: Int?, val elapsedMs: Long,
    val successful: Int, val verifiedAt: Long? = null, val previousAt: Long? = null,
    val persisted: Boolean = false, val observed: String? = null
)

internal class MasqueFailure(val stage: MasqueStage) : Exception(stage.name)

/** Only ephemeral hints and failure counts live here. Durable hits always go through
 * the same account, policy, network and full-tunnel checks as fresh candidates. */
internal class MasqueSelection(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val perAttempt: Long = 27000,
    private val totalTime: Long = 90000,
    private val cache: MasqueStrategyCache? = null
) {
    private class History(var success: MasqueResult?, var at: Long) {
        val errors = ArrayDeque<Pair<MasqueChoice, MasqueStage>>()
    }
    private val history = LinkedHashMap<Any, History>(8, 0.75f, true)
    fun clear() = history.clear()

    private fun record(network: Any?, reuse: Boolean): History? {
        if (!reuse || network == null) return null
        val known = history[network]
        if (known != null && now() - known.at in 0 until 1_800_000L) return known
        val entry = History(null, now())
        history[network] = entry
        if (history.size > 8) history.remove(history.keys.first())
        return entry
    }

    /** Only the generated node enters the ephemeral graph. No direct route, host DNS,
     * token, device id or re-enrollment. Check the actual bytes selected for export. */
    fun probeConfig(raw: String): String {
        val node = JSONObject(raw)
        require(node.getString("type") == "masque" && !node.has("detour") && !node.has("profile"))
        require(!node.getBoolean("system") && !node.getJSONObject("tls").getBoolean("insecure"))
        val credentials = node.getJSONObject("credentials")
        require(credentials.getString("public_key").isNotBlank() && credentials.getString("private_key").isNotBlank())
        val config = JSONObject().put("outbounds", JSONArray().put(node.put("tag", "proxy")))
            .put("route", JSONObject().put("final", "proxy"))
        return ProtonWarpProbe.config(config.toString(), ProtonWarpProbe.Stage.WARP)
    }

    private fun failure(e: Exception) = when (ProtonDiagnostics.classify(e)) {
        ProtonDiagnostics.Code.TLS -> MasqueStage.TLS
        ProtonDiagnostics.Code.DNS -> MasqueStage.DNS
        ProtonDiagnostics.Code.HTTP_STATUS -> MasqueStage.HTTPS
        ProtonDiagnostics.Code.TIMEOUT -> MasqueStage.TIMEOUT
        ProtonDiagnostics.Code.CORE_CREATE, ProtonDiagnostics.Code.INVALID_CONFIG,
        ProtonDiagnostics.Code.INVALID_INPUT -> MasqueStage.CONFIG
        else -> MasqueStage.CONNECTION
    }

    suspend fun run(
        account: MasqueAccount, candidates: List<MasqueCandidate>, options: MasqueOptions,
        extended: Boolean, network: suspend () -> Any?, probe: (suspend (String) -> Int)?,
        report: (MasqueEvent) -> Unit, policy: String = ""
    ): Pair<WarpConfExporter.Output, MasqueResult> {
        require(candidates.isNotEmpty() && options.budget in 1..15)
        val start = now()
        if (!options.mode.active) {
            val one = candidates.first()
            val output = withContext(Dispatchers.Default) { MasqueExporter.render(account, one.choice.settings()) }
            report(MasqueEvent(MasqueStage.CREATED, 0, 0, one))
            return output to MasqueResult(options.mode, one, 0, null, now() - start, 0)
        }
        requireNotNull(probe)
        require(candidates.all { it.choice.format == MasqueExporter.Format.NF_CORE })
        val budget = when {
            options.mode == MasqueMode.EXHAUSTIVE -> options.budget
            extended -> 15
            else -> 6
        }
        val total = minOf(budget, candidates.distinctBy { it.choice }.size)
        var attempts = 0
        var passed = 0
        var best: Pair<WarpConfExporter.Output, MasqueResult>? = null
        var last = MasqueStage.EXHAUSTED
        var ticket: MasqueStrategyCache.Ticket? = null
        var rejectedHint = false
        fun emit(stage: MasqueStage, candidate: MasqueCandidate? = null, ms: Int? = null) =
            report(MasqueEvent(stage, attempts, total, candidate, ms))
        emit(MasqueStage.START)
        try {
            val result = withTimeoutOrNull(if (budget > 6) totalTime * 2 else totalTime) {
                val key = network()
                suspend fun stable() {
                    currentCoroutineContext().ensureActive()
                    if (network() != key) throw MasqueFailure(MasqueStage.NETWORK_CHANGED)
                    currentCoroutineContext().ensureActive()
                }
                val disk = cache?.takeIf { options.reuse && key is MasqueNetwork && key.durable != null }
                val lookup = if (disk != null) optionalCache {
                    disk.lookup(account, key as MasqueNetwork, policy, candidates)
                } else null
                ticket = lookup
                val memo = record(key, options.reuse)
                // A durable scope must never silently reuse an in-memory hit after another editor cleared the file.
                val hint = if (disk != null) lookup?.candidate else memo?.success?.candidate?.choice
                val cached = hint?.takeIf { old -> !extended && candidates.any { it.choice == old } }
                if (cached != null) emit(MasqueStage.CACHE, MasqueCandidate(cached, "CACHE"))
                val ordered = (listOfNotNull(cached?.let { MasqueCandidate(it, "CACHE") }) +
                    candidates).distinctBy { it.choice }
                val rejected = mutableSetOf<MasqueEdge>()
                for (candidate in ordered) {
                    if (attempts >= budget) break
                    val choice = candidate.choice
                    if (choice.address in rejected || choice.fallback in rejected) continue
                    if (attempts > 0) stable()
                    attempts++
                    emit(MasqueStage.CANDIDATE, candidate)
                    val (output, config) = withContext(Dispatchers.Default) {
                        val out = MasqueExporter.render(account, choice.settings())
                        out to probeConfig(out.text)
                    }
                    emit(MasqueStage.PROBE, candidate)
                    var failed = MasqueStage.TIMEOUT
                    val trace = MasqueTrace()
                    val ms = try {
                        withTimeoutOrNull(perAttempt) {
                            val latency = withContext(trace) { probe(config) }
                            if (choice.http != MasqueExporter.Http.AUTO && trace.observedHttp != null &&
                                trace.observedHttp != choice.http) throw MasqueFailure(MasqueStage.CONFIG)
                            latency
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = if (e is MasqueFailure) e.stage else failure(e)
                        null
                    } finally {
                        // Cancellation is structured. Native cleanup must complete before another attempt.
                        emit(MasqueStage.RELEASE, candidate)
                    }
                    stable()
                    if (ms == null || ms !in 1..30000) {
                        last = if (ms != null) MasqueStage.HTTPS else failed
                        emit(last, candidate)
                        if (memo?.success?.candidate?.choice == choice) memo.success = null
                        if (choice == lookup?.candidate && (last == MasqueStage.TLS || last == MasqueStage.CONFIG))
                            rejectedHint = true
                        if (memo != null) {
                            if (memo.errors.size >= 8) memo.errors.removeFirst()
                            memo.errors.addLast(choice to last)
                        }
                        if (last == MasqueStage.TLS && choice.fallback == null) rejected.add(choice.address)
                        if (last == MasqueStage.CONFIG) break
                        continue
                    }
                    emit(MasqueStage.VERIFIED, candidate, ms)
                    passed++
                    val prior = best?.second
                    // A previous failure on this exact tuple loses an otherwise equal tie.
                    fun failures(c: MasqueChoice) = memo?.errors?.count { it.first == c } ?: 0
                    if (prior == null || ms < requireNotNull(prior.ms) ||
                        ms == prior.ms && failures(choice) < failures(prior.candidate.choice)) {
                        best = output to MasqueResult(options.mode, candidate, attempts, ms, now() - start, passed,
                            observed = trace.summary,
                            verifiedAt = cache?.clock?.invoke() ?: System.currentTimeMillis(),
                            previousAt = lookup?.checkedAt?.takeIf { candidate.source == "CACHE" })
                    }
                    if (options.mode == MasqueMode.ADAPTIVE) break
                }
                val winner = best ?: throw MasqueFailure(last)
                stable()
                val summary = winner.second.copy(attempts = attempts, elapsedMs = now() - start, successful = passed)
                if (memo != null) {
                    memo.at = now()
                    if (disk == null) memo.success = summary
                }
                winner.first to summary
            } ?: throw MasqueFailure(MasqueStage.TIMEOUT)
            currentCoroutineContext().ensureActive()
            val verified = result.second
            val persisted = ticket?.let { token ->
                optionalCache {
                    cache!!.remember(token, verified.candidate.choice, requireNotNull(verified.ms),
                        requireNotNull(verified.verifiedAt))
                }
            } == true
            currentCoroutineContext().ensureActive()
            emit(MasqueStage.SELECTED, verified.candidate, verified.ms)
            MasqueTrace.lastGeneratorCheck = verified.observed
            return result.first to verified.copy(persisted = persisted)
        } catch (e: CancellationException) {
            emit(MasqueStage.CANCELLED)
            throw e
        } catch (e: MasqueFailure) {
            // Temporary outages and cancellations do not delete or refresh an earlier success.
            if (rejectedHint && e.stage != MasqueStage.NETWORK_CHANGED) {
                ticket?.let { token -> optionalCache { cache!!.invalidate(token) } }
            }
            emit(e.stage)
            emit(MasqueStage.EXHAUSTED)
            throw e
        }
    }
}
