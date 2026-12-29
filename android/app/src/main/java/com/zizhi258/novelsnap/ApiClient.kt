package com.zizhi258.novelsnap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class FaceItem(
    val file: String,
    val label: String,
    val previewUrl: String,
    val tags: String = "",
    val defaultWeight: Float = 0.7f,
)

data class HealthInfo(
    val ok: Boolean,
    val comfyReady: Boolean,
    val facesCount: Int,
    val llmEnabled: Boolean,
)

data class GeneratedImage(
    val bytes: ByteArray,
    val bitmap: Bitmap,
    val elapsed: String,
    val faceLora: String,
)

object ApiClient {

    fun checkHealth(baseUrl: String): HealthInfo {
        val conn = openConn("$baseUrl/api/health", "GET", 5000, 5000)
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RuntimeException("HTTP $code: $text")
            val json = JSONObject(text)
            return HealthInfo(
                ok = json.optBoolean("ok", false),
                comfyReady = json.optBoolean("comfyui_ready", false),
                facesCount = json.optInt("faces_count", 0),
                llmEnabled = json.optBoolean("llm_enabled", false),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun fetchFaces(baseUrl: String): List<FaceItem> {
        val conn = openConn("$baseUrl/api/faces", "GET", 5000, 8000)
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            val arr = JSONObject(text).optJSONArray("faces") ?: return emptyList()
            val list = ArrayList<FaceItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    FaceItem(
                        file = obj.optString("file", ""),
                        label = obj.optString("label", ""),
                        previewUrl = obj.optString("preview_url", ""),
                        tags = obj.optString("tags", ""),
                        defaultWeight = obj.optDouble("default_weight", 0.7).toFloat(),
                    )
                )
            }
            return list
        } finally {
            conn.disconnect()
        }
    }

    fun fetchPreviewBitmap(baseUrl: String, previewPath: String): Bitmap? {
        if (previewPath.isBlank()) return null
        val fullUrl = if (previewPath.startsWith("http")) previewPath else "$baseUrl$previewPath"
        val conn = openConn(fullUrl, "GET", 5000, 10000)
        try {
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            return null
        } finally {
            conn.disconnect()
        }
    }

    fun generate(
        baseUrl: String,
        excerpt: String,
        plan: String,
        template: String,
        faceLora: String,
        faceWeight: Float,
    ): GeneratedImage {
        val conn = openConn("$baseUrl/api/generate", "POST", 8000, 180_000)
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        try {
            val body = JSONObject().apply {
                put("text", excerpt)
                put("plan", plan)
                put("template", template)
                put("face_lora", faceLora)
                put("face_weight", faceWeight.toDouble())
                put("use_llm", true)
            }.toString().toByteArray(Charsets.UTF_8)

            BufferedOutputStream(conn.outputStream).use { it.write(body) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw RuntimeException("出图失败 ($code): $err")
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw RuntimeException("返回的图片无法解码")
            val elapsed = conn.getHeaderField("X-NovelSnap-Elapsed") ?: "?"
            val usedFace = conn.getHeaderField("X-NovelSnap-FaceLora") ?: faceLora.ifBlank { "random" }
            return GeneratedImage(bytes = bytes, bitmap = bmp, elapsed = elapsed, faceLora = usedFace)
        } finally {
            conn.disconnect()
        }
    }

    private fun openConn(url: String, method: String, connectMs: Int, readMs: Int): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        return conn
    }
}
