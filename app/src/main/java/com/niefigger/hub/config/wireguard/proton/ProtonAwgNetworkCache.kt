package com.niefigger.hub.config.wireguard.proton

/** Session-local hints only. The caller must still verify both hops.
 * Never retain credentials, generated JSON or network identity on disk. */
internal class ProtonAwgNetworkCache<K : Any>(
    private val now: () -> Long,
    private val ttlMs: Long = 30 * 60 * 1000L,
    private val capacity: Int = 8
) {
    init { require(ttlMs > 0 && capacity in 1..32) }
    private data class Entry(val candidate: ProtonAwgSelection.Candidate, val verifiedAt: Long)
    private val entries = LinkedHashMap<K, Entry>(capacity, 0.75f, true)

    fun get(key: K?): ProtonAwgSelection.Candidate? {
        if (key == null) return null
        val entry = entries[key] ?: return null
        val age = now() - entry.verifiedAt
        if (age < 0 || age >= ttlMs || !ProtonAwgSelection.isSupportedCandidate(entry.candidate)) {
            entries.remove(key)
            return null
        }
        return entry.candidate
    }

    fun remember(key: K?, candidate: ProtonAwgSelection.Candidate) {
        if (key == null || !ProtonAwgSelection.isSupportedCandidate(candidate)) return
        // Declarative profiles must carry the exact domain used for the probe.
        if (candidate.nativeProfile != null && candidate.nativeProfile != ProtonNativeAwg.Profile.STUN &&
            candidate.nativeDomain == null) return
        entries[key] = Entry(candidate, now())
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun forget(key: K?) { if (key != null) entries.remove(key) }
    fun clear() = entries.clear()
}
