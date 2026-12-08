package com.niefigger.hub.database

/** One-time default routing installation and narrow legacy Analysis migration. */
internal object DefaultRouteTemplate {
    /** One-time replacement requested for the Default routing template. */
    fun installDefaultRouteTemplate() {
        val store = DataStore.configurationStore
        if (store.getBoolean("defaultRouteTemplateV1Installed", false)) return
        com.niefigger.hub.bg.root.RootBootInputs.change {
            HubDatabase.instance.runInTransaction {
                if (store.getBoolean("defaultRouteTemplateV1Installed", false)) return@runInTransaction
                HubDatabase.rulesDao.reset()
                val defaults = defaultRules()
                HubDatabase.rulesDao.insert(defaults)
                store.putBoolean("defaultRouteTemplateV1Installed", true)
            }
        }
    }

    /** Update existing Default Analysis rules without resetting user customizations. */
    fun migrateDefaultAnalysisDomains() {
        migrateAnalysis(
            selectedId = { RouteProfiles.selectedId() },
            readRules = { HubDatabase.rulesDao.allRules() },
            writeRule = { HubDatabase.rulesDao.updateRule(it) },
        )
    }
    internal fun defaultRules(): List<RuleEntity> = listOf(
        RuleEntity(name = "Ads", userOrder = 1, enabled = true,
            domains = "geosite:category-ads-all", outbound = -2L),
        RuleEntity(name = "Analysis", userOrder = 2, enabled = true,
            domains = "appcenter.ms\nfirebase.io\ncrashlytics.com", outbound = -2L),
        RuleEntity(name = "Direct IP", userOrder = 3, enabled = true,
            ip = "geoip:ru\ngeoip:private", outbound = -1L),
        RuleEntity(name = "Direct Domain", userOrder = 4, enabled = true,
            domains = listOf("geosite:category-gov-ru", "geosite:category-ru",
                "geosite:ru-suffixes", "geosite:yandex", "geosite:mailru",
                "geosite:vk", "geosite:private").joinToString("\n"), outbound = -1L)
    )

    internal fun migrateAnalysis(
        selectedId: () -> String,
        readRules: () -> List<RuleEntity>,
        writeRule: (RuleEntity) -> Unit,
    ) {
        if (selectedId() != "default") return
        readRules()
            .filter { it.name == "Analysis" }
            .forEach { rule ->
                val old = "domain:appcenter.ms\ndomain:firebase.io\ndomain:crashlytics.com"
                if (rule.domains == old) {
                    rule.domains = "appcenter.ms\nfirebase.io\ncrashlytics.com"
                    writeRule(rule)
                }
            }
    }
}
