package io.nekohasekai.sagernet.bg.root

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RootMemorySamplerTest {
    private fun status(owner: String = "asteriskbox", phase: String = "running", core: String = "123", type: String = "sing-box") =
        JsonParser.parseString("""{"code":"ok","snapshot":{"owner":"$owner","phase":"$phase","coreType":"$type","supervisorPid":42,"corePid":$core}}""").asJsonObject

    @Test fun acceptsOnlyRunningOwnedSingBoxChild() {
        assertEquals(RootMemoryPolicy.Process(42, 123), RootMemoryPolicy.process(status(), "asteriskbox"))
        assertNull(RootMemoryPolicy.process(status(owner = "other"), "asteriskbox"))
        assertNull(RootMemoryPolicy.process(status(phase = "paused"), "asteriskbox"))
        assertNull(RootMemoryPolicy.process(status(core = "null"), "asteriskbox"))
        assertNull(RootMemoryPolicy.process(status(core = "42"), "asteriskbox"))
        assertNull(RootMemoryPolicy.process(status(type = "xray"), "asteriskbox"))
    }

    @Test fun validatesStartIdentityAndPssUnits() {
        assertEquals(RootMemoryPolicy.Measurement(123, 2048), RootMemoryPolicy.measurement("123 2", null))
        assertEquals(2048L, RootMemoryPolicy.measurement("123 2", 123L)?.pssBytes)
        assertNull(RootMemoryPolicy.measurement("124 2", 123L))
        assertNull(RootMemoryPolicy.measurement("123 0", null))
        assertNull(RootMemoryPolicy.measurement("123 9223372036854775807", null))
        assertNull(RootMemoryPolicy.measurement("123 2\n456 3", null))
    }
}
