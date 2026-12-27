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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max

class CaptureService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.livetranslate.STOP"
        private const val NOTIF_ID = 1
        private const val CHANNEL_ID = "translate"
        private const val POLL_MS = 1500L
        private const val CHANGE_THRESHOLD = 3

        @Volatile
        var isRunning = false
            private set
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private lateinit var wm: WindowManager
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var rootView: FrameLayout? = null
    private var layer: FrameLayout? = null
    private var statusView: TextView? = null
    private var width = 0
    private var height = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        // Android 14+: phải gọi startForeground trước khi dùng MediaProjection
        startForeground(
            NOTIF_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
        if (isRunning) return START_NOT_STICKY

        val resultCode = intent.getIntExtra("resultCode", 0)
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        wm = getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        width = metrics.widthPixels
        height = metrics.heightPixels

        val proj = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(resultCode, data)
        if (proj == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, null)

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = proj.createVirtualDisplay(
            "livetranslate", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )

        isRunning = true
        addOverlay()
        scope.launch { translationLoop() }
        return START_NOT_STICKY
    }

    private suspend fun CoroutineScope.translationLoop() {
        val prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        val apiKey = prefs.getString(Prefs.KEY_API, "").orEmpty()
        val model = prefs.getString(Prefs.KEY_MODEL, Prefs.DEFAULT_MODEL)
            .orEmpty().ifBlank { Prefs.DEFAULT_MODEL }

        if (apiKey.isBlank()) {
            setStatus("Chưa có Gemini API key")
            return
        }

        var lastSig: IntArray? = null
        while (isActive) {
            val frame = captureFrame()
            if (frame != null) {
                val sig = signature(frame)
                val prev = lastSig
                // Chỉ gọi Gemini khi màn hình thực sự thay đổi
                if (prev == null || difference(sig, prev) > CHANGE_THRESHOLD) {
                    lastSig = sig
                    setStatus("Đang dịch…")
                    try {
                        val jpeg = toJpeg(frame)
                        val blocks = GeminiClient.translateFrame(apiKey, model, jpeg)
                        draw(blocks)
                        setStatus(if (blocks.isEmpty()) "Không thấy chữ" else null)
                    } catch (e: Exception) {
                        lastSig = null // thử lại ở vòng sau
                        setStatus("Lỗi: ${e.message?.take(100)}")
                    }
                }
                frame.recycle()
            }
            delay(POLL_MS)
        }
    }

    /** Ẩn overlay trong lúc chụp để không chụp lại chính bản dịch. */
    private suspend fun captureFrame(): Bitmap? {
        withContext(Dispatchers.Main) { rootView?.visibility = View.INVISIBLE }
        delay(150)
        val image = reader?.acquireLatestImage()
        withContext(Dispatchers.Main) { rootView?.visibility = View.VISIBLE }
        image ?: return null

        return image.use { img ->
            val plane = img.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * width
            val raw = Bitmap.createBitmap(
                width + rowPadding / plane.pixelStride, height, Bitmap.Config.ARGB_8888
            )
            raw.copyPixelsFromBuffer(plane.buffer)
            Bitmap.createBitmap(raw, 0, 0, width, height).also { raw.recycle() }
        }
    }

    private fun toJpeg(src: Bitmap): ByteArray {
        val scale = 1024f / max(src.width, src.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                src, (src.width * scale).toInt(), (src.height * scale).toInt(), true
            )
        } else src
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        if (small !== src) small.recycle()
        return out.toByteArray()
    }

    /** Vân tay nhỏ (16x16 độ sáng) để phát hiện màn hình có đổi hay không. */
    private fun signature(bmp: Bitmap): IntArray {
        val tiny = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        val px = IntArray(256)
        tiny.getPixels(px, 0, 16, 0, 0, 16, 16)
        tiny.recycle()
        return IntArray(256) { i ->
            val c = px[i]
            ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3
        }
    }

    private fun difference(a: IntArray, b: IntArray): Int {
        var sum = 0
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum / a.size
    }

    private suspend fun draw(blocks: List<GeminiClient.Block>) = withContext(Dispatchers.Main) {
        val container = layer ?: return@withContext
        container.removeAllViews()

        for (b in blocks) {
            if (b.box.size < 4) continue
            val (ymin, xmin, ymax, xmax) = b.box
            val left = xmin * width / 1000
            val top = ymin * height / 1000
            val w = (xmax - xmin) * width / 1000
            val h = (ymax - ymin) * height / 1000
            if (w < 12 || h < 8) continue

            val tv = TextView(this@CaptureService).apply {
                text = b.translation.ifBlank { b.text }
                setTextColor(Color.parseColor("#111827"))
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(dp(3), 0, dp(3), 0)
                background = roundRect(Color.argb(232, 255, 255, 255), 6)
                setAutoSizeTextTypeUniformWithConfiguration(
                    6, max(h, 9), 1, TypedValue.COMPLEX_UNIT_PX
                )
            }
            container.addView(
                tv,
                FrameLayout.LayoutParams(w, h).apply {
                    leftMargin = left
                    topMargin = top
                }
            )
        }
    }

    private suspend fun setStatus(message: String?) = withContext(Dispatchers.Main) {
        val tv = statusView ?: return@withContext
        if (message.isNullOrBlank()) {
            tv.visibility = View.GONE
        } else {
            tv.text = message
            tv.visibility = View.VISIBLE
        }
    }

    private fun addOverlay() {
        val content = FrameLayout(this)
        val status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = roundRect(Color.parseColor("#CC111827"), 20)
            visibility = View.GONE
        }
        val root = FrameLayout(this).apply {
            addView(
                content,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                status,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = dp(48) }
            )
        }

        layer = content
        statusView = status
        rootView = root

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(root, params)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Dịch trực tiếp", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("LiveTranslate đang dịch màn hình")
            .setContentText("Bấm Dừng để tắt")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(Notification.Action.Builder(null, "Dừng", stopIntent).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        virtualDisplay?.release()
        reader?.close()
        projection?.stop()
        rootView?.let { v -> runCatching { wm.removeView(v) } }
        rootView = null
        super.onDestroy()
    }
}
