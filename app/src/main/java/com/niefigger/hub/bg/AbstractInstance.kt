package com.niefigger.hub.bg

import java.io.Closeable

interface AbstractInstance : Closeable {

    fun launch()

}