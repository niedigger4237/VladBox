package io.nekohasekai.sagernet.widget

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Keep the complete quiet zone and avoid symbols that confuse the finder
 * detector despite having valid data modules. Only the QR mask may change. */
internal object ShareQrCodec {
    private fun readable(matrix: BitMatrix, text: String): Boolean {
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix.get(i % matrix.width, i / matrix.width)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        return try {
            val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels)))
            QRCodeReader().decode(image).text == text
        } catch (_: ReaderException) {
            false
        }
    }

    fun encode(text: String, size: Int): BitMatrix {
        require(text.isNotEmpty()) { "Empty QR content" }
        require(size > 0) { "Invalid QR size" }
        val hints = mutableMapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 4
        )
        val writer = QRCodeWriter()
        // A very small rendering can have just one pixel per module. Check a
        // readable raster instead, but still return the requested full matrix.
        val checkSize = if (size < 320) 800 else size
        try {
            val preferred = writer.encode(text, BarcodeFormat.QR_CODE, checkSize, checkSize, hints)
            if (readable(preferred, text)) {
                return if (size == checkSize) preferred
                else writer.encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            }
            // The default ISO penalty scoring does not guarantee finder
            // detection. Try the other legal masks without changing the data.
            for (mask in 0..7) {
                hints[EncodeHintType.QR_MASK_PATTERN] = mask
                val candidate = writer.encode(text, BarcodeFormat.QR_CODE, checkSize, checkSize, hints)
                if (readable(candidate, text)) {
                    return if (size == checkSize) candidate
                    else writer.encode(text, BarcodeFormat.QR_CODE, size, size, hints)
                }
            }
        } catch (e: WriterException) {
            throw IllegalArgumentException("QR content too large or invalid; use clipboard or file export", e)
        }
        throw IllegalArgumentException("QR code cannot be reliably decoded; use clipboard or file export")
    }
}
