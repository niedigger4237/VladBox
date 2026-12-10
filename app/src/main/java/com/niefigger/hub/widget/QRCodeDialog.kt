package com.niefigger.hub.widget

import com.niefigger.hub.ui.qr.QrFailure
import com.niefigger.hub.ui.qr.ShareQrCodec
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.niefigger.hub.R
import com.niefigger.hub.ui.MainActivity
import kotlin.math.roundToInt

class QRCodeDialog() : DialogFragment() {

    companion object {
        private const val KEY_URL = "io.nekohasekai.sagernet.QRCodeDialog.KEY_URL"
        private const val KEY_NAME = "io.nekohasekai.sagernet.QRCodeDialog.KEY_NAME"
    }

    constructor(url: String, displayName: String) : this() {
        arguments = bundleOf(
            Pair(KEY_URL, url), Pair(KEY_NAME, displayName)
        )
    }

    /**
     * Based on:
     * https://android.googlesource.com/platform/
    packages/apps/Settings/+/0d706f0/src/com/android/settings/wifi/qrcode/QrCodeGenerator.java
     * https://android.googlesource.com/platform/
    packages/apps/Settings/+/8a9ccfd/src/com/android/settings/wifi/dpp/WifiDppQrCodeGeneratorFragment.java#153
     */
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ) = try {
        // get display size
        var pixelMin = 0

        try {
            val displayMetrics: DisplayMetrics = requireContext().resources.displayMetrics
            val height: Int = displayMetrics.heightPixels
            val width: Int = displayMetrics.widthPixels
            pixelMin = if (height > width) width else height
            pixelMin = (pixelMin * 0.8).roundToInt()
        } catch (e: Exception) {
        }

        val size = if (pixelMin > 0) pixelMin else resources.getDimensionPixelSize(R.dimen.qrcode_size)

        // draw QR Code
        val url = arguments?.getString(KEY_URL) ?: throw QrFailure(R.string.qr_missing_content, "Missing QR content")
        val displayName = arguments?.getString(KEY_NAME).orEmpty()

        val qrBits = ShareQrCodec.encode(url, size)
        // Do not show a verified bitmap at a smaller, fractional scale.
        // On a genuinely small window use the existing non-QR export path.
        if (qrBits.width > size) throw QrFailure(
            R.string.qr_small_screen,
            "Screen too small for a readable QR code; use clipboard or file export",
        )
        val pixels = IntArray(qrBits.width * qrBits.height) { i ->
            if (qrBits.get(i % qrBits.width, i / qrBits.width)) Color.BLACK else Color.WHITE
        }
        LinearLayout(context).apply {
            // Layout
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER

            // QR Code Image View
            addView(ImageView(context).apply {
                // Explicit physical-pixel dimensions avoid density scaling.
                scaleType = ImageView.ScaleType.CENTER
                layoutParams = LinearLayout.LayoutParams(qrBits.width, qrBits.height)
                setImageBitmap(Bitmap.createBitmap(pixels, qrBits.width, qrBits.height, Bitmap.Config.RGB_565).apply {
                    density = Bitmap.DENSITY_NONE
                })
            })

            // Text View
            addView(TextView(context).apply {
                gravity = Gravity.CENTER
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                text = displayName
            })
        }
    } catch (e: IllegalArgumentException) {
        (activity as? MainActivity)?.snackbar((e as? QrFailure)?.messageRes ?: R.string.qr_render_failed)?.show()
        dismissAllowingStateLoss()
        null
    }
}