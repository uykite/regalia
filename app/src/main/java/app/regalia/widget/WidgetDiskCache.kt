package app.regalia.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.security.MessageDigest

internal object WidgetDiskCache {
    private const val DIR_NAME = "widget_cache"
    private const val CURRENT_FILE = "current_cover.png"
    private const val MAX_FILES = 24
    private const val MAX_DIM_PX = 420

    private val memory = object : LruCache<String, Bitmap>(16) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private fun cacheDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun fileNameForUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return "art_$hex.png"
    }

    private fun downscale(bitmap: Bitmap, maxDim: Int = MAX_DIM_PX): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDim && h <= maxDim) return bitmap
        val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }

    fun putBitmap(context: Context, url: String, bitmap: Bitmap, isCurrent: Boolean = false) {
        if (url.isBlank() || bitmap.isRecycled) return
        val scaled = runCatching { downscale(bitmap) }.getOrDefault(bitmap)
        memory.put(url, scaled)
        runCatching {
            val dir = cacheDir(context)
            val file = File(dir, fileNameForUrl(url))
            file.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 92, out)
            }
            file.setLastModified(System.currentTimeMillis())
            if (isCurrent) {
                val cur = File(dir, CURRENT_FILE)
                cur.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.PNG, 92, out)
                }
                cur.setLastModified(System.currentTimeMillis())
            }
            evictIfNeeded(dir)
        }
    }

    fun loadBitmap(context: Context, url: String, fallbackCurrent: Boolean = false): Bitmap? {
        if (url.isNotBlank()) {
            memory.get(url)?.takeIf { !it.isRecycled }?.let { return it }
            val file = File(cacheDir(context), fileNameForUrl(url))
            if (file.exists() && file.length() > 0L) {
                val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                if (decoded != null) {
                    file.setLastModified(System.currentTimeMillis())
                    memory.put(url, decoded)
                    return decoded
                }
            }
        }
        if (fallbackCurrent) {
            return loadCurrentFallback(context)
        }
        return null
    }

    fun loadCurrentFallback(context: Context): Bitmap? {
        memory.get(CURRENT_FILE)?.takeIf { !it.isRecycled }?.let { return it }
        val file = File(cacheDir(context), CURRENT_FILE)
        if (!file.exists() || file.length() == 0L) return null
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (decoded != null) {
            memory.put(CURRENT_FILE, decoded)
        }
        return decoded
    }

    fun clearMemory() {
        memory.evictAll()
    }

    private fun evictIfNeeded(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name != CURRENT_FILE } ?: return
        if (files.size <= MAX_FILES) return
        files.sortBy { it.lastModified() }
        val toRemove = files.size - MAX_FILES
        for (i in 0 until toRemove) {
            runCatching { files[i].delete() }
        }
    }
}
