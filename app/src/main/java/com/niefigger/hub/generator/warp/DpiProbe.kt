package com.niefigger.hub.generator.warp

/** Read-only API preflight; successful GETs do not guarantee registration. */
internal object DpiProbe {
    const val ATTEMPTS = 2

    fun acceptableStatus(code: Int): Boolean = code in 200..299 || code == 404 || code == 405

    fun repeat(checkCancelled: () -> Unit, probe: (Int) -> Boolean): Boolean {
        for (attempt in 1..ATTEMPTS) {
            checkCancelled()
            val accepted = probe(attempt)
            checkCancelled()
            if (!accepted) return false
        }
        return true
    }
}
