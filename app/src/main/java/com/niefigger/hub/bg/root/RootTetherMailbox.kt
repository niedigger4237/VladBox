package com.niefigger.hub.bg.root

import android.os.SystemClock
import com.google.gson.JsonObject
import com.niefigger.hub.bg.root.RootDaemon.Mode
import com.niefigger.hub.bg.root.RootDaemon.TetherRefreshResult

/** Execute the mailbox while the caller retains RootDaemon's existing monitor. */
internal fun RootDaemon.executeRootTetherMailbox(
    mode: Mode, pid: Int, cycle: List<String>, entries: List<String>,
    failure: TetherRefreshResult, owner: String, token: String,
    control: (String, Long, Boolean) -> JsonObject?, serviceControlEnabled: () -> Boolean,
    onApplied: () -> Unit,
): TetherRefreshResult {
    val request = "$runDir/nf-tether-request"
    val ack = "$runDir/nf-tether-ack"
    val temp = "$request.new"
    val payload = (listOf(pid.toString(), token) + cycle + entries).joinToString(" ")
    val publish = RootShell.run("set -e", "umask 077",
        "rm -f ${RootShell.q(ack)} ${RootShell.q(temp)}",
        "printf '%s\\n' ${RootShell.q(payload)} > ${RootShell.q(temp)}",
        "chmod 600 ${RootShell.q(temp)}",
        "mv -f ${RootShell.q(temp)} ${RootShell.q(request)}", timeoutMs = 5000)
    try {
        if (!publish.ok) return failure
        // Status wakes the supervisor's normal reactor; it handles the request
        // outside the control callback and writes a nonce-bound acknowledgement.
        val deadline = SystemClock.elapsedRealtime() + 12000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val status = control("status", 5000, true)
            // A matching ACK is authoritative even if a pause followed commit.
            val response = RootShell.read("cat ${RootShell.q(ack)} 2>/dev/null", timeoutMs = 3000)
            if (response.ok && response.out == "$token applied") {
                onApplied()
                return TetherRefreshResult.APPLIED
            }
            if (response.ok && response.out == "$token deferred") return TetherRefreshResult.DEFERRED
            if (response.ok && response.out == "$token rejected") return failure
            if (RootHealth.parse(status, owner, pid, mode.wire) != RootHealth.RUNNING) return failure
            Thread.sleep(if (serviceControlEnabled()) 500L else 250L)
        }
        return failure
    } finally {
        RootShell.run("rm -f ${RootShell.q(request)} ${RootShell.q(temp)} ${RootShell.q(ack)}", timeoutMs = 3000)
    }
}
