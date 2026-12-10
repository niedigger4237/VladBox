package com.niefigger.hub.ui.qr

import com.niefigger.hub.R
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

    // Version 40-L has at most 7089 numeric digits. UTF-8 byte-mode
    // payloads have a smaller capacity; ZXing determines the exact fit.
    private const val MAX_INPUT_CHARS = 7089
    private const val MIN_MODULE_PIXELS = 3
    private const val MAX_RENDER_SIZE = 1600

    private fun render(symbol: BitMatrix, size: Int): BitMatrix {
        // symbol contains the complete four-module quiet zone. Scale by
        // integer modules, then center with white padding; never crop it.
        val dimension = maxOf(size.coerceAtMost(MAX_RENDER_SIZE), symbol.width * MIN_MODULE_PIXELS)
        val scale = dimension / symbol.width
        val offset = (dimension - symbol.width * scale) / 2
        return BitMatrix(dimension, dimension).apply {
            for (y in 0 until symbol.height) for (x in 0 until symbol.width) {
                if (symbol.get(x, y)) setRegion(offset + x * scale, offset + y * scale, scale, scale)
            }
        }
    }

    fun encode(text: String, size: Int): BitMatrix {
        if (text.isEmpty()) throw QrFailure(R.string.qr_empty, "Empty QR content")
        if (size <= 0) throw QrFailure(R.string.qr_invalid_size, "Invalid QR size")
        if (text.length > MAX_INPUT_CHARS) throw QrFailure(R.string.qr_payload_too_large, "QR content too large; use clipboard or file export")
        val hints = mutableMapOf<EncodeHintType, Any>(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 4
        )
        val writer = QRCodeWriter()
        fun candidate(): BitMatrix {
            // Request the native module matrix (including quiet zone).
            val symbol = writer.encode(text, BarcodeFormat.QR_CODE, 1, 1, hints)
            return render(symbol, size)
        }
        try {
            val preferred = candidate()
            if (readable(preferred, text)) return preferred
            for (mask in 0..7) {
                hints[EncodeHintType.QR_MASK_PATTERN] = mask
                val matrix = candidate()
                if (readable(matrix, text)) return matrix
            }
        } catch (e: WriterException) {
            throw QrFailure(R.string.qr_payload_invalid, "QR content too large or invalid; use clipboard or file export", e)
        }
        throw QrFailure(R.string.qr_unreadable, "QR code cannot be reliably decoded; use clipboard or file export")
    }
}
