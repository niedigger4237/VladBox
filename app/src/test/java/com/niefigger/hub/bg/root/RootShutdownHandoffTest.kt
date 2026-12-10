package com.niefigger.hub.bg.root

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RootShutdownHandoffTest {
    private fun ack(marker: String = "\"nf-handoff:waiting\"", pid: String = "123",
                    mode: String = "tun", owner: String = "asteriskbox",
                    phase: String = "stopped", code: String = "ok") =
        JsonParser.parseString("""{"code":"$code","snapshot":{"owner":"$owner","mode":"$mode","phase":"$phase","supervisorPid":$pid},"message":$marker}""").asJsonObject

    @Test fun onlyReactorIntentAuthorizesReloadInEveryRootMode() {
        for (mode in listOf("tun", "tproxy", "tun2socks", "bpf2socks")) {
            assertEquals(true, RootShutdownHandoff.waiting(ack(mode = mode), 123, mode))
            assertEquals(false, RootShutdownHandoff.waiting(ack(marker = "\"nf-handoff:running\"", mode = mode), 123, mode))
        }
    }

    @Test fun ambiguousLegacyOrLostAckNeverAuthorizesReload() {
        for (marker in listOf("null", "\"\"", "\"waiting\"", "true", "{}"))
            assertNull(RootShutdownHandoff.waiting(ack(marker = marker), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(null, 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(code = "not_running"), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(code = "stop_failed"), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(phase = "running"), 123, "tun"))
    }

    @Test fun versionedTokenIsBoundToTheVerifiedAck() {
        val token = "01" + "0".repeat(128)
        val response = ack(marker = "\"nf-handoff:waiting:$token\"")
        assertEquals(true, RootShutdownHandoff.waiting(response, 123, "tun"))
        assertEquals(token, RootShutdownHandoff.token(response, 123, "tun"))
        assertNull(RootShutdownHandoff.token(response, 124, "tun"))
        assertNull(RootShutdownHandoff.token(ack(), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(marker = "\"nf-handoff:waiting:bad\""), 123, "tun"))
        assertFalse(RootShutdownHandoff.validToken("02" + "0".repeat(128)))
    }

    @Test fun runningHandoffCannotContradictSnapshotOrCleanupError() {
        val running = "0140" + "0".repeat(126)
        val waiting = "0100" + "0".repeat(126)
        assertEquals(false, RootShutdownHandoff.waiting(ack(marker = "\"nf-handoff:running:$running\""), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(marker = "\"nf-handoff:running:$waiting\""), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(marker = "\"nf-handoff:waiting:$running\""), 123, "tun"))
        val failed = ack(marker = "\"nf-handoff:running:$running\"")
        failed.getAsJsonObject("snapshot").add("error", JsonParser.parseString("""{"code":"child-exited"}"""))
        assertNull(RootShutdownHandoff.waiting(failed, 123, "tun"))
    }

    @Test fun foreignOrMalformedIdentityNeverAuthorizesReload() {
        assertNull(RootShutdownHandoff.waiting(ack(), 124, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(), 123, "tproxy"))
        assertNull(RootShutdownHandoff.waiting(ack(owner = "other"), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(pid = "\"123\""), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(pid = "123.5"), 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(ack(), 0, "tun"))
    }

    @Test fun launchEnvironmentUsesShellAssignmentWithoutEnvCommand() {
        val token = "01" + "a".repeat(128)
        org.junit.Assert.assertEquals("", RootShutdownHandoff.launchEnvironment(null))
        org.junit.Assert.assertEquals("NF_SERVICE_HANDOFF=$token ", RootShutdownHandoff.launchEnvironment(token))
        org.junit.Assert.assertTrue(runCatching { RootShutdownHandoff.launchEnvironment("invalid; start --config") }.isFailure)
    }

    @Test fun waitingCycleFailureMayBeInheritedButRunningFailureCannot() {
        val waitingToken = "0100" + "0".repeat(126)
        val runningToken = "0140" + "0".repeat(126)
        val waiting = ack(marker = "\"nf-handoff:waiting:$waitingToken\"")
        val running = ack(marker = "\"nf-handoff:running:$runningToken\"")
        for (response in listOf(waiting, running)) {
            response.getAsJsonObject("snapshot").add("error",
                JsonParser.parseString("""{"code":"child-exited"}"""))
        }
        assertEquals(true, RootShutdownHandoff.waiting(waiting, 123, "tun"))
        assertEquals(waitingToken, RootShutdownHandoff.token(waiting, 123, "tun"))
        assertNull(RootShutdownHandoff.waiting(running, 123, "tun"))
        assertNull(RootShutdownHandoff.token(running, 123, "tun"))
        running.getAsJsonObject("snapshot").add("error", com.google.gson.JsonNull.INSTANCE)
        assertEquals(false, RootShutdownHandoff.waiting(running, 123, "tun"))
    }

    @Test fun malformedVersionedMarkersNeverYieldWaitingOrToken() {
        val valid = "0100" + "a".repeat(126)
        for (marker in listOf(
            "nf-handoff:waiting:", "nf-handoff:waiting:$valid:extra",
            "nf-handoff:waiting:" + valid.dropLast(1),
            "nf-handoff:waiting:" + valid.uppercase(),
            "nf-handoff:waiting:02" + "0".repeat(128),
            "nf-handoff:unknown:$valid"
        )) {
            val response = ack(marker = "\"$marker\"")
            assertNull(marker, RootShutdownHandoff.waiting(response, 123, "tun"))
            assertNull(marker, RootShutdownHandoff.token(response, 123, "tun"))
        }
    }

    @Test fun absentOrMalformedSnapshotNeverAuthorizesHandoff() {
        val token = "0100" + "0".repeat(126)
        for (snapshot in listOf("null", "[]", "true", "{}", """{"owner":"asteriskbox","mode":"tun","phase":"stopped","supervisorPid":null}""")) {
            val response = JsonParser.parseString(
                """{"code":"ok","snapshot":$snapshot,"message":"nf-handoff:waiting:$token"}""").asJsonObject
            assertNull(snapshot, RootShutdownHandoff.waiting(response, 123, "tun"))
            assertNull(snapshot, RootShutdownHandoff.token(response, 123, "tun"))
        }
    }

    @Test fun pendingBootReloadRequiresOwnedHandoffCleanupAndLiveRestartIntent() {
        for (mode in listOf("tun", "tproxy", "tun2socks", "bpf2socks")) {
            for (waiting in listOf(false, true)) {
                val token = (if (waiting) "0100" else "0140") + "0".repeat(126)
                val intent = if (waiting) "waiting" else "running"
                val response = ack(marker = "\"nf-handoff:$intent:$token\"", mode = mode)
                for (pid in listOf(123, 124)) {
                    val verified = RootShutdownHandoff.waiting(response, pid, mode)
                    assertEquals(if (pid == 123) waiting else null, verified)
                    assertEquals(if (pid == 123) token else null,
                        RootShutdownHandoff.token(response, pid, mode))
                    for (cleaned in listOf(false, true)) {
                        for (restart in listOf(false, true)) {
                            assertEquals(
                                if (pid == 123 && cleaned && restart) waiting else null,
                                RootBootAdoptionPolicy.restartWaiting(restart, cleaned, verified)
                            )
                        }
                    }
                }
            }
        }
    }

    @Test fun reloadShutdownRetryRejectsReplacementEvenAfterValidHandoff() {
        val response = ack()
        assertEquals(true, RootShutdownHandoff.waiting(response, 123, "tun"))
        assertFalse(RootShutdownPolicy.mayRetry(123, 124, false))
        assertNull(RootShutdownHandoff.waiting(response, 124, "tun"))
        assertNull(RootBootAdoptionPolicy.restartWaiting(true, false,
            RootShutdownHandoff.waiting(response, 123, "tun")))
    }
}
