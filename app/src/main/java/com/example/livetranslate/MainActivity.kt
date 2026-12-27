package com.example.livetranslate

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var statusDot: View
    private lateinit var statusText: TextView

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, CaptureService::class.java)
                    .putExtra("resultCode", result.resultCode)
                    .putExtra("data", result.data)
            )
            window.decorView.postDelayed({ refreshStatus() }, 600)
        }
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { launchCapture() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    // ---------- Giao diện ----------

    private fun buildUi(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(56), dp(20), dp(32))
        }

        content.add(tv("LiveTranslate", 30f, "#111827", bold = true))
        content.add(tv("Dịch chữ trên màn hình theo thời gian thực", 15f, "#6B7280"), 4)

        // Trạng thái
        val statusCard = card()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this)
        row.addView(statusDot, LinearLayout.LayoutParams(dp(12), dp(12)))
        statusText = tv("", 16f, "#111827", bold = true).apply { setPadding(dp(10), 0, 0, 0) }
        row.addView(statusText)
        statusCard.addView(row)
        content.add(statusCard, 20)

        // Cài đặt Gemini
        val settings = card()
        settings.addView(tv("Gemini API key", 13f, "#374151", bold = true))
        apiKeyInput = input("Dán API key từ aistudio.google.com", secret = true).also {
            it.setText(prefs.getString(Prefs.KEY_API, ""))
        }
        settings.add(apiKeyInput, 8)

        settings.add(tv("Model", 13f, "#374151", bold = true), 14)
        modelInput = input(Prefs.DEFAULT_MODEL, secret = false).also {
            it.setText(Prefs.resolveModel(prefs.getString(Prefs.KEY_MODEL, null)))
        }
        settings.add(modelInput, 8)

        settings.add(button("Lưu cài đặt", primary = false) {
            saveSettings()
            toast("Đã lưu cài đặt")
        }, 14)
        content.add(settings, 16)

        // Hướng dẫn
        val steps = card()
        steps.addView(tv("Cách dùng", 13f, "#374151", bold = true))
        listOf(
            "1. Nhập API key rồi bấm Lưu cài đặt.",
            "2. Bấm Bắt đầu dịch và cho phép hiển thị trên ứng dụng khác.",
            "3. Mở app cần dịch. Bản dịch sẽ nằm đè lên chữ gốc.",
            "4. Muốn tắt, bấm Dừng hoặc bấm Dừng trên thông báo."
        ).forEach { steps.add(tv(it, 14f, "#4B5563"), 8) }
        content.add(steps, 16)

        // Nút điều khiển
        content.add(button("Bắt đầu dịch", primary = true) { onStartClicked() }, 24)
        content.add(button("Dừng", primary = false) { stopCapture() }, 10)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F3F5FA"))
            isFillViewport = true
            addView(content)
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(Color.WHITE, 18)
        setPadding(dp(18), dp(18), dp(18), dp(18))
        elevation = dp(2).toFloat()
    }

    private fun tv(text: String, size: Float, color: String, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun input(hint: String, secret: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        textSize = 15f
        inputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        }
        background = roundRect(Color.parseColor("#F1F3F8"), 12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            minHeight = dp(52)
            setTextColor(if (primary) Color.WHITE else Color.parseColor("#4F46E5"))
            background = if (primary) {
                roundRect(Color.parseColor("#4F46E5"), 14)
            } else {
                roundRect(Color.parseColor("#EEF2FF"), 14)
            }
            setOnClickListener { onClick() }
        }

    private fun LinearLayout.add(view: View, topDp: Int = 0) {
        addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(topDp) }
        )
    }

    // ---------- Logic ----------

    private fun refreshStatus() {
        val running = CaptureService.isRunning
        statusText.text = if (running) "Đang dịch màn hình" else "Chưa chạy"
        statusDot.background = dot(Color.parseColor(if (running) "#22C55E" else "#9CA3AF"))
    }

    private fun saveSettings() {
        prefs.edit()
            .putString(Prefs.KEY_API, apiKeyInput.text.toString().trim())
            .putString(
                Prefs.KEY_MODEL,
                modelInput.text.toString().trim().ifEmpty { Prefs.DEFAULT_MODEL }
            )
            .apply()
    }

    private fun onStartClicked() {
        val key = apiKeyInput.text.toString().trim()
        if (key.isEmpty()) {
            toast("Nhập Gemini API key trước")
            return
        }
        saveSettings()

        if (!Settings.canDrawOverlays(this)) {
            toast("Hãy bật quyền hiển thị trên ứng dụng khác, rồi quay lại")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        launchCapture()
    }

    private fun launchCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun stopCapture() {
        startService(
            Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)
        )
        window.decorView.postDelayed({ refreshStatus() }, 400)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
