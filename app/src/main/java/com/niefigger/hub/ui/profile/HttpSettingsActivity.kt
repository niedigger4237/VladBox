package com.niefigger.hub.ui.profile

import com.niefigger.hub.fmt.http.HttpBean

class HttpSettingsActivity : StandardV2RaySettingsActivity() {

    override fun createEntity() = HttpBean()

}
