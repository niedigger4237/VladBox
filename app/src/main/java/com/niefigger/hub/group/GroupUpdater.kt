package com.niefigger.hub.group

import com.niefigger.hub.subscription.refresh.SubscriptionRefreshLease
import com.niefigger.hub.subscription.resolve.SubscriptionResolver
import com.niefigger.hub.subscription.schedule.SubscriptionSchedulePolicy
import com.niefigger.hub.bg.ProcessRuntimeState
import com.niefigger.hub.*
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.GroupManager
import com.niefigger.hub.database.ProxyGroup
import com.niefigger.hub.database.SubscriptionBean
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.http.HttpBean
import com.niefigger.hub.fmt.hysteria.HysteriaBean
import com.niefigger.hub.fmt.naive.NaiveBean
import com.niefigger.hub.fmt.trojan.TrojanBean
import com.niefigger.hub.fmt.trojan_go.TrojanGoBean
import com.niefigger.hub.fmt.v2ray.StandardV2RayBean
import com.niefigger.hub.fmt.v2ray.isTLS
import com.niefigger.hub.util.android.app
import com.niefigger.hub.util.delegates.getValue
import com.niefigger.hub.util.logging.readableMessage
import com.niefigger.hub.util.delegates.setValue
import com.niefigger.hub.util.network.isIpAddress
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.coroutines.runOnDefaultDispatcher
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
                            val underlying = NieFiggerHub.underlyingNetwork
                            val results = if (
                                underlying != null &&
                                DataStore.enableFakeDns &&
                                ProcessRuntimeState.serviceState.started &&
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
                    val layout = com.niefigger.hub.bg.root.RootRuntimeLayout
                    check(layout.ensureSubscriptionLocks()) { "Cannot prepare subscription update lock" }
                    lease = SubscriptionRefreshLease.tryAcquire(layout.subscriptionLocks, proxyGroup.id)
                    if (lease == null) {
                        if (byUser) userInterface?.onUpdateFailure(proxyGroup, "Subscription update already in progress")
                        return@coroutineScope false
                    }
                    ensureActive()
                    // Only the owner may re-read and apply the subscription.
                    current = HubDatabase.groupDao.getById(proxyGroup.id) ?: return@coroutineScope false
                    if (current.type != GroupType.SUBSCRIPTION) return@coroutineScope false
                    val subscription = requireNotNull(current.subscription)
                    val connected = ProcessRuntimeState.serviceState.connected
                    if (!byUser && (subscription.autoUpdate != true ||
                            (subscription.updateWhenConnectedOnly == true && !connected) ||
                            !SubscriptionSchedulePolicy.isDue(
                                SubscriptionSchedulePolicy.Entry(subscription.autoUpdateDelay, subscription.lastUpdated.toLong()),
                                System.currentTimeMillis() / 1000L
                            ))) return@coroutineScope false

                    GroupManager.postReload(current.id)
                    if (byUser && (subscription.updateWhenConnectedOnly || SubscriptionResolver.isCleartext(subscription.link)) && !connected) {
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