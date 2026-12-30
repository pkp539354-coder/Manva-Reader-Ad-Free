package com.kuroshield.browser.reader

import com.kuroshield.browser.data.ExtractedChapter

/**
 * In-memory handoff for opening extracted manga chapters instantaneously in MangaReaderActivity.
 */
object ReaderSession {
    var currentChapter: ExtractedChapter? = null
    var onNavigateInBrowser: ((url: String) -> Unit)? = null
}
