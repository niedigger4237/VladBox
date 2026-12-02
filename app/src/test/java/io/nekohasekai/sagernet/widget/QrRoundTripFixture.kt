package io.nekohasekai.sagernet.widget

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.nekohasekai.sagernet.database.ProxyEntity
import org.junit.Assert.assertEquals

/** Render and detect the actual production QR raster, then invoke the
 * scanner's managed parser. No pure-symbol shortcut or synthetic text import. */
internal object QrRoundTripFixture {
    fun scan(text: String, size: Int = 800): String {
        val matrix = ShareQrCodec.encode(text, size)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix.get(i % matrix.width, i / matrix.width)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels)))
        val decoded = QRCodeReader().decode(bitmap).text
        assertEquals("QR must preserve the exact payload", text, decoded)
        return decoded
    }

    suspend fun roundTrip(entity: ProxyEntity, format: ProfileQrPayload.Format,
                          lookup: (Long) -> ProxyEntity? = { null }): QrImportPayload.Parsed =
        QrImportPayload.parse(scan(ProfileQrPayload.build(entity, format, lookup)))
}
