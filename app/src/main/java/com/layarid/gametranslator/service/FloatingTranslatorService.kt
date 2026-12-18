package com.layarid.gametranslator.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.layarid.gametranslator.MainActivity
import com.layarid.gametranslator.R
import com.layarid.gametranslator.translator.SmartGameTranslator
import com.layarid.gametranslator.translator.TranslatedOverlayBlock
import com.layarid.gametranslator.ui.OverlayResultView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

class FloatingTranslatorService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "layarid_floating_channel"
        private const val NOTIFICATION_ID = 1042
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: ImageButton
    private lateinit var bubbleParams: WindowManager.LayoutParams

    private var resultOverlayView: OverlayResultView? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var activeCaptureWidth = 0
    private var activeCaptureHeight = 0

    private var isTranslating = false
    private var bubbleAttached = false

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private lateinit var smartTranslator: SmartGameTranslator

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                releaseVirtualDisplay()
                mediaProjection = null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        smartTranslator = SmartGameTranslator(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (code == Activity.RESULT_OK && data != null) {
            try {
                // WAJIB di Android 14/15/16: startForeground(MEDIA_PROJECTION) HARUS dipanggil SEBELUM getMediaProjection()
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgType)

                // Bersihkan sesi lama jika pengguna mengaktifkan ulang izin layar
                releaseProjectionSession()

                val projectionManager =
                    getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = projectionManager.getMediaProjection(code, data)?.apply {
                    registerCallback(projectionCallback, mainHandler)
                }

                if (!bubbleAttached) {
                    attachFloatingBubble()
                    bubbleAttached = true
                }
                showToast("Tombol melayang aktif! Ketuk untuk terjemahkan layar.")
            } catch (t: Throwable) {
                showToast("Gagal memulai layanan layar: ${t.localizedMessage ?: "Izin ditolak"}")
                stopSelf()
            }
        } else if (!bubbleAttached) {
            showToast("Izin tangkap layar tidak ditemukan.")
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun attachFloatingBubble() {
        bubbleView = ImageButton(this).apply {
            setImageResource(R.drawable.ic_translate_bubble)
            setBackgroundResource(R.drawable.bg_floating_bubble)
            contentDescription = "Terjemahkan layar"
            elevation = 12f
        }

        bubbleParams = WindowManager.LayoutParams(
            dpToPx(54),
            dpToPx(54),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(16)
            y = dpToPx(160)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    bubbleParams.x = initialX + dx
                    bubbleParams.y = initialY + dy
                    runCatching { windowManager.updateViewLayout(bubbleView, bubbleParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onBubbleClicked()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubbleView, bubbleParams)
    }

    private fun onBubbleClicked() {
        if (isTranslating) return
        if (resultOverlayView != null) {
            dismissOverlay()
            return
        }

        val projection = mediaProjection
        if (projection == null) {
            requestScreenCaptureRegrant()
            return
        }

        isTranslating = true
        showToast("Memindai layar...")

        serviceScope.launch {
            try {
                // Pastikan model EN -> ID sudah tersedia (unduh jika belum)
                val modelReady = withContext(Dispatchers.IO) {
                    smartTranslator.isIndonesianModelDownloaded()
                }
                if (!modelReady) {
                    showToast("Mengunduh kamus offline Inggris -> Indonesia...")
                    runCatching {
                        withContext(Dispatchers.IO) {
                            smartTranslator.ensureOfflineModelReady()
                        }
                    }.onFailure { err ->
                        showToast("Gagal unduh kamus offline: ${err.localizedMessage}. Memakai kamus game lokal.")
                    }
                }

                // Sembunyikan tombol melayang sesaat agar tidak menutupi teks game
                bubbleView.visibility = View.INVISIBLE
                delay(90)

                val bitmap = withTimeoutOrNull(2800L) {
                    captureSingleFrame(projection)
                }
                bubbleView.visibility = View.VISIBLE

                if (bitmap == null) {
                    showToast("Gagal menangkap layar. Pastikan game tidak memblokir tangkap layar.")
                    return@launch
                }

                val translatedBlocks = withContext(Dispatchers.Default) {
                    try {
                        val visionText = runOfflineOcr(bitmap)
                        val regions = smartTranslator.mergeOcrBlocks(visionText)
                        regions.map { smartTranslator.translateRegion(it) }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }

                if (translatedBlocks.isEmpty()) {
                    showToast("Tidak ada teks Inggris yang terdeteksi di layar.")
                } else {
                    showTranslationOverlay(translatedBlocks)
                }
            } catch (sec: SecurityException) {
                // Token MediaProjection kedaluwarsa/dihentikan sistem Android 14/15/16
                releaseProjectionSession()
                requestScreenCaptureRegrant()
            } catch (t: Throwable) {
                showToast("Gagal memindai: ${t.localizedMessage ?: "Kesalahan tidak dikenal"}")
            } finally {
                if (::bubbleView.isInitialized) {
                    bubbleView.visibility = View.VISIBLE
                }
                isTranslating = false
            }
        }
    }

    private fun requestScreenCaptureRegrant() {
        showToast("Izin tangkap layar perlu diperbarui, membuka LayarID...")
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_REGRANT_PROJECTION, true)
        }
        startActivity(intent)
    }

    private fun getCurrentScreenMetrics(): Triple<Int, Int, Int> {
        val density = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), density)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1), density)
        }
    }

    private suspend fun captureSingleFrame(projection: MediaProjection): Bitmap? =
        suspendCancellableCoroutine { cont ->
            val (width, height, density) = getCurrentScreenMetrics()
            val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            var frameHandled = false

            imageReader.setOnImageAvailableListener({ reader ->
                if (frameHandled) return@setOnImageAvailableListener
                val image = try {
                    reader.acquireLatestImage()
                } catch (_: Throwable) {
                    null
                } ?: return@setOnImageAvailableListener

                frameHandled = true
                try {
                    val imgWidth = image.width
                    val imgHeight = image.height
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    buffer.rewind()

                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * imgWidth
                    val paddedWidth =
                        imgWidth + if (pixelStride > 0) rowPadding / pixelStride else 0

                    val rawBitmap = Bitmap.createBitmap(
                        paddedWidth.coerceAtLeast(imgWidth),
                        imgHeight,
                        Bitmap.Config.ARGB_8888
                    )
                    rawBitmap.copyPixelsFromBuffer(buffer)

                    val finalBitmap = if (paddedWidth > imgWidth) {
                        Bitmap.createBitmap(rawBitmap, 0, 0, imgWidth, imgHeight).also {
                            rawBitmap.recycle()
                        }
                    } else {
                        rawBitmap
                    }

                    if (cont.isActive) cont.resume(finalBitmap)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                } finally {
                    runCatching { image.close() }
                    runCatching { reader.setOnImageAvailableListener(null, null) }
                    // Pause VirtualDisplay saat idle agar 0% CPU/GPU tanpa menghancurkan token MediaProjection
                    runCatching { virtualDisplay?.setSurface(null) }
                    runCatching { reader.close() }
                }
            }, mainHandler)

            try {
                val existingDisplay = virtualDisplay
                if (existingDisplay == null) {
                    activeCaptureWidth = width
                    activeCaptureHeight = height
                    virtualDisplay = projection.createVirtualDisplay(
                        "LayarID-SingleShot",
                        width,
                        height,
                        density,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        imageReader.surface,
                        null,
                        mainHandler
                    )
                } else {
                    if (width != activeCaptureWidth || height != activeCaptureHeight) {
                        existingDisplay.resize(width, height, density)
                        activeCaptureWidth = width
                        activeCaptureHeight = height
                    }
                    existingDisplay.setSurface(imageReader.surface)
                }
            } catch (t: Throwable) {
                runCatching { imageReader.setOnImageAvailableListener(null, null) }
                runCatching { imageReader.close() }
                if (cont.isActive) cont.resumeWithException(t)
            }

            cont.invokeOnCancellation {
                runCatching { imageReader.setOnImageAvailableListener(null, null) }
                runCatching { virtualDisplay?.setSurface(null) }
                runCatching { imageReader.close() }
            }
        }

    private suspend fun runOfflineOcr(bitmap: Bitmap): Text =
        suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            textRecognizer.process(inputImage)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resumeWithException(err)
                }
        }

    private fun showTranslationOverlay(blocks: List<TranslatedOverlayBlock>) {
        dismissOverlay()
        if (blocks.isEmpty()) return

        val overlay = OverlayResultView(this, blocks) {
            dismissOverlay()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        resultOverlayView = overlay
        windowManager.addView(overlay, params)
    }

    private fun dismissOverlay() {
        resultOverlayView?.let {
            runCatching { windowManager.removeView(it) }
            resultOverlayView = null
        }
    }

    private fun releaseVirtualDisplay() {
        runCatching { virtualDisplay?.setSurface(null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun releaseProjectionSession() {
        releaseVirtualDisplay()
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun showToast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt()

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Tombol Melayang LayarID",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LayarID Siap Menerjemahkan")
            .setContentText("Mode hemat baterai aktif. Ketuk tombol melayang saat butuh terjemahan.")
            .setSmallIcon(R.drawable.ic_translate_bubble)
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        dismissOverlay()
        if (bubbleAttached && ::bubbleView.isInitialized) {
            runCatching { windowManager.removeView(bubbleView) }
            bubbleAttached = false
        }
        releaseProjectionSession()
        textRecognizer.close()
        smartTranslator.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
