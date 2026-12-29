package com.niefigger.hub.generator.warp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.security.KeyStore
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun androidMasqueCache(context: Context) = MasqueStrategyCache(
    File(context.noBackupFilesDir, "warp-masque-strategies.v1"),
    KeystoreStrategies(context.packageName + ".warp.masque.strategies.v1"),
    install = { temp, target -> android.system.Os.rename(temp.path, target.path) }
)

// A dedicated AndroidKeyStore alias and GCM domain, independent of the account store.
private class KeystoreStrategies(private val alias: String) : MasqueProtection {
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw CorruptMasqueCache()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }

    override fun seal(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(alias.toByteArray())
        check(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(data)
    }

    override fun open(blob: ByteArray): ByteArray {
        if (blob.size < 28) throw CorruptMasqueCache()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        cipher.updateAAD(alias.toByteArray())
        return try { cipher.doFinal(blob, 12, blob.size - 12) }
        catch (_: BadPaddingException) { throw CorruptMasqueCache() }
    }
}

private fun subscription(context: Context, caps: NetworkCapabilities): String? = runCatching {
    val ids = if (Build.VERSION.SDK_INT >= 31) caps.subscriptionIds else emptySet()
    if (ids.size > 1) return null
    val id = ids.singleOrNull() ?: when {
        Build.VERSION.SDK_INT >= 30 -> SubscriptionManager.getActiveDataSubscriptionId()
        Build.VERSION.SDK_INT >= 24 -> SubscriptionManager.getDefaultDataSubscriptionId()
        else -> return null
    }
    if (id < 0 || Build.VERSION.SDK_INT < 24) return null
    val phone = context.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(id) ?: return null
    val operator = phone.networkOperator
    if (operator.isNullOrBlank()) return null
    "$id|$operator|${phone.simOperator}"
}.getOrNull()

/** No location/phone permissions, SSID, BSSID, IMSI, ICCID or external lookup. */
@Suppress("DEPRECATION")
internal fun androidMasqueNetwork(context: Context, physical: () -> Network?): MasqueNetwork? = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val net = physical() ?: return null
    val caps = cm.getNetworkCapabilities(net) ?: return null
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
    val kind = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR,
        NetworkCapabilities.TRANSPORT_ETHERNET).singleOrNull { caps.hasTransport(it) } ?: return null
    val link = cm.getLinkProperties(net) ?: return null
    val iface = link.interfaceName?.takeIf { it.isNotBlank() } ?: return null
    val routes = link.routes.filter { it.isDefaultRoute }.map {
        "route|${it.destination}|${it.gateway?.hostAddress.orEmpty()}"
    }
    if (routes.isEmpty()) return null
    val addresses = link.linkAddresses.map { it.address }.filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }
    // A global /64 supplies a network discriminator without retaining the device address.
    val prefixes = addresses.filterIsInstance<Inet6Address>().filter {
        (it.address[0].toInt() and 0xe0) == 0x20
    }.map { it.address.take(8).joinToString(".") }.distinct().sorted()
    val identity = when (kind) {
        NetworkCapabilities.TRANSPORT_CELLULAR -> subscription(context, caps)
        NetworkCapabilities.TRANSPORT_WIFI -> {
            val wifi = if (Build.VERSION.SDK_INT >= 29) caps.transportInfo as? WifiInfo else null
            wifi?.networkId?.takeIf { it >= 0 }?.let { "wifi|$it" }
                ?: prefixes.firstOrNull()?.let { "prefix|$it" }
        }
        else -> prefixes.firstOrNull()?.let { "prefix|$it" }
    }
    val handle = net.networkHandle.takeIf { it != 0L } ?: return null
    val boot = Settings.Global.getInt(context.contentResolver, "boot_count", -1)
    // Private gateways and the transport type alone cannot identify a previous Wi-Fi.
    val scope = identity ?: if (boot >= 0) "connection|$boot|$handle" else null
    val topology = routes + "interface|$iface" + prefixes + link.dnsServers.map { "dns|${it.hostAddress}" }
    if (physical() != net) return null
    MasqueNetwork.capture("$boot|$handle", kind.toString(), scope,
        addresses.any { it is Inet4Address }, addresses.any { it is Inet6Address }, topology)
}.getOrNull()
