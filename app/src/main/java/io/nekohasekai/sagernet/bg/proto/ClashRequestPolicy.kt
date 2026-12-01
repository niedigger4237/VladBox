package io.nekohasekai.sagernet.bg.proto

/** Bounds the local control plane separately from latency measurements. */
internal object ClashRequestPolicy {
    const val CONTROL_WORKERS = 2
    const val PROBE_WORKERS = 5
    const val CONTROL_DEADLINE_MS = 12_000L

    /** Read no more than the permitted body plus one character for overflow
     * detection; reject before constructing a large JSON response. */
    fun readBounded(reader: java.io.Reader, limit: Int, checkActive: () -> Unit = {}): String {
        require(limit in 1 until Int.MAX_VALUE)
        val buffer = CharArray(minOf(8192, limit + 1))
        val out = StringBuilder(minOf(8192, limit))
        while (true) {
            checkActive()
            val n = reader.read(buffer, 0, minOf(buffer.size, limit - out.length + 1))
            if (n < 0) return out.toString()
            check(n <= limit - out.length) { "Chain statistics response too large" }
            out.append(buffer, 0, n)
        }
    }

    fun isProbe(path: String, method: String): Boolean =
        method == "GET" && path.substringBefore('?').endsWith("/delay")
}
