package com.kuroshield.browser.reader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.github.junrar.Archive
import com.github.junrar.exception.UnsupportedRarV5Exception
import com.kuroshield.browser.data.ExtractedChapter
import com.kuroshield.browser.data.LocalComic
import com.kuroshield.browser.data.LocalLibraryRoot
import com.kuroshield.browser.data.LocalStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Kuro Reader-style local comic & manga engine for Android.
 * Supports:
 * - CBZ / ZIP (ZipInputStream — zero duplicate copy, natural sorted)
 * - CBR / RAR4 (junrar — clear error message for unsupported RAR5)
 * - CBT / TAR (pure-Kotlin 512-byte POSIX/USTAR header reader)
 * - EPUB (OPF manifest/spine reading order, falls back to natural sort)
 * - PDF (native Android PdfRenderer — zero copy, on-demand bitmap rendering)
 * - Image Folders (SAF DocumentFile tree URI — zero copy, natural sorted)
 * - Multiple loose images (content:// URIs)
 */
class LocalComicEngine(
    private val context: Context,
    private val store: LocalStore
) {
    private val coversDir = File(context.filesDir, "local_covers").apply { mkdirs() }
    private val extractedRoot = File(context.cacheDir, "comic_pages").apply { mkdirs() }
    private val importedDir = File(context.filesDir, "imported_comics").apply { mkdirs() }
    private val tempDir = File(context.cacheDir, "comic_tmp").apply { mkdirs() }

    private val pdfLock = Any()
    private var openPdfId: String? = null
    private var openPdfPfd: ParcelFileDescriptor? = null
    private var openPdfRenderer: PdfRenderer? = null

    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val archiveExts = setOf("cbz", "zip", "cbr", "rar", "cbt", "tar", "epub", "pdf")

    data class OpenResult(
        val comic: LocalComic? = null,
        val chapter: ExtractedChapter? = null,
        val error: String? = null
    )

    data class ScanResult(
        val addedCount: Int = 0,
        val totalSeries: Int = 0,
        val totalChapters: Int = 0,
        val error: String? = null
    )

    /**
     * Maps an entire Manga / Manhwa root folder (YACReader / Koodo Reader style) using Android SAF.
     * Persists read permission and recursively discovers archive & image-folder chapters grouped by series.
     */
    suspend fun mapLibraryFolder(treeUri: Uri): ScanResult = withContext(Dispatchers.IO) {
        try {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}

            val docTree = DocumentFile.fromTreeUri(context, treeUri)
                ?: return@withContext ScanResult(error = "Could not access selected folder")

            val rootUriStr = treeUri.toString()
            val rootName = docTree.name?.ifBlank { "Library Folder" } ?: "Library Folder"
            val existingRoot = store.localLibraryRoots.firstOrNull { it.uriString == rootUriStr }
            if (existingRoot == null) {
                store.localLibraryRoots.add(0, LocalLibraryRoot(uriString = rootUriStr, name = rootName))
                store.saveLocalLibraryRoots()
            }
            scanSingleRoot(treeUri, rootName)
        } catch (e: Exception) {
            ScanResult(error = "Library scan error: ${e.message ?: "Unknown error"}")
        }
    }

    suspend fun rescanAllLibraryFolders(): ScanResult = withContext(Dispatchers.IO) {
        if (store.localLibraryRoots.isEmpty()) {
            return@withContext ScanResult(error = "No library folders mapped yet")
        }
        var added = 0
        for (root in store.localLibraryRoots.toList()) {
            val res = scanSingleRoot(Uri.parse(root.uriString), root.name)
            added += res.addedCount
        }
        val seriesSet = store.localComics.map { it.seriesTitle.ifBlank { it.title } }.toSet()
        ScanResult(addedCount = added, totalSeries = seriesSet.size, totalChapters = store.localComics.size)
    }

    fun unmapLibraryFolder(rootUriString: String) {
        store.localLibraryRoots.removeAll { it.uriString == rootUriString }
        store.saveLocalLibraryRoots()
        // Only unmap shelf entries from that root; never deletes user files!
        store.localComics.removeAll { it.rootFolderUri == rootUriString }
        store.saveLocalComics()
    }

    fun chaptersForSeries(comic: LocalComic): List<LocalComic> {
        val key = comic.seriesTitle.trim()
        if (key.isBlank()) return listOf(comic)
        return store.localComics
            .filter { it.seriesTitle.equals(key, ignoreCase = true) && it.rootFolderUri == comic.rootFolderUri }
            .sortedWith { a, b -> NaturalOrder.compare(a.title, b.title) }
    }

    private fun scanSingleRoot(treeUri: Uri, rootName: String): ScanResult {
        val docTree = DocumentFile.fromTreeUri(context, treeUri)
            ?: return ScanResult(error = "Cannot access folder '$rootName' (permission expired?)")
        val rootUriStr = treeUri.toString()
        val existingByUri = store.localComics.associateBy { it.uriString }
        var added = 0

        fun walk(dir: DocumentFile, parentSeriesName: String, depth: Int) {
            if (depth > 6) return
            val children = try { dir.listFiles() } catch (_: Exception) { return }
            if (children.isEmpty()) return

            val curDirName = dir.name?.ifBlank { rootName } ?: rootName
            val images = mutableListOf<DocumentFile>()
            val archives = mutableListOf<DocumentFile>()
            val subDirs = mutableListOf<DocumentFile>()

            for (child in children) {
                val nm = child.name.orEmpty()
                if (nm.isBlank() || nm.startsWith(".") || nm.equals("__MACOSX", true)) continue
                if (child.isDirectory) {
                    subDirs.add(child)
                } else if (child.isFile) {
                    val ext = nm.substringAfterLast('.', "").lowercase(Locale.US)
                    when {
                        ext in imageExts -> images.add(child)
                        ext in archiveExts -> archives.add(child)
                    }
                }
            }

            // 1) Archive chapters (.cbz / .zip / .cbr / .cbt / .epub / .pdf)
            archives.sortWith { a, b -> NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty()) }
            for (arch in archives) {
                val uStr = arch.uri.toString()
                val rawName = arch.name.orEmpty()
                val chTitle = stripExtension(rawName).ifBlank { rawName }
                val existing = existingByUri[uStr]
                if (existing != null) {
                    if (existing.seriesTitle.isBlank()) existing.seriesTitle = curDirName
                    if (existing.rootFolderUri.isBlank()) existing.rootFolderUri = rootUriStr
                } else {
                    store.localComics.add(
                        LocalComic(
                            id = UUID.randomUUID().toString(),
                            title = chTitle,
                            uriString = uStr,
                            format = detectFormat(rawName, arch.type),
                            sizeBytes = arch.length().coerceAtLeast(0L),
                            isFolder = false,
                            seriesTitle = curDirName,
                            rootFolderUri = rootUriStr,
                            lastReadAt = 0L
                        )
                    )
                    added++
                }
            }

            // 2) Image-folder chapter (directory containing images directly)
            if (images.isNotEmpty()) {
                images.sortWith { a, b -> NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty()) }
                val uStr = dir.uri.toString()
                val isDirectChildOfRoot = depth == 1
                val seriesName = if (depth == 0 || isDirectChildOfRoot) curDirName else parentSeriesName
                val existing = existingByUri[uStr]
                if (existing != null) {
                    existing.imageUris.clear()
                    images.forEach { existing.imageUris.add(it.uri.toString()) }
                    existing.pageCount = images.size
                    if (existing.seriesTitle.isBlank()) existing.seriesTitle = seriesName
                    if (existing.rootFolderUri.isBlank()) existing.rootFolderUri = rootUriStr
                } else {
                    val id = UUID.randomUUID().toString()
                    val cover = saveCoverFromUri(id, images.first().uri)
                    store.localComics.add(
                        LocalComic(
                            id = id,
                            title = curDirName,
                            uriString = uStr,
                            format = "FOLDER",
                            pageCount = images.size,
                            coverPath = cover,
                            sizeBytes = images.sumOf { it.length().coerceAtLeast(0L) },
                            isFolder = true,
                            imageUris = images.map { it.uri.toString() }.toMutableList(),
                            seriesTitle = seriesName,
                            rootFolderUri = rootUriStr,
                            lastReadAt = 0L
                        )
                    )
                    added++
                }
            }

            // 3) Recurse into subfolders
            subDirs.sortWith { a, b -> NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty()) }
            for (sub in subDirs) {
                walk(sub, curDirName, depth + 1)
            }
        }

        walk(docTree, rootName, 0)
        store.saveLocalComics()
        val seriesSet = store.localComics.map { it.seriesTitle.ifBlank { it.title } }.toSet()
        return ScanResult(addedCount = added, totalSeries = seriesSet.size, totalChapters = store.localComics.size)
    }

    suspend fun importAndPrepareUri(uri: Uri, persistPermission: Boolean = true): OpenResult =
        withContext(Dispatchers.IO) {
            try {
                if (persistPermission) {
                    try {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {}
                }

                val meta = queryMeta(uri)
                val name = meta.first.ifBlank { "Local Comic" }
                val size = meta.second
                val format = detectFormat(name, context.contentResolver.getType(uri))
                val title = stripExtension(name)

                // Reuse existing entry if same URI is already in shelf
                val existing = store.localComics.firstOrNull { it.uriString == uri.toString() }
                if (existing != null) {
                    return@withContext openComic(existing, startFromBeginning = false)
                }

                val id = UUID.randomUUID().toString()
                var storedUriString = uri.toString()

                // If caller did not grant persistable access (e.g. "Open With" from Telegram/Files),
                // keep a private copy inside filesDir/imported_comics so it continues to work offline.
                val hasPersistable = context.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
                if (!hasPersistable && uri.scheme == "content") {
                    try {
                        val ext = format.lowercase(Locale.US).takeIf { it.isNotBlank() } ?: "cbz"
                        val dest = File(importedDir, "$id.$ext")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(dest).use { out -> input.copyTo(out, 32 * 1024) }
                        }
                        if (dest.exists() && dest.length() > 0L) {
                            storedUriString = Uri.fromFile(dest).toString()
                        }
                    } catch (_: Exception) {}
                }

                val comic = LocalComic(
                    id = id,
                    title = title,
                    uriString = storedUriString,
                    format = format,
                    sizeBytes = size,
                    isFolder = false
                )

                val result = openComic(comic, startFromBeginning = true, addIfValid = true)
                result
            } catch (e: Exception) {
                OpenResult(error = "Could not open file: ${e.message ?: "Unknown error"}")
            }
        }

    suspend fun importFolder(treeUri: Uri): OpenResult = withContext(Dispatchers.IO) {
        try {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}

            val docTree = DocumentFile.fromTreeUri(context, treeUri)
                ?: return@withContext OpenResult(error = "Could not access selected folder")

            val images = mutableListOf<DocumentFile>()
            collectImagesRecursive(docTree, images, depth = 0)
            if (images.isEmpty()) {
                return@withContext OpenResult(error = "No images found in this folder")
            }

            images.sortWith { a, b ->
                NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty())
            }

            val existing = store.localComics.firstOrNull { it.uriString == treeUri.toString() }
            if (existing != null) {
                existing.imageUris.clear()
                images.forEach { existing.imageUris.add(it.uri.toString()) }
                existing.pageCount = images.size
                existing.lastReadAt = System.currentTimeMillis()
                store.saveLocalComics()
                return@withContext openComic(existing, startFromBeginning = false)
            }

            val id = UUID.randomUUID().toString()
            val coverPath = saveCoverFromUri(id, images.first().uri)
            val totalBytes = images.sumOf { it.length().coerceAtLeast(0L) }
            val comic = LocalComic(
                id = id,
                title = docTree.name?.ifBlank { "Image Folder" } ?: "Image Folder",
                uriString = treeUri.toString(),
                format = "FOLDER",
                pageCount = images.size,
                coverPath = coverPath,
                sizeBytes = totalBytes,
                isFolder = true,
                imageUris = images.map { it.uri.toString() }.toMutableList()
            )
            store.localComics.add(0, comic)
            store.saveLocalComics()
            openComic(comic, startFromBeginning = true)
        } catch (e: Exception) {
            OpenResult(error = "Folder error: ${e.message ?: "Unknown error"}")
        }
    }

    suspend fun importMultipleImages(uris: List<Uri>): OpenResult = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext OpenResult(error = "No images selected")
        try {
            val entries = uris.map { u ->
                try {
                    context.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                val meta = queryMeta(u)
                Triple(u, meta.first, meta.second)
            }.sortedWith { a, b -> NaturalOrder.compare(a.second, b.second) }

            val id = UUID.randomUUID().toString()
            val firstUri = entries.first().first
            val title = stripExtension(entries.first().second.ifBlank { "Local Images" })
            val coverPath = saveCoverFromUri(id, firstUri)
            val comic = LocalComic(
                id = id,
                title = if (entries.size > 1) "$title (+${entries.size - 1})" else title,
                uriString = firstUri.toString(),
                format = "IMAGES",
                pageCount = entries.size,
                coverPath = coverPath,
                sizeBytes = entries.sumOf { it.third },
                isFolder = false,
                imageUris = entries.map { it.first.toString() }.toMutableList()
            )
            store.localComics.add(0, comic)
            store.saveLocalComics()
            openComic(comic, startFromBeginning = true)
        } catch (e: Exception) {
            OpenResult(error = "Image import error: ${e.message ?: "Unknown error"}")
        }
    }

    suspend fun openComic(
        comic: LocalComic,
        startFromBeginning: Boolean = false,
        addIfValid: Boolean = false
    ): OpenResult = withContext(Dispatchers.IO) {
        try {
            val uri = Uri.parse(comic.uriString)
            val startPage = if (startFromBeginning) 0 else comic.lastPageIndex

            val pages: List<String> = when (comic.format.uppercase(Locale.US)) {
                "FOLDER", "IMAGES" -> {
                    val uris = comic.imageUris.toList()
                    if (uris.isEmpty()) return@withContext OpenResult(error = "No images found (folder may have moved)")
                    uris
                }
                "PDF" -> {
                    val count = getPdfPageCount(comic.id, uri)
                        ?: return@withContext OpenResult(error = "Could not open PDF (file may be password-protected or moved)")
                    if (count <= 0) return@withContext OpenResult(error = "PDF has no pages")
                    if (comic.coverPath.isBlank()) {
                        renderPdfPage(comic.id, uri, 0, maxWidth = 420, maxHeight = 640)?.let { bmp ->
                            val path = saveCoverBitmap(comic.id, bmp)
                            bmp.recycle()
                            comic.coverPath = path
                        }
                    }
                    (0 until count).map { "kuro-pdf://${comic.id}/$it" }
                }
                "CBZ", "ZIP" -> extractZipPages(comic, uri, isEpub = false)
                "EPUB" -> extractZipPages(comic, uri, isEpub = true)
                "CBT", "TAR" -> extractTarPages(comic, uri)
                "CBR", "RAR" -> {
                    val extracted = extractRarPages(comic, uri)
                    extracted.first?.let { return@withContext OpenResult(error = it) }
                    extracted.second
                }
                else -> extractZipPages(comic, uri, isEpub = false)
            }

            if (pages.isEmpty()) {
                return@withContext OpenResult(error = "No comic page images found inside this ${comic.format} file")
            }

            comic.pageCount = pages.size
            comic.lastReadAt = System.currentTimeMillis()
            if (comic.coverPath.isBlank() && pages.first().startsWith("/")) {
                comic.coverPath = saveCoverFromFile(comic.id, File(pages.first()))
            }

            if (addIfValid && store.localComics.none { it.id == comic.id }) {
                store.localComics.add(0, comic)
            }
            store.saveLocalComics()
            pruneCacheIfNeeded(keepComicId = comic.id)

            val siblings = chaptersForSeries(comic)
            val sibIdx = siblings.indexOfFirst { it.id == comic.id }
            val prevId = if (sibIdx > 0) siblings[sibIdx - 1].id else null
            val nextId = if (sibIdx in 0 until siblings.lastIndex) siblings[sibIdx + 1].id else null

            val chapter = ExtractedChapter(
                sourceUrl = comic.uriString,
                chapterTitle = if (siblings.size > 1 && sibIdx >= 0) "${comic.title} (${sibIdx + 1}/${siblings.size})" else "${comic.format} • ${pages.size} pages",
                mangaTitle = comic.seriesTitle.ifBlank { comic.title },
                coverUrl = comic.coverPath,
                imageUrls = pages,
                isOffline = true,
                localComicId = comic.id,
                prevLocalComicId = prevId,
                nextLocalComicId = nextId,
                startPageIndex = startPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
            )
            OpenResult(comic = comic, chapter = chapter)
        } catch (e: Exception) {
            OpenResult(error = "Failed to read ${comic.format}: ${e.message ?: "Unknown error"}")
        }
    }

    fun deleteComic(comic: LocalComic) {
        store.localComics.removeAll { it.id == comic.id }
        store.saveLocalComics()
        try {
            if (comic.coverPath.isNotBlank()) File(comic.coverPath).delete()
            File(extractedRoot, comic.id).deleteRecursively()
            if (comic.uriString.startsWith("file://")) {
                val f = File(Uri.parse(comic.uriString).path.orEmpty())
                if (f.parentFile == importedDir) f.delete()
            }
        } catch (_: Exception) {}
        synchronized(pdfLock) {
            if (openPdfId == comic.id) closePdfLocked()
        }
    }

    fun renderPdfPageByKey(key: String, maxWidth: Int, maxHeight: Int): Bitmap? {
        // key format: kuro-pdf://<comicId>/<pageIndex>
        val clean = key.removePrefix("kuro-pdf://")
        val slash = clean.indexOf('/')
        if (slash <= 0) return null
        val comicId = clean.substring(0, slash)
        val pageIdx = clean.substring(slash + 1).toIntOrNull() ?: return null
        val comic = store.localComics.firstOrNull { it.id == comicId } ?: return null
        return renderPdfPage(comicId, Uri.parse(comic.uriString), pageIdx, maxWidth, maxHeight)
    }

    private fun getPdfPageCount(comicId: String, uri: Uri): Int? {
        synchronized(pdfLock) {
            return try {
                ensurePdfOpenLocked(comicId, uri)
                openPdfRenderer?.pageCount
            } catch (_: Exception) {
                closePdfLocked()
                null
            }
        }
    }

    private fun renderPdfPage(
        comicId: String,
        uri: Uri,
        pageIndex: Int,
        maxWidth: Int,
        maxHeight: Int
    ): Bitmap? {
        synchronized(pdfLock) {
            return try {
                ensurePdfOpenLocked(comicId, uri)
                val renderer = openPdfRenderer ?: return null
                if (pageIndex !in 0 until renderer.pageCount) return null
                renderer.openPage(pageIndex).use { page ->
                    val scaleW = maxWidth.toFloat() / page.width.coerceAtLeast(1)
                    val scaleH = maxHeight.toFloat() / page.height.coerceAtLeast(1)
                    val scale = minOf(scaleW, scaleH, 2.5f).coerceAtLeast(0.4f)
                    val outW = (page.width * scale).toInt().coerceIn(64, maxWidth.coerceAtLeast(1440))
                    val outH = (page.height * scale).toInt().coerceIn(64, maxHeight.coerceAtLeast(2800))
                    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun ensurePdfOpenLocked(comicId: String, uri: Uri) {
        if (openPdfId == comicId && openPdfRenderer != null) return
        closePdfLocked()
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return
        openPdfPfd = pfd
        openPdfRenderer = PdfRenderer(pfd)
        openPdfId = comicId
    }

    private fun closePdfLocked() {
        try { openPdfRenderer?.close() } catch (_: Exception) {}
        try { openPdfPfd?.close() } catch (_: Exception) {}
        openPdfRenderer = null
        openPdfPfd = null
        openPdfId = null
    }

    private fun extractZipPages(comic: LocalComic, uri: Uri, isEpub: Boolean): List<String> {
        val outDir = File(extractedRoot, comic.id)
        val existing = listSortedImageFiles(outDir)
        if (existing.isNotEmpty()) {
            return existing.map { it.absolutePath }
        }
        outDir.mkdirs()

        val opfTexts = mutableListOf<Pair<String, String>>()
        val entryPaths = mutableListOf<String>()

        openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered(32 * 1024)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("__MACOSX/") && !name.substringAfterLast('/').startsWith(".")) {
                        val lower = name.lowercase(Locale.US)
                        if (isEpub && lower.endsWith(".opf")) {
                            val bytes = readLimited(zis, 1024 * 1024)
                            opfTexts.add(name to bytes.toString(Charsets.UTF_8))
                        } else if (isImageName(lower)) {
                            val safeName = sanitizeEntryPath(name)
                            val target = File(outDir, safeName)
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out -> zis.copyTo(out, 16 * 1024) }
                            if (target.length() > 100L) {
                                entryPaths.add(name)
                            } else {
                                target.delete()
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        if (isEpub && opfTexts.isNotEmpty()) {
            val ordered = orderEpubImagesFromOpf(opfTexts.first().second, entryPaths)
            if (ordered.isNotEmpty()) {
                return ordered.mapNotNull { orig ->
                    val f = File(outDir, sanitizeEntryPath(orig))
                    if (f.exists()) f.absolutePath else null
                }
            }
        }

        return listSortedImageFiles(outDir).map { it.absolutePath }
    }

    private fun extractTarPages(comic: LocalComic, uri: Uri): List<String> {
        val outDir = File(extractedRoot, comic.id)
        val existing = listSortedImageFiles(outDir)
        if (existing.isNotEmpty()) return existing.map { it.absolutePath }
        outDir.mkdirs()

        openInputStream(uri)?.use { raw ->
            val input = raw.buffered(32 * 1024)
            val header = ByteArray(512)
            while (true) {
                val read = readFully(input, header)
                if (read < 512) break
                if (header.all { it == 0.toByte() }) break
                val name = parseTarString(header, 0, 100)
                val sizeStr = parseTarString(header, 124, 12).trim()
                val size = sizeStr.toLongOrNull(8) ?: 0L
                val typeFlag = header[156].toInt().toChar()
                val isRegular = typeFlag == '0' || typeFlag == '\u0000'
                val save = isRegular && size > 100L && isImageName(name) &&
                    !name.contains("__MACOSX/") && !name.substringAfterLast('/').startsWith(".")

                if (save) {
                    val target = File(outDir, sanitizeEntryPath(name))
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out -> copyExact(input, out, size) }
                } else {
                    skipExact(input, size)
                }
                val rem = size % 512L
                if (rem != 0L) skipExact(input, 512L - rem)
            }
        }

        return listSortedImageFiles(outDir).map { it.absolutePath }
    }

    private fun extractRarPages(comic: LocalComic, uri: Uri): Pair<String?, List<String>> {
        val outDir = File(extractedRoot, comic.id)
        val existing = listSortedImageFiles(outDir)
        if (existing.isNotEmpty()) return null to existing.map { it.absolutePath }
        outDir.mkdirs()

        val tempRar = File(tempDir, "${comic.id}.cbr")
        return try {
            openInputStream(uri)?.use { input ->
                FileOutputStream(tempRar).use { out -> input.copyTo(out, 32 * 1024) }
            } ?: return "Could not open CBR stream" to emptyList()

            Archive(tempRar).use { archive ->
                var fh = archive.nextFileHeader()
                while (fh != null) {
                    if (!fh.isDirectory) {
                        val name = fh.fileName.replace('\\', '/')
                        if (isImageName(name) && !name.contains("__MACOSX/") && !name.substringAfterLast('/').startsWith(".")) {
                            val target = File(outDir, sanitizeEntryPath(name))
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out -> archive.extractFile(fh, out) }
                            if (target.length() <= 100L) target.delete()
                        }
                    }
                    fh = archive.nextFileHeader()
                }
            }
            null to listSortedImageFiles(outDir).map { it.absolutePath }
        } catch (_: UnsupportedRarV5Exception) {
            outDir.deleteRecursively()
            "This CBR uses RAR5 compression. Please convert/rename to CBZ (ZIP) to read on Android." to emptyList()
        } catch (e: Exception) {
            "CBR error: ${e.message ?: "Unsupported or damaged archive"}" to emptyList()
        } finally {
            tempRar.delete()
        }
    }

    private fun orderEpubImagesFromOpf(opfXml: String, availablePaths: List<String>): List<String> {
        val hrefs = Regex("""href\s*=\s*["']([^"']+\.(?:jpe?g|png|webp|gif|bmp))["']""", RegexOption.IGNORE_CASE)
            .findAll(opfXml)
            .map { it.groupValues[1].substringAfterLast('/').lowercase(Locale.US) }
            .distinct()
            .toList()
        if (hrefs.isEmpty()) return emptyList()
        val byName = availablePaths.associateBy { it.substringAfterLast('/').lowercase(Locale.US) }
        return hrefs.mapNotNull { byName[it] }
    }

    private fun collectImagesRecursive(dir: DocumentFile, out: MutableList<DocumentFile>, depth: Int) {
        if (depth > 4) return
        val children = dir.listFiles().sortedWith { a, b ->
            NaturalOrder.compare(a.name.orEmpty(), b.name.orEmpty())
        }
        for (child in children) {
            if (child.isDirectory) {
                collectImagesRecursive(child, out, depth + 1)
            } else if (child.isFile && isImageName(child.name.orEmpty())) {
                out.add(child)
            }
        }
    }

    private fun listSortedImageFiles(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile && isImageName(it.name) && it.length() > 100L }
            .toList()
            .sortedWith { a, b ->
                val relA = a.relativeTo(dir).path
                val relB = b.relativeTo(dir).path
                NaturalOrder.compare(relA, relB)
            }
    }

    private fun saveCoverFromUri(id: String, uri: Uri): String {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 400 || bounds.outHeight / sample > 600) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return ""
            val path = saveCoverBitmap(id, bmp)
            bmp.recycle()
            path
        } catch (_: Exception) {
            ""
        }
    }

    private fun saveCoverFromFile(id: String, file: File): String {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 400 || bounds.outHeight / sample > 600) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return ""
            val path = saveCoverBitmap(id, bmp)
            bmp.recycle()
            path
        } catch (_: Exception) {
            ""
        }
    }

    private fun saveCoverBitmap(id: String, bmp: Bitmap): String {
        val out = File(coversDir, "$id.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        return out.absolutePath
    }

    private fun pruneCacheIfNeeded(keepComicId: String) {
        try {
            val maxBytes = 450L * 1024L * 1024L
            val folders = extractedRoot.listFiles()?.filter { it.isDirectory } ?: return
            var total = folders.sumOf { f -> f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
            if (total <= maxBytes) return
            folders.sortedBy { it.lastModified() }.forEach { folder ->
                if (total <= maxBytes || folder.name == keepComicId) return@forEach
                val sz = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (folder.deleteRecursively()) total -= sz
            }
        } catch (_: Exception) {}
    }

    private fun openInputStream(uri: Uri): InputStream? {
        return if (uri.scheme == "file") {
            val f = File(uri.path.orEmpty())
            if (f.exists()) f.inputStream() else null
        } else {
            context.contentResolver.openInputStream(uri)
        }
    }

    private fun queryMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        var size = 0L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {}
        return name to size
    }

    private fun detectFormat(name: String, mime: String?): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "cbz" -> "CBZ"
            "zip" -> "ZIP"
            "cbr" -> "CBR"
            "rar" -> "CBR"
            "cbt" -> "CBT"
            "tar" -> "CBT"
            "epub" -> "EPUB"
            "pdf" -> "PDF"
            else -> when {
                mime?.contains("pdf", true) == true -> "PDF"
                mime?.contains("epub", true) == true -> "EPUB"
                mime?.contains("cbr", true) == true || mime?.contains("rar", true) == true -> "CBR"
                mime?.contains("cbt", true) == true || mime?.contains("tar", true) == true -> "CBT"
                else -> "CBZ"
            }
        }
    }

    private fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    private fun isImageName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in imageExts
    }

    private fun sanitizeEntryPath(name: String): String {
        val parts = name.replace('\\', '/').split('/')
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .map { it.replace(Regex("[^a-zA-Z0-9._-]"), "_") }
        return if (parts.isEmpty()) "${System.nanoTime()}.img" else parts.joinToString("/")
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) return off
            off += n
        }
        return off
    }

    private fun parseTarString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        while (end < offset + len && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.US_ASCII)
    }

    private fun copyExact(input: InputStream, out: FileOutputStream, size: Long) {
        val buf = ByteArray(16 * 1024)
        var rem = size
        while (rem > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            rem -= n
        }
    }

    private fun skipExact(input: InputStream, size: Long) {
        var rem = size
        val buf = ByteArray(8 * 1024)
        while (rem > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) break
            rem -= n
        }
    }

    /** Natural alphanumeric sort: "page_2.jpg" comes before "page_10.jpg". */
    object NaturalOrder : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            val la = a.lowercase(Locale.US)
            val lb = b.lowercase(Locale.US)
            var ia = 0
            var ib = 0
            while (ia < la.length && ib < lb.length) {
                val ca = la[ia]
                val cb = lb[ib]
                if (ca.isDigit() && cb.isDigit()) {
                    var ea = ia
                    while (ea < la.length && la[ea].isDigit()) ea++
                    var eb = ib
                    while (eb < lb.length && lb[eb].isDigit()) eb++
                    val na = la.substring(ia, ea).trimStart('0').ifEmpty { "0" }
                    val nb = lb.substring(ib, eb).trimStart('0').ifEmpty { "0" }
                    if (na.length != nb.length) return na.length.compareTo(nb.length)
                    val cmp = na.compareTo(nb)
                    if (cmp != 0) return cmp
                    ia = ea
                    ib = eb
                } else {
                    if (ca != cb) return ca.compareTo(cb)
                    ia++
                    ib++
                }
            }
            return la.length.compareTo(lb.length)
        }
    }
}
