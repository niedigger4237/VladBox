package com.niefigger.hub.data.profile

import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.group.RawUpdater
import com.niefigger.hub.fmt.wireguard.ProtonTcpJson
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun importGeneratedWireGuard(name: String, text: String): Int = withContext(Dispatchers.IO) {
    try {
        val profiles = RawUpdater.parseWireGuard(text)
        if (profiles.isEmpty()) return@withContext 0
        val group = DataStore.selectedGroupForImport()
        for (bean in profiles) {
            bean.name = name
            ProfileManager.createProfile(group, bean)
        }
        DataStore.editingGroup = group
        profiles.size
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }
}

/** Import a single generated endpoint, never implicitly overwrite global DNS. */
internal suspend fun importGeneratedProtonEndpoint(text: String): Int = withContext(Dispatchers.IO) {
    try {
        val fragment = JSONObject(text)
        if (com.niefigger.hub.fmt.config.ProtonWarpProfile.recognizes(fragment)) {
            val bean = com.niefigger.hub.fmt.config.ProtonWarpProfile.parse(fragment)
            val group = DataStore.selectedGroupForImport()
            ProfileManager.createProfile(group, bean)
            DataStore.editingGroup = group
            return@withContext 1
        }
        require(fragment.keys().asSequence().all { it == "endpoints" || it == "dns" })
        val endpoints = fragment.getJSONArray("endpoints")
        require(endpoints.length() == 1)
        val node = endpoints.getJSONObject(0)
        val bean = if (com.niefigger.hub.fmt.config.ProtonS13Profile.recognizes(node)) {
            com.niefigger.hub.fmt.config.ProtonS13Profile.parse(node)
        } else ProtonTcpJson.parseGenerated(node)
        val group = DataStore.selectedGroupForImport()
        ProfileManager.createProfile(group, bean)
        DataStore.editingGroup = group
        1
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0
    }
}

/** Only admit the generated native MASQUE node, never an arbitrary full config. */
internal suspend fun importGeneratedMasque(text: String): Int = withContext(Dispatchers.IO) {
    try {
        val node = JSONObject(text)
        require(com.niefigger.hub.fmt.config.MasqueImport.isMasque(node))
        val bean = com.niefigger.hub.subscription.parse.SubscriptionJsonParser.parseJSON(node).single()
        val group = DataStore.selectedGroupForImport()
        ProfileManager.createProfile(group, bean)
        DataStore.editingGroup = group
        1
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { 0 }
}
