package com.jd.hybrid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** 下载远程返回图标。失败时不回调，页面继续显示默认箭头。 */
internal object QXNavigationIcon {
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_SIDE = 1024
    private const val TIMEOUT_MS = 10_000
    private const val TOTAL_MS = 15_000L

    /** 图标最大显示 32dp，解码后保留不小于此值的边长即可。 */
    private const val TARGET_SIDE = 128
    private val cache = LruCache<String, Bitmap>(8)
    private val main = Handler(Looper.getMainLooper())

    fun cached(url: String): Bitmap? = cache.get(url)

    /** done 在主线程调用，失败时为 null。 */
    fun load(url: String, done: (Bitmap?) -> Unit) {
        thread(isDaemon = true, name = "qx-nav-icon") {
            val icon = runCatching { download(url)?.let { decode(it) } }.getOrNull()
            icon?.let { cache.put(url, it) }
            main.post { done(icon) }
        }
    }

    private fun download(url: String): ByteArray? {
        val deadline = SystemClock.elapsedRealtime() + TOTAL_MS
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Accept", "image/png,image/jpeg")
            if (conn.responseCode != 200 || conn.contentLength > MAX_BYTES) return null
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_BYTES || SystemClock.elapsedRealtime() > deadline) return null
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outMimeType !in listOf("image/png", "image/jpeg") ||
            options.outWidth !in 1..MAX_SIDE || options.outHeight !in 1..MAX_SIDE) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= TARGET_SIDE) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
