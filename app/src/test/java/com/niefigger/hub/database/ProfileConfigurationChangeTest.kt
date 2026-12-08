package com.niefigger.hub.database

import com.niefigger.hub.fmt.socks.SOCKSBean
import com.niefigger.hub.fmt.v2ray.VMessBean
import org.junit.Assert.*
import org.junit.Test

class ProfileConfigurationChangeTest {
    private fun row(name: String = "Fixture", host: String = "example.org") =
        ProxyEntity(id = 7, groupId = 3, userOrder = 1).putBean(VMessBean().apply {
            this.name = name
            serverAddress = host
            serverPort = 443
            uuid = "00000000-0000-4000-8000-000000000001"
            alterId = -1
            initializeDefaultValues()
        })

    private fun changed(old: ProxyEntity?, updated: ProxyEntity) =
        ProfileConfigurationChange.configurationChanged(old, updated)

    @Test fun missingPreviousProfileIsChanged() {
        assertTrue(changed(null, row()))
    }

    @Test fun statisticsAndOrderingAloneAreNotConfigurationChanges() {
        val old = row()
        val updated = row().apply {
            tx = 123
            rx = 456
            status = 1
            ping = 99
            error = "fixture"
            userOrder = 2
            uuid = "row-metadata"
            dirty = true
        }
        assertFalse(changed(old, updated))
    }

    @Test fun groupOrProtocolTypeChangeTriggersNotification() {
        val old = row()
        assertTrue(changed(old, row().apply { groupId = 4 }))
        val socks = ProxyEntity(id = 7, groupId = 3).putBean(SOCKSBean().apply {
            name = "Fixture"
            serverAddress = "example.org"
            serverPort = 443
            initializeDefaultValues()
        })
        assertTrue(changed(old, socks))
    }

    @Test fun displayNameChangeIsDetectedDespiteNameIgnoringBeanEquality() {
        val old = row("Old")
        val updated = row("New")
        assertEquals(old.requireBean(), updated.requireBean())
        assertTrue(changed(old, updated))
        assertFalse(changed(row(""), row("example.org:443")))
    }

    @Test fun connectionAndLocalOverridesAreConfigurationChanges() {
        val old = row()
        assertTrue(changed(old, row(host = "new.example.org")))
        assertTrue(changed(old, row().apply {
            requireBean().customOutboundJson = """{"tag":"local"}"""
        }))
        assertTrue(changed(old, row().apply {
            requireBean().customConfigJson = """{"local":true}"""
        }))
        assertFalse(changed(old, row()))
    }
}
