package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.preference.KeyValuePair
import io.nekohasekai.sagernet.group.SubscriptionRefreshLease
import java.io.File
import java.util.UUID

/** Installation-specific consent and runtime state are not portable settings. */
internal object BackupRuntimePolicy {
    private val localConsent = setOf("startOnBoot", Key.PERSIST_ACROSS_REBOOT)
    private val cacheGenerations = setOf(Key.DNS_CACHE_GENERATION, Key.ROOT_DNS_CACHE_GENERATION)
    private val runtime = cacheGenerations + Key.PROFILE_CURRENT
    private val modes = setOf(Key.MODE_VPN, Key.MODE_PROXY, Key.MODE_ROOT_TUN,
        Key.MODE_ROOT_TPROXY, Key.MODE_ROOT_TUN2SOCKS, Key.MODE_ROOT_BPF2SOCKS)

    private val retiredDnsSettings = setOf(Key.DNS_ENGINE_MODE, "domain_strategy_for_direct", "domain_strategy_for_remote")

    fun exportable(key: String): Boolean = key !in localConsent && key !in runtime && key !in retiredDnsSettings

    fun validate(rows: List<KeyValuePair>) {
        rows.firstOrNull { it.key == Key.SERVICE_MODE }?.let {
            require(it.string in modes) { "Unsupported service mode in backup" }
        }
    }

    fun sanitize(rows: MutableMap<String, KeyValuePair>, previous: List<KeyValuePair>, settingsSelected: Boolean) {
        retiredDnsSettings.forEach { rows.remove(it) }
        // Keep only this installation's actual opt-in, not imported consent.
        for (key in localConsent) {
            rows.remove(key)
            previous.firstOrNull { it.key == key }?.let { rows[key] = it }
        }
        rows[Key.PROFILE_CURRENT] = KeyValuePair(Key.PROFILE_CURRENT).put(0L)
        // A changed route, profile or asset can invalidate cached DNS answers
        // even without a Settings import. Every restore gets a fresh generation.
        for (key in cacheGenerations)
            rows[key] = KeyValuePair(key).put(UUID.randomUUID().toString())
    }
}

/** One short, nonblocking process-shared gate. Reuse the tested file-lock
 * implementation in an isolated namespace; no monitoring or timer.
 * Starts hold it only through synchronous session admission; restore holds
 * it through stop verification and all writes. OS releases on process death. */
internal object BackupRestoreGate {
    fun tryAcquire(): SubscriptionRefreshLease? {
        val directory = File(SagerNet.application.noBackupFilesDir.canonicalFile, "backup-restore-lock")
        check(directory.isDirectory || directory.mkdir() || directory.isDirectory)
        return SubscriptionRefreshLease.tryAcquire(directory, 1L)
    }
}
