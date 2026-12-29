package com.zizhi258.novelsnap

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors

/**
 * 27 张人脸预览图的进程级内存 LRU 缓存，主页面与悬浮窗共用，打开图鉴秒出不闪屏。
 */
object BitmapCache {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val loader = Executors.newFixedThreadPool(4)

    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    @Volatile
    var cachedFaces: List<FaceItem> = emptyList()

    fun get(url: String): Bitmap? = cache.get(url)

    fun load(baseUrl: String, previewPath: String, onReady: (String, Bitmap?) -> Unit) {
        if (previewPath.isBlank() || baseUrl.isBlank()) {
            onReady(previewPath, null)
            return
        }
        val key = "$baseUrl$previewPath"
        cache.get(key)?.let {
            onReady(previewPath, it)
            return
        }
        loader.execute {
            val bmp = ApiClient.fetchPreviewBitmap(baseUrl, previewPath)
            if (bmp != null) cache.put(key, bmp)
            mainHandler.post { onReady(previewPath, bmp) }
        }
    }
}
