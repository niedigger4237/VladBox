package com.niefigger.hub.bg.root

import com.niefigger.hub.util.logging.Logs
import libcore.Libcore

/** Build the existing native log reader; RootDaemon retains its thread and observer handles. */
internal fun createRootLogForwarder(files: List<String>, wakeup: RootLogWakeup, isCurrent: (Thread) -> Boolean): Thread =
    Thread({
        val offsets = HashMap<String, Long>()
        val identities = HashMap<String, String>()
        val redactors = HashMap<String, com.niefigger.hub.util.logging.LogRedactor.Stream>()
        try {
            wakeup.start()
            val self = Thread.currentThread()
            val pending = HashMap<String, ByteArray>()
            val discard = HashSet<String>()
            var idlePolls = 0
            var failedPolls = 0
            fun active() = !self.isInterrupted && isCurrent(self)
            while (active()) {
                val chunks = RootLogReader.read(files, offsets, identities)
                if (!active()) break
                var received = false
                if (chunks != null) for (frame in chunks) {
                    if (!active()) break
                    val f = frame.path
                    val inode = frame.inode
                    val start = frame.start
                    if (inode != identities[f] || start != (offsets[f] ?: 0L)) {
                        pending.remove(f)
                        discard.remove(f)
                        redactors.remove(f)
                    }
                    identities[f] = inode
                    val chunk = frame.bytes
                    offsets[f] = start + chunk.size
                    if (chunk.isEmpty()) continue
                    received = true
                    var data = (pending.remove(f) ?: ByteArray(0)) + chunk
                    if (f in discard) {
                        val firstEnd = data.indexOf(10.toByte())
                        if (firstEnd < 0) continue
                        discard.remove(f)
                        data = data.copyOfRange(firstEnd + 1, data.size)
                    }
                    val end = data.indexOfLast { it == 10.toByte() } + 1
                    if (end > 0) {
                        val redactor = redactors.getOrPut(f) { com.niefigger.hub.util.logging.LogRedactor.Stream() }
                        String(data, 0, end, Charsets.UTF_8).lineSequence().forEach {
                            // Feed even filtered lines into the stateful redactor.
                            val safe = redactor.redact(it)
                            if (active() && it.isNotBlank() && (!f.endsWith("/tun2socks.log") || "flow metadata" in it))
                                Libcore.hubLogPrintln(safe)
                        }
                    }
                    val remainder = data.copyOfRange(end, data.size)
                    if (remainder.size <= 65536) pending[f] = remainder
                    else {
                        discard += f
                        if (active()) Libcore.hubLogPrintln("[oversized native diagnostic omitted]")
                    }
                }
                // Diagnostic polling must not worsen process/thread exhaustion.
                // Keep offsets on failures; retry without losing unread lines.
                failedPolls = if (chunks != null) 0 else (failedPolls + 1).coerceAtMost(5)
                idlePolls = RootIdlePolling.nextLogIdlePolls(idlePolls, chunks != null, received)
                // Backlog must drain even if the writer has gone quiet.
                // Event bursts never bypass the failure or active-read cadence.
                val waitMs = RootLogWakeupPolicy.delayMs(failedPolls, received, idlePolls, wakeup.hasEvents)
                if (failedPolls > 0 || received) {
                    Thread.sleep(waitMs)
                } else {
                    wakeup.awaitChange(waitMs)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Logs.w("log forward stopped: $e")
        } catch (_: OutOfMemoryError) {
            android.util.Log.w("RootDaemon", "ROOT log forwarding stopped: resources exhausted")
        } finally {
            wakeup.close()
        }
    }, "root-log-forward").apply { isDaemon = true }
