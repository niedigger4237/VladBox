package com.niefigger.hub.generator.common

import org.junit.Test
import org.junit.Assert.*
import com.niefigger.hub.config.wireguard.ProtonConfExporter as Conf
import com.niefigger.hub.config.wireguard.validation.WarpConfigValidation

class AwgJunkValidationTest {
    @Test fun bothEditorsUseSameApplicationBounds() {
        for (wireSock in listOf(false, true)) {
            val limit = if (wireSock) 1280 else 65535
            val format = if (wireSock) Conf.Format.WIRESOCK else Conf.Format.AWG
            for ((count, min, max) in listOf(
                Triple(0, 0, 0), Triple(128, 0, limit),
                Triple(1, limit, limit), Triple(129, 0, 1),
                Triple(1, 2, 1), Triple(1, 0, limit + 1))) {
                val expected = count in 0..128 && min in 0..limit && max in min..limit
                val warp = runCatching {
                    WarpConfigValidation.junk(mapOf("jc" to count.toString(), "jmin" to min.toString(),
                        "jmax" to max.toString()), wireSock = wireSock)
                }
                val proton = runCatching {
                    Conf.validate(Conf.Options(format = format, junk = Conf.Junk.CUSTOM,
                        jc = count, jmin = min, jmax = max))
                }
                assertEquals(expected, warp.isSuccess)
                assertEquals(expected, proton.isSuccess)
            }
        }
    }
}
