package io.nekohasekai.sagernet.aidl

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class SpeedDisplayData(
    // Bytes per second
    var txRateProxy: Long = 0L,
    var rxRateProxy: Long = 0L,
    var txRateDirect: Long = 0L,
    var rxRateDirect: Long = 0L,

    // Bytes for the current session
    // Outbound "bypass" usage is not counted
    var txTotal: Long = 0L,
    var rxTotal: Long = 0L,

    // Identity and monotonic measurement time of the producing core session.
    val sessionId: Long = 0L,
    val sampledAtMs: Long = 0L,
    // A counter synchronization is not a measured speed (including zero).
    val rateValid: Boolean = true,
) : Parcelable
