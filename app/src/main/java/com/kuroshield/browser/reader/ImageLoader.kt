package com.kuroshield.browser.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Fast, manga-friendly image loader with:
 * - Memory LruCache (1/6 of heap)
 * - Disk cache in cacheDir/manga_imgs
 * - Referer, Cookie, and User-Agent forwarding (essential for hotlink-protected manga CDNs!)
 * - Safe Bitmap downsampling to avoid OOM on tall Webtoon strips
 * - Direct local offline file support
 */
class ImageLoader(private val context: Context) {

    private val diskDir = File(context.cacheDir, "manga_imgs").apply { mkdirs() }
    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cacheSizeKb = maxMemoryKb / 6

    private val memCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.byteCount / 1024
    }

    suspend fun loadBitmap(
        urlOrPath: String,
        referer: String = "",
        cookie: String = "",
        userAgent: String = "",
        maxWidth: Int = 1440,
        maxHeight: Int = 4096
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (urlOrPath.isBlank()) return@withContext null

        val key = "$urlOrPath|$maxWidth"
        memCache.get(key)?.let { if (!it.isRecycled) return@withContext it }

        // On-demand local PDF page via Android PdfRenderer (zero disk extraction!)
        if (urlOrPath.startsWith("kuro-pdf://")) {
            val bmp = com.kuroshield.browser.KuroApplication.instance.localComicEngine
                .renderPdfPageByKey(urlOrPath, maxWidth, maxHeight) ?: return@withContext null
            memCache.put(key, bmp)
            return@withContext bmp
        }

        // Android SAF content:// URI (local image folder / multi-image import)
        if (urlOrPath.startsWith("content://")) {
            val bmp = decodeSampledFromUri(android.net.Uri.parse(urlOrPath), maxWidth, maxHeight)
                ?: return@withContext null
            memCache.put(key, bmp)
            return@withContext bmp
        }

        // Local file (offline chapter or extracted archive page)
        if (urlOrPath.startsWith("/") || urlOrPath.startsWith("file://")) {
            val path = urlOrPath.removePrefix("file://")
            val f = File(path)
            if (!f.exists()) return@withContext null
            val bmp = decodeSampled(f, maxWidth, maxHeight) ?: return@withContext null
            memCache.put(key, bmp)
            return@withContext bmp
        }

        // Disk cache check
        val cacheFile = File(diskDir, md5(urlOrPath))
        if (!cacheFile.exists() || cacheFile.length() < 200L) {
            val ok = downloadToFile(urlOrPath, cacheFile, referer, cookie, userAgent)
            if (!ok) return@withContext null
        }

        val bmp = decodeSampled(cacheFile, maxWidth, maxHeight)
        if (bmp != null) {
            memCache.put(key, bmp)
        }
        bmp
    }

    suspend fun prefetch(
        urlOrPath: String,
        referer: String = "",
        cookie: String = "",
        userAgent: String = ""
    ) = withContext(Dispatchers.IO) {
        if (urlOrPath.isBlank() ||
            urlOrPath.startsWith("/") ||
            urlOrPath.startsWith("file://") ||
            urlOrPath.startsWith("content://") ||
            urlOrPath.startsWith("kuro-pdf://")
        ) return@withContext
        val cacheFile = File(diskDir, md5(urlOrPath))
        if (!cacheFile.exists() || cacheFile.length() < 200L) {
            downloadToFile(urlOrPath, cacheFile, referer, cookie, userAgent)
        }
    }

    fun downloadToFile(
        urlStr: String,
        target: File,
        referer: String = "",
        cookie: String = "",
        userAgent: String = ""
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val tmp = File(target.parentFile, "${target.name}.dl")
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 25_000
                setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                if (userAgent.isNotBlank()) {
                    setRequestProperty("User-Agent", userAgent)
                } else {
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
                    )
                }
                if (referer.isNotBlank()) setRequestProperty("Referer", referer)
                if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
            }
            val code = conn.responseCode
            if (code !in 200..299) return false
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, 16 * 1024)
                }
            }
            if (tmp.length() < 200L) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun decodeSampledFromUri(uri: android.net.Uri, maxWidth: Int, maxHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > maxWidth || bounds.outHeight / sample > maxHeight) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (_: OutOfMemoryError) {
            memCache.evictAll()
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 4
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (_: Exception) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampled(file: File, maxWidth: Int, maxHeight: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > maxWidth || bounds.outHeight / sample > maxHeight) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: OutOfMemoryError) {
            memCache.evictAll()
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 4
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: Exception) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clearDiskCache() {
        memCache.evictAll()
        try {
            diskDir.listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {}
    }

    fun getDiskCacheSizeBytes(): Long =
        try { diskDir.listFiles()?.sumOf { it.length() } ?: 0L } catch (_: Exception) { 0L }

    private fun md5(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
