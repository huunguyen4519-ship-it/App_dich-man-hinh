package com.example.livetranslate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

class CaptureService : Service() {

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)      // ngôn ngữ nguồn
            .setTargetLanguage(TranslateLanguage.VIETNAMESE)   // ngôn ngữ đích
            .build()
    )
    private val cache = HashMap<String, String>()

    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: FrameLayout? = null
    private var width = 0
    private var height = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        // Android 14+: phải gọi startForeground trước khi tạo MediaProjection
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val resultCode = intent.getIntExtra("resultCode", 0)
        val data = intent.getParcelableExtra<Intent>("data") ?: return START_NOT_STICKY

        wm = getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        width = metrics.widthPixels
        height = metrics.heightPixels

        projection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(resultCode, data)
            ?.also {
                it.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() { stopSelf() }
                }, null)
            }

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay(
            "livetranslate", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )

        addOverlay()

        scope.launch {
            translator.downloadModelIfNeeded().await() // lần đầu cần internet để tải model
            while (isActive) {
                // Ẩn overlay để không chụp lại chính bản dịch của mình
                withContext(Dispatchers.Main) { overlay?.visibility = View.INVISIBLE }
                delay(250)
                val frame = grabFrame()
                withContext(Dispatchers.Main) { overlay?.visibility = View.VISIBLE }
                frame?.let { processFrame(it) }
                delay(900)
            }
        }
        return START_NOT_STICKY
    }

    private fun grabFrame(): Bitmap? {
        val image = reader?.acquireLatestImage() ?: return null
        return image.use { img ->
            val plane = img.planes[0]
            val padding = plane.rowStride - plane.pixelStride * width
            val raw = Bitmap.createBitmap(
                width + padding / plane.pixelStride, height, Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(plane.buffer)
            Bitmap.createBitmap(raw, 0, 0, width, height)
        }
    }

    private suspend fun processFrame(bmp: Bitmap) {
        val result = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        val items = result.textBlocks.mapNotNull { block ->
            val box = block.boundingBox ?: return@mapNotNull null
            box to translate(block.text)
        }
        withContext(Dispatchers.Main) { draw(items) }
    }

    private suspend fun translate(text: String): String =
        cache.getOrPut(text) { translator.translate(text).await() }

    private fun draw(items: List<Pair<Rect, String>>) {
        val layer = overlay ?: return
        layer.removeAllViews()
        for ((box, translated) in items) {
            val tv = TextView(this).apply {
                this.text = translated
                setTextColor(Color.BLACK)
                setBackgroundColor(Color.argb(235, 255, 255, 255))
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_PX, box.height() * 0.6f)
                setPadding(6, 0, 6, 0)
            }
            layer.addView(
                tv,
                FrameLayout.LayoutParams(box.width(), box.height()).apply {
                    leftMargin = box.left
                    topMargin = box.top
                }
            )
        }
    }

    private fun addOverlay() {
        overlay = FrameLayout(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(overlay, params)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("translate", "Dịch trực tiếp", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CaptureService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "translate")
            .setContentTitle("Đang dịch màn hình")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(0, "Dừng", stopIntent)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        virtualDisplay?.release()
        projection?.stop()
        overlay?.let { wm.removeView(it) }
        recognizer.close()
        translator.close()
        super.onDestroy()
    }
}
