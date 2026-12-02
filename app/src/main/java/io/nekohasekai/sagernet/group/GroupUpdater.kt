package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import java.net.Inet4Address
import java.net.InetAddress
import java.util.*
import java.util.concurrent.atomic.AtomicInteger


@Suppress("EXPERIMENTAL_API_USAGE")
abstract class GroupUpdater {

    abstract suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    )

    data class Progress(
        var max: Int
    ) {
        var progress by AtomicInteger()
    }

    protected suspend fun forceResolve(
        profiles: List<AbstractBean>, groupId: Long?
    ) {
        val ipv6Mode = DataStore.ipv6Mode
        val pending = profiles.filterNot { it is NaiveBean || it.serverAddress.isIpAddress() }
        val progress = Progress(pending.size)
        if (pending.isEmpty()) return
        if (groupId != null) {
            GroupUpdater.progress[groupId] = progress
            GroupManager.postReload(groupId)
        }
        val ipv6First = ipv6Mode >= IPv6Mode.PREFER

        // Bound DNS concurrency across all simultaneous subscription
        // refreshes. At most five tasks per group, not one per entry.
        val cursor = AtomicInteger()
        coroutineScope {
            repeat(minOf(5, pending.size)) {
                launch(resolveDispatcher) {
                    while (true) {
                        ensureActive()
                        val index = cursor.getAndIncrement()
                        if (index >= pending.size) break
                        val profile = pending[index]
                        try {
                            val underlying = SagerNet.underlyingNetwork
                            val results = if (
                                underlying != null &&
                                DataStore.enableFakeDns &&
                                DataStore.serviceState.started &&
                                DataStore.serviceMode == Key.MODE_VPN
                            ) {
                                underlying.getAllByName(profile.serverAddress).filterNotNull()
                            } else {
                                InetAddress.getAllByName(profile.serverAddress).filterNotNull()
                            }
                            ensureActive()
                            if (results.isEmpty()) error("empty response")
                            rewriteAddress(profile, results, ipv6First)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Logs.d("Lookup ${profile.serverAddress} failed: ${e.readableMessage}", e)
                        }
                        ensureActive()
                        if (groupId != null) {
                            synchronized(progress) { progress.progress++ }
                            GroupManager.postReload(groupId)
                        }
                    }
                }
            }
        }
    }

    protected fun rewriteAddress(
        bean: AbstractBean, addresses: List<InetAddress>, ipv6First: Boolean
    ) {
        val address = addresses.sortedBy { (it is Inet4Address) xor ipv6First }[0].hostAddress

        with(bean) {
            when (this) {
                is HttpBean -> {
                    if (isTLS() && sni.isBlank()) sni = bean.serverAddress
                }
                is StandardV2RayBean -> {
                    when (security) {
                        "tls" -> if (sni.isBlank()) sni = bean.serverAddress
                    }
                }
                is TrojanBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is TrojanGoBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is HysteriaBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
            }

            bean.serverAddress = address
        }
    }

    companion object {

        private val resolveDispatcher by lazy { Dispatchers.IO.limitedParallelism(5) }
        val updating = Collections.synchronizedSet<Long>(mutableSetOf())
        val progress = Collections.synchronizedMap<Long, Progress>(mutableMapOf())

        fun startUpdate(proxyGroup: ProxyGroup, byUser: Boolean) {
            runOnDefaultDispatcher {
                executeUpdate(proxyGroup, byUser)
            }
        }

        suspend fun executeUpdate(proxyGroup: ProxyGroup, byUser: Boolean): Boolean {
            return coroutineScope {
                if (!updating.add(proxyGroup.id)) return@coroutineScope false
                val userInterface = GroupManager.userInterface
                var current = proxyGroup
                var lease: SubscriptionRefreshLease? = null
                try {
                    val layout = io.nekohasekai.sagernet.bg.root.RootRuntimeLayout
                    check(layout.ensureSubscriptionLocks()) { "Cannot prepare subscription update lock" }
                    lease = SubscriptionRefreshLease.tryAcquire(layout.subscriptionLocks, proxyGroup.id)
                    if (lease == null) {
                        if (byUser) userInterface?.onUpdateFailure(proxyGroup, "Subscription update already in progress")
                        return@coroutineScope false
                    }
                    ensureActive()
                    // Only the owner may re-read and apply the subscription.
                    current = SagerDatabase.groupDao.getById(proxyGroup.id) ?: return@coroutineScope false
                    if (current.type != GroupType.SUBSCRIPTION) return@coroutineScope false
                    val subscription = requireNotNull(current.subscription)
                    val connected = DataStore.serviceState.connected
                    if (!byUser && (subscription.autoUpdate != true ||
                            (subscription.updateWhenConnectedOnly == true && !connected) ||
                            !SubscriptionSchedulePolicy.isDue(
                                SubscriptionSchedulePolicy.Entry(subscription.autoUpdateDelay, subscription.lastUpdated.toLong()),
                                System.currentTimeMillis() / 1000L
                            ))) return@coroutineScope false

                    GroupManager.postReload(current.id)
                    if (byUser && (subscription.link?.startsWith("http://") == true || subscription.updateWhenConnectedOnly) && !connected) {
                        if (userInterface == null || !userInterface.confirm(app.getString(R.string.update_subscription_warning)))
                            return@coroutineScope false
                    }
                    RawUpdater.doUpdate(current, subscription, userInterface, byUser)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    try {
                        userInterface?.onUpdateFailure(current, e.readableMessage)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (uiError: Exception) {
                        Logs.w(uiError)
                    }
                    false
                } finally {
                    // Release before invoking UI listeners: cancellation or
                    // a listener failure must never keep a cross-process lock.
                    try {
                        lease?.close()
                    } finally {
                        withContext(NonCancellable) { finishUpdate(current) }
                    }
                }
            }
        }


        private suspend fun finishUpdate(proxyGroup: ProxyGroup) {
            // Exactly one owner releases progress and the in-process guard.
            progress.remove(proxyGroup.id)
            updating.remove(proxyGroup.id)
            try {
                // Re-read rather than publishing a stale/deleted group snapshot.
                GroupManager.postUpdate(proxyGroup.id)
            } catch (e: Exception) {
                Logs.w(e)
            }
        }

    }

}