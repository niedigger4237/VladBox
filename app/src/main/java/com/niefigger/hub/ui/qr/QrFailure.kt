package com.niefigger.hub.ui.qr

import androidx.annotation.StringRes

internal class QrFailure(
    @StringRes val messageRes: Int,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)
