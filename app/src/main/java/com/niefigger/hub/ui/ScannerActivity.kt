package com.niefigger.hub.ui

import com.niefigger.hub.ui.qr.QrFailure
import android.Manifest
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.ImageDecoder
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.zxing.Result
import com.king.zxing.CameraScan
import com.king.zxing.DefaultCameraScan
import com.king.zxing.analyze.QRCodeAnalyzer
import com.king.zxing.util.CodeUtils
import com.king.zxing.util.LogUtils
import com.king.zxing.util.PermissionUtils
import com.niefigger.hub.R
import com.niefigger.hub.database.DataStore
import com.niefigger.hub.database.ProfileManager
import com.niefigger.hub.databinding.LayoutScannerBinding
import com.niefigger.hub.ui.qr.QrImportPayload
import com.niefigger.hub.ui.qr.QrScanSession
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.niefigger.hub.ui.documents.startFilesForResult
import com.niefigger.hub.fmt.importing.SubscriptionFoundException
import java.util.concurrent.atomic.AtomicInteger


class ScannerActivity : ThemedActivity(),
    CameraScan.OnScanResultCallback {

    lateinit var binding: LayoutScannerBinding
    lateinit var cameraScan: CameraScan
    private var session = QrScanSession()
    private var forwardedSubscription = false
    private val importedN = AtomicInteger(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        session = QrScanSession(savedInstanceState?.getBoolean("qr_picker_pending") == true)
        if (Build.VERSION.SDK_INT >= 25) getSystemService<ShortcutManager>()?.reportShortcutUsed("scan")
        binding = LayoutScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        // 二维码库
        initCameraScan()
        startCamera()
        binding.ivFlashlight.setOnClickListener { toggleTorchState() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("qr_picker_pending", session.current == QrScanSession.State.PICKER)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.scanner_menu, menu)
        return true
    }

    val importCodeFile = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) {
            if (session.cancelPicker()) resumeAnalysis()
            return@registerForActivityResult
        }
        if (!session.acceptGallery()) return@registerForActivityResult
        lifecycleScope.launch {
            for (uri in uris.distinct()) {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val bitmap = decodeGalleryImage(uri)
                        try { CodeUtils.parseCodeResult(bitmap) } finally { bitmap.recycle() }
                    }
                    importResult(result)
                    if (forwardedSubscription) break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showImportError(e)
                }
            }
            completeImport()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == R.id.action_import_file) {
            // Reserve the import session while the picker is open so the
            // camera cannot claim a result at the same time.
            if (session.openPicker()) {
                try {
                    cameraScan.setAnalyzeImage(false)
                    startFilesForResult(importCodeFile, "image/*")
                } catch (e: Exception) {
                    if (session.cancelPicker()) resumeAnalysis()
                    showImportError(e)
                }
            }
            true
        } else {
            super.onOptionsItemSelected(item)
        }
    }

    private fun decodeGalleryImage(uri: Uri): Bitmap {
        val maxDimension = 4096
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                require(width > 0 && height > 0) { "Invalid QR image" }
                val largest = maxOf(width, height)
                if (largest > maxDimension) {
                    decoder.setTargetSize(
                        (width.toLong() * maxDimension / largest).toInt().coerceAtLeast(1),
                        (height.toLong() * maxDimension / largest).toInt().coerceAtLeast(1)
                    )
                }
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireNotNull(contentResolver.openInputStream(uri)).use {
            BitmapFactory.decodeStream(it, null, options)
        }
        require(options.outWidth > 0 && options.outHeight > 0) { "Invalid QR image" }
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight).toLong() > maxDimension.toLong() * sample)
            sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return requireNotNull(requireNotNull(contentResolver.openInputStream(uri)).use {
            BitmapFactory.decodeStream(it, null, options)
        }) { "Invalid QR image" }
    }

    /**
     * 接收扫码结果回调
     * @param result 扫码结果
     * @return 返回true表示拦截，将不自动执行后续逻辑，为false表示不拦截，默认不拦截
     */
    override fun onScanResultCallback(result: Result?): Boolean {
        if (result == null || !session.acceptCamera()) return true
        lifecycleScope.launch {
            cameraScan.setAnalyzeImage(false)
            var error = R.string.action_import_err
            try {
                importResult(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Retry requires explicit user action; do not keep importing
                // the same invalid QR in every camera frame.
                error = (e as? QrFailure)?.messageRes ?: R.string.action_import_err
            }
            completeImport(error)
        }
        return true
    }

    private suspend fun importResult(result: Result?) {
        val text = result?.text ?: throw IllegalArgumentException("QR code not found")
        try {
            withContext(Dispatchers.IO) {
                val parsed = QrImportPayload.parse(text, providerReview("", false))
                val currentGroupId = DataStore.selectedGroupForImport()
                // Use the same atomic chain reconstruction as clipboard/file
                // import. Ordinary QR batches also commit as one transaction.
                ProfileManager.createImportedChains(currentGroupId, parsed.beans, parsed.chains)
                if (DataStore.selectedGroup != currentGroupId) DataStore.selectedGroup = currentGroupId
                importedN.addAndGet(parsed.count)
            }
        } catch (e: SubscriptionFoundException) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = e.link.toUri()
            })
            forwardedSubscription = true
        }
    }

    private fun showImportError(error: Exception? = null) {
        // Some parser exceptions contain credentials. Do not show or log the QR payload.
        Toast.makeText(this, (error as? QrFailure)?.messageRes ?: R.string.action_import_err, Toast.LENGTH_SHORT).show()
    }

    private fun resumeAnalysis() {
        if (!isFinishing && !isDestroyed && ::cameraScan.isInitialized &&
            PermissionUtils.checkPermission(this, Manifest.permission.CAMERA)) {
            cameraScan.setAnalyzeImage(true)
        }
    }

    private fun completeImport(@androidx.annotation.StringRes error: Int = R.string.action_import_err) {
        if (importedN.get() > 0 || forwardedSubscription) {
            finishImport()
            return
        }
        if (!session.fail() || isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setMessage(error)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (session.retry()) resumeAnalysis()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishImport() }
            .setCancelable(false)
            .show()
    }

    private fun finishImport() {
        session.close()
        val count = importedN.get()
        if (count > 0) {
            Toast.makeText(this, resources.getQuantityString(R.plurals.added, count, count), Toast.LENGTH_LONG).show()
        }
        finish()
    }

    /**
     * 初始化CameraScan
     */
    fun initCameraScan() {
        cameraScan = DefaultCameraScan(this, binding.previewView)
        cameraScan.setAnalyzer(QRCodeAnalyzer())
        cameraScan.setOnScanResultCallback(this)
        cameraScan.setNeedAutoZoom(true)
    }

    /**
     * 启动相机预览
     */
    fun startCamera() {
        if (PermissionUtils.checkPermission(this, Manifest.permission.CAMERA)) {
            cameraScan.setAnalyzeImage(session.current == QrScanSession.State.READY)
            cameraScan.startCamera()
        } else {
            LogUtils.d("checkPermissionResult != PERMISSION_GRANTED")
            PermissionUtils.requestPermission(
                this, Manifest.permission.CAMERA, CAMERA_PERMISSION_REQUEST_CODE
            )
        }
    }

    /**
     * 释放相机
     */
    private fun releaseCamera() {
        cameraScan.release()
    }

    /**
     * 切换闪光灯状态（开启/关闭）
     */
    protected fun toggleTorchState() {
        val isTorch = cameraScan.isTorchEnabled
        cameraScan.enableTorch(!isTorch)
        binding.ivFlashlight.isSelected = !isTorch
    }

    val CAMERA_PERMISSION_REQUEST_CODE = 0X86

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST_CODE) {
            requestCameraPermissionResult(permissions, grantResults)
        }
    }

    /**
     * 请求Camera权限回调结果
     * @param permissions
     * @param grantResults
     */
    fun requestCameraPermissionResult(permissions: Array<String>, grantResults: IntArray) {
        if (PermissionUtils.requestPermissionsResult(
                Manifest.permission.CAMERA, permissions, grantResults
            )
        ) {
            startCamera()
        } else {
            // Camera permission is not needed to import a QR from gallery.
            binding.ivFlashlight.isEnabled = false
        }
    }

    override fun onDestroy() {
        session.close()
        if (::cameraScan.isInitialized) releaseCamera()
        super.onDestroy()
    }
}