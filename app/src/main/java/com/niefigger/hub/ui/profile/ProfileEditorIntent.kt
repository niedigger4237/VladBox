package com.niefigger.hub.ui.profile

import android.content.Context
import android.content.Intent
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.proxy.anytls.AnyTLSSettingsActivity
import com.niefigger.hub.proxy.config.ConfigSettingActivity
import com.niefigger.hub.proxy.shadowtls.ShadowTLSSettingsActivity

/** Navigation belongs to the UI, not to the stored profile. */
internal fun ProxyEntity.settingIntent(ctx: Context, isSubscription: Boolean): Intent {
    return Intent(
        ctx, when (type) {
            ProxyEntity.TYPE_SOCKS -> SocksSettingsActivity::class.java
            ProxyEntity.TYPE_HTTP -> HttpSettingsActivity::class.java
            ProxyEntity.TYPE_SS -> ShadowsocksSettingsActivity::class.java
            ProxyEntity.TYPE_VMESS -> VMessSettingsActivity::class.java
            ProxyEntity.TYPE_TROJAN -> TrojanSettingsActivity::class.java
            ProxyEntity.TYPE_TROJAN_GO -> TrojanGoSettingsActivity::class.java
            ProxyEntity.TYPE_MIERU -> MieruSettingsActivity::class.java
            ProxyEntity.TYPE_NAIVE -> NaiveSettingsActivity::class.java
            ProxyEntity.TYPE_HYSTERIA -> HysteriaSettingsActivity::class.java
            ProxyEntity.TYPE_SSH -> SSHSettingsActivity::class.java
            ProxyEntity.TYPE_WG -> WireGuardSettingsActivity::class.java
            ProxyEntity.TYPE_TUIC -> TuicSettingsActivity::class.java
            ProxyEntity.TYPE_SHADOWTLS -> ShadowTLSSettingsActivity::class.java
            ProxyEntity.TYPE_ANYTLS -> AnyTLSSettingsActivity::class.java
            ProxyEntity.TYPE_USER_AUTO_SELECT, ProxyEntity.TYPE_AUTO_SELECT -> AutoSelectDetailsActivity::class.java
            ProxyEntity.TYPE_CHAIN -> ChainSettingsActivity::class.java
            ProxyEntity.TYPE_CONFIG -> ConfigSettingActivity::class.java
            else -> throw IllegalArgumentException()
        }
    ).apply {
        putExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, id)
        putExtra(ProfileSettingsActivity.EXTRA_IS_SUBSCRIPTION, isSubscription)
    }
}
