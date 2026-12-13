package com.niefigger.hub.bg.proto

import com.niefigger.hub.service.traffic.TrafficLedger
import com.niefigger.hub.service.traffic.VpnTrafficScreenState

import com.niefigger.hub.aidl.SpeedDisplayData
import com.niefigger.hub.aidl.TrafficData
import com.niefigger.hub.bg.BaseService
import com.niefigger.hub.bg.HubConnection
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.database.HubDatabase
import com.niefigger.hub.fmt.TAG_BYPASS
import com.niefigger.hub.fmt.TAG_PROXY
import com.niefigger.hub.util.logging.Logs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.bg.VpnService

class TrafficLooper(val data: BaseService.Data, private val sc: CoroutineScope) {
    private var job: Job? = null
    private var updater: TrafficUpdater? = null
    private var ledger: TrafficLedger? = null
    private var preparedOwner: ProxyInstance? = null
    private val counters = linkedMapOf<String, TrafficUpdater.TrafficLooperData>()
    private val screen = MutableStateFlow(VpnTrafficScreenState(true))

    internal fun onScreenInteractiveChanged(interactive: Boolean) {
        screen.update { it.changed(interactive) }
    }

    // All counter reads belong to the polling job or to stop(), after joining it.
    fun prepare(proxy: ProxyInstance) {
        if (preparedOwner != null || DataStore.speedInterval <= 0) return
        val mapping = proxy.config.trafficMap.mapValues { (_, profiles) -> profiles.map { it.id }.distinct() }
        val bases = proxy.config.trafficMap.values.flatten().associate { it.id to TrafficLedger.Bytes(it.rx, it.tx) }
        ledger = TrafficLedger(mapping, bases)
        val tags = mapping.keys + setOf(TAG_PROXY, TAG_BYPASS)
        for (tag in tags) counters[tag] = TrafficUpdater.TrafficLooperData(tag = tag)
        proxy.box.enableStats(tags.joinToString("\n"))
        updater = TrafficUpdater(proxy.box, counters.values.toList())
        preparedOwner = proxy
        Logs.d("VPN traffic: native stats enabled for ${tags.size} tags")
    }

    private fun totals() = counters.mapValues { (_, item) -> TrafficLedger.Bytes(item.rx, item.tx) }

    suspend fun stop() {
        val running = job
        job = null
        running?.cancelAndJoin()
        if (running == null) return
        try {
            updater?.updateAll() // last pending deltas, before native shutdown
        } catch (e: Exception) {
            Logs.w("Final traffic sample failed", e)
        }
        if (!DataStore.profileTrafficStatistics) return
        val deltas = ledger?.profileDeltas(totals()).orEmpty()
        val updates = mutableListOf<TrafficData>()
        for ((id, bytes) in deltas) {
            if (bytes.rx == 0L && bytes.tx == 0L) continue
            // Update only counters; never overwrite a profile edited during the session.
            val config = preparedOwner?.config
            val updated = if (config != null && id in config.userSelectionDigests) {
                val logical = config.trafficMap.values.asSequence().flatten().firstOrNull { it.id == id } ?: continue
                com.niefigger.hub.database.UserAutoSelectStore.credit(logical, bytes.rx, bytes.tx)
            } else HubDatabase.proxyDao.addTraffic(id, bytes.rx, bytes.tx)
            if (updated == 0) continue
            val current = HubDatabase.proxyDao.getById(id) ?: continue
            ProfileManager.postUpdate(current)
            updates.add(TrafficData(id = id, rx = current.rx, tx = current.tx))
        }
        data.binder.broadcast { callback -> updates.forEach { callback.cbTrafficUpdate(it) } }
        Logs.d("finally traffic post done")
    }

    fun start() {
        if (job != null || updater == null) return
        if (preparedOwner?.service is VpnService) {
            onScreenInteractiveChanged(NieFiggerHub.power.isInteractive)
        }
        job = sc.launch { loop() }
    }

    private suspend fun loop() {
        val delayMs = DataStore.speedInterval.toLong()
        val activeUpdater = updater ?: return
        val activeLedger = ledger ?: return
        if (delayMs <= 0) return
        var lastSampleGeneration: Long? = null
        while (currentCoroutineContext().isActive && data.proxy === preparedOwner) {
            // Suspend the same job; never cancel/recreate it for screen changes.
            // The native counters keep counting until queryStats consumes them.
            val sampleScreen = screen.first { it.interactive }
            currentCoroutineContext().ensureActive()
            if (data.proxy !== preparedOwner) return
            val sessionId = data.selectorSessionId
            activeUpdater.updateAll()
            currentCoroutineContext().ensureActive()
            // A sample crossing a screen transition still belongs to the ledger,
            // but must not be published as a current speed measurement.
            if (screen.value != sampleScreen) continue
            val validRate = sampleScreen.canPublishRate(lastSampleGeneration)
            lastSampleGeneration = sampleScreen.generation
            val bytes = totals()
            val session = activeLedger.sessionTotal(bytes)
            val rates = activeLedger.sessionTotal(counters.mapValues { (_, item) ->
                TrafficLedger.Bytes(item.rxRate, item.txRate)
            })
            val bypass = counters[TAG_BYPASS]
            val speed = SpeedDisplayData(
                if (validRate) rates.tx else 0L, if (validRate) rates.rx else 0L,
                if (validRate && DataStore.showDirectSpeed) bypass?.txRate ?: 0L else 0L,
                if (validRate && DataStore.showDirectSpeed) bypass?.rxRate ?: 0L else 0L,
                session.tx, session.rx, sessionId, android.os.SystemClock.elapsedRealtime(),
                rateValid = validRate
            )
            if (validRate && screen.value == sampleScreen &&
                data.state == BaseService.State.Connected && sessionId != 0L &&
                data.selectorSessionId == sessionId && data.proxy === preparedOwner) {
                data.trafficHistory.record(sessionId, speed.sampledAtMs, speed.rxRateProxy, speed.txRateProxy)
            }
            if (screen.value == sampleScreen && data.state == BaseService.State.Connected && sessionId != 0L &&
                data.selectorSessionId == sessionId && data.proxy === preparedOwner &&
                (data.binder.callbackIdMap.containsValue(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND) ||
                    data.binder.callbackIdMap.containsValue(HubConnection.CONNECTION_ID_AUTO_SELECT_DETAILS))) {
                // Reuse the same ledger sample. Details receives only logical owner totals.
                val profileTotals = if (DataStore.profileTrafficStatistics) activeLedger.profileTotals(bytes) else emptyMap()
                data.binder.broadcast { callback ->
                    if (screen.value == sampleScreen && data.selectorSessionId == sessionId && data.state == BaseService.State.Connected &&
                        data.proxy === preparedOwner &&
                        data.binder.callbackIdMap[callback] in setOf(HubConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND,
                            HubConnection.CONNECTION_ID_AUTO_SELECT_DETAILS)) {
                        val details = data.binder.callbackIdMap[callback] == HubConnection.CONNECTION_ID_AUTO_SELECT_DETAILS
                        if (!details) callback.cbSpeedUpdate(speed)
                        profileTotals.forEach { (id, total) ->
                            if (details && preparedOwner?.config?.userSelectionDigests?.containsKey(id) != true) return@forEach
                            callback.cbTrafficUpdate(TrafficData(id = id, rx = total.rx, tx = total.tx))
                        }
                    }
                }
            }
            data.notification?.apply {
                if (screen.value == sampleScreen && listenPostSpeed) postNotificationSpeedUpdate(speed)
            }
            // Wake immediately on a screen transition, without periodic wakeups
            // while the display is off. Generation catches rapid off/on events.
            // After the immediate counter drain, obtain a fresh rate within
            // one second instead of waiting a long configured refresh interval.
            val nextDelay = if (validRate) delayMs else minOf(delayMs, 1000L)
            withTimeoutOrNull(nextDelay) { screen.first { it != sampleScreen } }
        }
    }
}
