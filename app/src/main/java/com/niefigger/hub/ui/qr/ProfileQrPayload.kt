package com.niefigger.hub.ui.qr

import com.niefigger.hub.R
import com.niefigger.hub.database.ProxyEntity
import com.niefigger.hub.fmt.PortableChainBundle
import com.niefigger.hub.fmt.toUniversalLink
import com.niefigger.hub.fmt.v2ray.XrayJsonExport

/** Same production payload selection for the menu and QR regression tests.
 * Do not substitute another format when an explicit share format is requested. */
internal object ProfileQrPayload {
    enum class Format { STANDARD, SN, XRAY_MODERN, XRAY_LEGACY }

    fun supports(entity: ProxyEntity, format: Format): Boolean = when (format) {
        Format.STANDARD -> entity.haveStandardLink()
        Format.SN -> entity.haveLink() || entity.type == ProxyEntity.TYPE_CHAIN
        Format.XRAY_MODERN -> entity.haveLink() &&
            XrayJsonExport.supports(entity.requireBean(), XrayJsonExport.Format.MODERN)
        Format.XRAY_LEGACY -> entity.haveLink() &&
            XrayJsonExport.supports(entity.requireBean(), XrayJsonExport.Format.LEGACY)
    }

    fun build(entity: ProxyEntity, format: Format, lookup: (Long) -> ProxyEntity? = { null }): String {
        if (!supports(entity, format)) throw QrFailure(R.string.qr_format_unsupported, "Requested QR format is unsupported for this profile")
        return when (format) {
            Format.STANDARD -> entity.toStdLink()
            Format.SN -> if (entity.type == ProxyEntity.TYPE_CHAIN)
                PortableChainBundle.export(listOf(entity), lookup)
            else entity.requireBean().toUniversalLink()
            Format.XRAY_MODERN -> XrayJsonExport.build(entity.requireBean(), XrayJsonExport.Format.MODERN).toString()
            Format.XRAY_LEGACY -> XrayJsonExport.build(entity.requireBean(), XrayJsonExport.Format.LEGACY).toString()
        }
    }
}
