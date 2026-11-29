package io.nekohasekai.sagernet.bg.proto

class TrafficUpdater(
    private val box: io.nekohasekai.sagernet.bg.core.CoreBox,
    val items: List<TrafficLooperData>, // contain "bypass"
) {

    class TrafficLooperData(
        // Don't associate proxyEntity
        var tag: String,
        var tx: Long = 0,
        var rx: Long = 0,
        var txBase: Long = 0,
        var rxBase: Long = 0,
        var txRate: Long = 0,
        var rxRate: Long = 0,
        var lastUpdate: Long = 0,
        var ignore: Boolean = false,
    )

    private fun updateOne(item: TrafficLooperData, collectDelta: Boolean = true): TrafficLooperData? {
        // last update
        val now = android.os.SystemClock.elapsedRealtime()
        val interval = if (item.lastUpdate == 0L) 0L else now - item.lastUpdate
        item.lastUpdate = now

        // query
        val tx = box.queryStats(item.tag, "uplink")
        val rx = box.queryStats(item.tag, "downlink")

        // add diff
        item.rx += rx
        item.tx += tx
        item.rxRate = if (interval > 0) rx * 1000 / interval else 0L
        item.txRate = if (interval > 0) tx * 1000 / interval else 0L

        // Only duplicate-tag callers need a separate delta object.
        if (!collectDelta) return null
        return TrafficLooperData(
            tag = item.tag,
            rx = rx,
            tx = tx,
            rxRate = item.rxRate,
            txRate = item.txRate,
        )
    }

    // TrafficLooper normally supplies unique tags. Keep the duplicate-tag
    // fallback for other callers, but avoid the per-sample map in the common case.
    private val uniqueTags = items.map { it.tag }.distinct().size == items.size

    suspend fun updateAll() {
        if (uniqueTags) {
            for (item in items) if (!item.ignore) updateOne(item, collectDelta = false)
            return
        }
        val updated = mutableMapOf<String, TrafficLooperData>() // diffs
        items.forEach { item ->
            if (item.ignore) return@forEach
            var diff = updated[item.tag]
            // query a tag only once
            if (diff == null) {
                diff = requireNotNull(updateOne(item))
                updated[item.tag] = diff
            } else {
                item.rx += diff.rx
                item.tx += diff.tx
                item.rxRate = diff.rxRate
                item.txRate = diff.txRate
            }
        }
//        Logs.d(JavaUtil.gson.toJson(items))
//        Logs.d(JavaUtil.gson.toJson(updated))
    }
}
