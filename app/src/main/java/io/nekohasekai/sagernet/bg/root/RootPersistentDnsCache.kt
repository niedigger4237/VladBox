package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs

/** Called only after the ROOT boot monitor has been quiesced and cleanup verified.
 * A prepared absolute path is carried unchanged into boot and live configs.
 * Never manage user cache_file options or alter firewall/tethering state. */
internal object RootPersistentDnsCache {
    private val directory get() = "${RootCore.BASE}/nf-dns-cache-v1"

    fun prepare(config: String, scope: String?, storageScope: String? = scope): String {
        return runCatching {
            val root = JsonParser.parseString(config).asJsonObject
            val existing = root.get("experimental")
            if (existing != null && !existing.isJsonObject) return config
            if (existing?.asJsonObject?.has("cache_file") == true) return config
            val prepared = scope?.let {
                RootNativeDnsCachePolicy.preparedConfig(config, directory, it) ?: return config
            }
            val retain = scope == null && storageScope != null
            val expected = if (retain) "retained" else if (scope == null) "memory" else "persistent"
            val script = SagerNet.application.assets.open("root/dns-cache-prepare.sh")
                .bufferedReader().use { it.readText() }
            val result = RootShell.run(
                "sh -c ${RootShell.q(script)} sh ${RootShell.q(directory)} ${RootShell.q((scope ?: storageScope).orEmpty())} ${android.os.Process.myUid()} ${if (retain) "retain" else "prepare"}",
                timeoutMs = 10000
            )
            if (!result.ok || result.out != expected) {
                val operation = if (scope != null) "prepare" else if (storageScope != null) "retain" else "cleanup"
                // Only trust a fixed shell status token, not arbitrary stderr
                // or paths. Memory mode does not imply a persistent-cache failure.
                val reason = result.out.takeIf { it.matches(Regex("error:[a-z_]{1,40}")) }
                    ?.removePrefix("error:") ?: if (result.ok) "unexpected_status" else "command_failed"
                Logs.w("ROOT managed DNS cache $operation deferred ($reason, exit=${result.code}); using memory cache")
                return config
            }
            if (prepared == null) return config
            Logs.i("ROOT managed persistent DNS cache prepared (native network scope)")
            prepared
        }.getOrElse {
            val operation = if (scope != null) "prepare" else if (storageScope != null) "retain" else "cleanup"
            Logs.w("ROOT managed DNS cache $operation failed (${it.javaClass.simpleName}); using memory cache")
            config
        }
    }
}
