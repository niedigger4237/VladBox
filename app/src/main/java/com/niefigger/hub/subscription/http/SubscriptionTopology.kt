package com.niefigger.hub.subscription.http

import com.niefigger.hub.fmt.AbstractBean
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.fmt.internal.InternalBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import java.io.File

/** Counts of top-level profiles only. Ordinary does not imply reachable. */
internal data class SubscriptionTopology(
    val local: Int, val localVless: Int, val ordinary: Int, val groups: Int,
) {
    fun summary() = "loopbackProfiles=$local vlessLoopbackProfiles=$localVless ordinaryProfiles=$ordinary autoSelectGroups=$groups"

    companion object {
        fun count(profiles: List<AbstractBean>): SubscriptionTopology {
            var local = 0
            var vless = 0
            var ordinary = 0
            var groups = 0
            for (profile in profiles) {
                when {
                    profile is AutoSelectBean -> groups++
                    profile is InternalBean -> continue
                    SubscriptionPayloadShape.isLoopback(profile.serverAddress.orEmpty()) -> {
                        local++
                        if (profile is VMessBean && profile.alterId == -1) vless++
                    }
                    else -> ordinary++
                }
            }
            return SubscriptionTopology(local, vless, ordinary, groups)
        }
    }
}

/** One replaceable, non-backed-up snapshot. Never persist log text or a source identifier. */
internal class SubscriptionSnapshot(directory: File) {
    private val file = File(directory, "subscription-counts-v1")

    fun save(counts: SubscriptionTopology) {
        try {
            val temp = File.createTempFile("counts", ".tmp", file.parentFile)
            try {
                java.io.DataOutputStream(temp.outputStream()).use {
                    it.writeInt(counts.local)
                    it.writeInt(counts.localVless)
                    it.writeInt(counts.ordinary)
                    it.writeInt(counts.groups)
                }
                temp.renameTo(file)
            } finally { temp.delete() }
        } catch (_: Exception) { /* Diagnostics must not affect a committed update. */ }
    }

    fun read(): SubscriptionTopology? = try {
        java.io.DataInputStream(file.inputStream()).use {
            val counts = SubscriptionTopology(it.readInt(), it.readInt(), it.readInt(), it.readInt())
            counts.takeIf { c -> c.local >= 0 && c.localVless in 0..c.local &&
                c.ordinary >= 0 && c.groups >= 0 && it.read() == -1 }
        }
    } catch (_: Exception) { null }

    fun clear() { file.delete() }
}
