package com.niefigger.hub.util.android

import com.niefigger.hub.BuildConfig
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.database.DataStore

val app get() = NieFiggerHub.application

val isExpert: Boolean by lazy { BuildConfig.DEBUG || DataStore.isExpert }
const val isOss = BuildConfig.FLAVOR == "oss"
const val isPlay = BuildConfig.FLAVOR == "play"
const val isPreview = BuildConfig.FLAVOR == "preview"
