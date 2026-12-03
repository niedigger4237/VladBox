package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.root.RootShell
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Event-only, authenticated control. No traffic polling and no generic reset. */
internal object RootRecoveryPower {
    private const val PATH = "/nf/recovery/power"
    private const val BASE = "http://127.0.0.1:9090"

    fun send(pid: Int, sequence: Long, idle: Boolean, refill: Boolean): Boolean {
        if (pid <= 0 || sequence <= 0) return false
        val body = JSONObject().put("pid", pid).put("sequence", sequence)
            .put("idle", idle).put("refill", refill).toString()
        return sendRequest(PATH, body)
    }

    fun sendUnderlay(pid: Int, sequence: Long, sameInterface: String?): Boolean {
        if (pid <= 0 || sequence <= 0) return false
        val body = JSONObject().put("pid", pid).put("sequence", sequence)
        if (sameInterface != null) body.put("same_interface", sameInterface)
        return sendRequest("/nf/recovery/underlay", body.toString())
    }

    private fun sendRequest(path: String, body: String): Boolean {
        val bytes = body.toByteArray(Charsets.UTF_8)
        // A response from an unsupported external core is not a retryable error.
        try {
            val connection = URL(BASE + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.connectTimeout = 1500
                connection.readTimeout = 1500
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer " + ClashApiSecret.value)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                return connection.responseCode == 204
            } finally {
                connection.disconnect()
            }
        } catch (_: java.io.IOException) {
            // TPROXY can intercept the app's loopback connection. Use one
            // bounded root request, never the read-only telemetry shell.
        }
        val auth = "Authorization: Bearer " + ClashApiSecret.value
        val request = "POST $path HTTP/1.0\r\nHost: 127.0.0.1\r\n$auth\r\n" +
            "Content-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n$body"
        val command = "if command -v curl >/dev/null 2>&1; then " +
            "curl -s --max-time 2 -o /dev/null -w '%{http_code}' -X POST " +
            "-H ${RootShell.q(auth)} -H 'Content-Type: application/json' " +
            "--data-binary ${RootShell.q(body)} ${RootShell.q(BASE + path)}; else " +
            "printf '%s' ${RootShell.q(request)} | timeout 2s nc 127.0.0.1 9090; fi"
        val result = RootShell.run(command, timeoutMs = 3000)
        return result.ok && (result.out == "204" ||
            result.out.lineSequence().firstOrNull()?.matches(Regex("HTTP/1\\.[01] 204(?: .*)?")) == true)
    }
}
