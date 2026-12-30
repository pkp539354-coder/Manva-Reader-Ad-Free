package com.kuroshield.browser.reader

import android.content.Context
import com.kuroshield.browser.KuroApplication
import com.kuroshield.browser.data.ExtractedChapter
import com.kuroshield.browser.data.LocalStore
import com.kuroshield.browser.data.OfflineChapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.UUID

data class DownloadProgress(
    val chapterId: String,
    val title: String,
    val done: Int,
    val total: Int,
    val failed: Int,
    val finished: Boolean
)

class OfflineDownloader(
    private val context: Context,
    private val store: LocalStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rootDir = File(context.filesDir, "offline_chapters").apply { mkdirs() }
    val activeDownloads = mutableMapOf<String, DownloadProgress>()
    var onProgress: ((DownloadProgress) -> Unit)? = null

    fun downloadChapter(
        chapter: ExtractedChapter,
        onComplete: ((OfflineChapter?) -> Unit)? = null
    ): String {
        val id = UUID.randomUUID().toString()
        val chapterDir = File(rootDir, id).apply { mkdirs() }
        val total = chapter.imageUrls.size

        val offline = OfflineChapter(
            id = id,
            mangaTitle = chapter.mangaTitle.ifBlank { chapter.chapterTitle },
            chapterTitle = chapter.chapterTitle,
            sourceUrl = chapter.sourceUrl,
            prevChapterUrl = chapter.prevChapterUrl,
            nextChapterUrl = chapter.nextChapterUrl,
            coverUrl = chapter.coverUrl,
            folderPath = chapterDir.absolutePath,
            totalCount = total
        )
        store.offlineChapters.add(0, offline)
        store.saveOfflineChapters()

        val initial = DownloadProgress(id, chapter.chapterTitle, 0, total, 0, false)
        activeDownloads[id] = initial
        onProgress?.invoke(initial)

        scope.launch {
            val loader = KuroApplication.instance.imageLoader
            val sem = Semaphore(3)
            var doneCount = 0
            var failedCount = 0
            val results = chapter.imageUrls.mapIndexed { index, imgUrl ->
                async {
                    sem.withPermit {
                        val ext = when {
                            imgUrl.lowercase().contains(".png") -> "png"
                            imgUrl.lowercase().contains(".webp") -> "webp"
                            else -> "jpg"
                        }
                        val target = File(chapterDir, String.format("%04d.%s", index + 1, ext))
                        val ok = loader.downloadToFile(
                            urlStr = imgUrl,
                            target = target,
                            referer = chapter.referer,
                            cookie = chapter.cookie,
                            userAgent = chapter.userAgent
                        )
                        synchronized(this@OfflineDownloader) {
                            if (ok) doneCount++ else failedCount++
                            val p = DownloadProgress(id, chapter.chapterTitle, doneCount, total, failedCount, false)
                            activeDownloads[id] = p
                            onProgress?.invoke(p)
                        }
                        if (ok) target.absolutePath else null
                    }
                }
            }.awaitAll()

            val paths = results.filterNotNull()
            val bytes = paths.sumOf { File(it).length() }
            offline.imagePaths.clear()
            offline.imagePaths.addAll(paths)
            offline.downloadedBytes = bytes
            offline.isComplete = paths.isNotEmpty()
            store.saveOfflineChapters()

            val fin = DownloadProgress(id, chapter.chapterTitle, doneCount, total, failedCount, true)
            activeDownloads.remove(id)
            onProgress?.invoke(fin)

            launch(Dispatchers.Main) {
                onComplete?.invoke(if (offline.isComplete) offline else null)
            }
        }
        return id
    }
}
