package com.niefigger.hub.util.android

import com.niefigger.hub.BuildConfig
import com.niefigger.hub.NieFiggerHub

val app get() = NieFiggerHub.application

const val isOss = BuildConfig.FLAVOR == "oss"
const val isPlay = BuildConfig.FLAVOR == "play"
const val isPreview = BuildConfig.FLAVOR == "preview"
