package io.nekohasekai.sagernet.widget

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Keep the full matrix, including the quiet zone, even for version 40 codes. */
internal object ShareQrCodec {
    fun encode(text: String, size: Int): BitMatrix {
        require(text.isNotEmpty()) { "Empty QR content" }
        require(size > 0) { "Invalid QR size" }
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 4
        )
        return try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        } catch (e: WriterException) {
            throw IllegalArgumentException("QR content too large or invalid; use clipboard or file export", e)
        }
    }
}
