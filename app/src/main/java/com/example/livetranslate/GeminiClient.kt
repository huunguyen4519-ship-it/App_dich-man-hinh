package com.example.livetranslate

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Prefs {
    const val NAME = "settings"
    const val KEY_API = "api_key"
    const val KEY_MODEL = "model"
    const val DEFAULT_MODEL = "gemini-3.8-flash"

    private val LEGACY_MODELS = setOf(
        "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash", "gemini-2.0-flash-lite"
    )

    /** Trả về model hợp lệ: model trống hoặc model cũ đã ngừng hỗ trợ thì dùng mặc định. */
    fun resolveModel(saved: String?): String {
        val m = saved?.trim().orEmpty()
        return if (m.isEmpty() || m in LEGACY_MODELS) DEFAULT_MODEL else m
    }
}

/**
 * Gửi một khung hình lên Gemini để đọc chữ, dịch sang tiếng Việt
 * và lấy vị trí khung bao của từng khối chữ.
 */
object GeminiClient {

    /** box = [ymin, xmin, ymax, xmax], chuẩn hoá trong khoảng 0..1000 */
    data class Block(val text: String, val translation: String, val box: List<Int>)

    class ApiException(message: String) : Exception(message)

    private const val PROMPT = """
Đọc toàn bộ chữ trong ảnh chụp màn hình này. Với mỗi khối chữ, trả về:
- "text": nguyên văn chữ gốc
- "translation": bản dịch tiếng Việt tự nhiên
- "box": khung bao [ymin, xmin, ymax, xmax], chuẩn hoá trong khoảng 0 đến 1000, gốc ở góc trên-trái.
Bỏ qua icon và chữ quá nhỏ không đọc được. Chỉ trả về một mảng JSON, không giải thích thêm. Nếu không có chữ, trả về [].
"""

    fun translateFrame(apiKey: String, model: String, jpeg: ByteArray): List<Block> {
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(JSONObject().put("text", PROMPT))
                            .put(
                                JSONObject().put(
                                    "inline_data",
                                    JSONObject()
                                        .put("mime_type", "image/jpeg")
                                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                                )
                            )
                    )
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0)
                    .put("responseMimeType", "application/json")
            )

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 45_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw ApiException(parseError(response, code))

            val raw = JSONObject(response)
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            return parseBlocks(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseBlocks(raw: String): List<Block> {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val arr = JSONArray(cleaned)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val b = o.optJSONArray("box") ?: return@mapNotNull null
            if (b.length() < 4) return@mapNotNull null
            Block(
                text = o.optString("text"),
                translation = o.optString("translation"),
                box = List(4) { b.optInt(it) }
            )
        }
    }

    private fun parseError(body: String, code: Int): String {
        val msg = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        return "HTTP $code: ${msg ?: body.take(120)}"
    }
}
