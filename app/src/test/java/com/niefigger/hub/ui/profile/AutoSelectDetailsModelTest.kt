package com.niefigger.hub.ui.profile

import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.internal.AutoSelectBean
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinition
import com.niefigger.hub.subscription.parse.XrayAutoSelectDefinitionTest
import org.junit.Assert.*
import org.junit.Test

class AutoSelectDetailsModelTest {
    @Test fun validatedReadOnlyProjectionOmitsSecretsAndPreservesOrder() {
        val bean = XrayAutoSelectDefinition.prepare(XrayAutoSelectDefinitionTest().fixture()).single()
        val model = AutoSelectDetailsModel.from(ProxyEntity(id = 42).putBean(bean))
        assertEquals("leastLoad", model.strategy)
        assertEquals("Burst Observatory", model.observer)
        assertEquals("8h", model.interval)
        assertEquals("3s", model.timeout)
        assertEquals(1, model.sampling)
        assertEquals(14, model.protocols.size)
        assertTrue(model.protocols.all { it.contains("VLESS", ignoreCase = true) })
        val rendered = model.toString()
        assertFalse(rendered.contains("node1.example.org"))
        assertFalse(rendered.contains("00000000-0000-4000-8000-000000000001"))
        assertFalse(rendered.contains("Super_Balancer"))
        assertFalse(rendered.contains("https://"))
    }

    @Test fun invalidOrWrongTypeCannotProduceDetails() {
        assertTrue(runCatching { AutoSelectDetailsModel.from(ProxyEntity()) }.isFailure)
        val row = ProxyEntity(type = ProxyEntity.TYPE_AUTO_SELECT,
            autoSelectBean = AutoSelectBean().apply { initializeDefaultValues(); definition = "{}" })
        assertTrue(runCatching { AutoSelectDetailsModel.from(row) }.isFailure)
    }
}
