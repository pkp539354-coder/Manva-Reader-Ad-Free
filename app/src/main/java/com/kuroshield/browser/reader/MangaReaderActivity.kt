package com.kuroshield.browser.reader

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.kuroshield.browser.KuroApplication
import com.kuroshield.browser.R
import com.kuroshield.browser.adblock.WebScripts
import com.kuroshield.browser.browser.BrowserTabManager
import com.kuroshield.browser.data.ExtractedChapter
import com.kuroshield.browser.data.ReaderBgTheme
import com.kuroshield.browser.data.ReaderMode
import com.kuroshield.browser.databinding.ActivityMangaReaderBinding
import kotlinx.coroutines.launch
import org.json.JSONObject

class MangaReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMangaReaderBinding
    private val app by lazy { KuroApplication.instance }
    private val store by lazy { app.store }
    private val imageLoader by lazy { app.imageLoader }

    private var chapter: ExtractedChapter? = null
    private var currentMode: ReaderMode = ReaderMode.WEBTOON
    private var currentPage: Int = 0
    private var hudVisible: Boolean = true
    private var isAutoScrolling: Boolean = false
    private var hiddenWebView: WebView? = null
    private var autoScrollPixelAccum = 0f
    private var lastAutoScrollFrameMs = 0L
    private var threeFingerActive = false
    private var threeFingerTriggered = false
    private var threeFingerDownTime = 0L
    private var threeFingerStartX = 0f
    private var threeFingerStartY = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!isAutoScrolling) return
            val speed = store.settings.autoScrollSpeedFloat.coerceIn(0.4f, 10.0f)
            if (currentMode == ReaderMode.WEBTOON) {
                val now = android.os.SystemClock.uptimeMillis()
                val dtSec = if (lastAutoScrollFrameMs == 0L) 0.016f else ((now - lastAutoScrollFrameMs) / 1000f).coerceIn(0.008f, 0.08f)
                lastAutoScrollFrameMs = now
                val pxPerSec = speed * 44f * resources.displayMetrics.density
                autoScrollPixelAccum += pxPerSec * dtSec
                val wholePx = autoScrollPixelAccum.toInt()
                if (wholePx >= 1) {
                    autoScrollPixelAccum -= wholePx
                    binding.rvWebtoon.scrollBy(0, wholePx)
                }
                if (!binding.rvWebtoon.canScrollVertically(1)) {
                    stopAutoScroll()
                } else {
                    binding.rvWebtoon.postOnAnimation(this)
                }
            } else {
                // In paged mode, auto-advance every few seconds
                val delay = (12_000L / speed).toLong().coerceIn(2000L, 18_000L)
                val total = chapter?.imageUrls?.size ?: 0
                if (currentPage + 1 < total) {
                    jumpToPage(currentPage + 1)
                    handler.postDelayed(this, delay)
                } else {
                    stopAutoScroll()
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (store.settings.tripleFingerAutoScroll) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    threeFingerActive = false
                    threeFingerTriggered = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (ev.pointerCount == 3 && !threeFingerTriggered) {
                        threeFingerActive = true
                        threeFingerDownTime = ev.eventTime
                        threeFingerStartX = ev.getX(0)
                        threeFingerStartY = ev.getY(0)
                    } else if (ev.pointerCount > 3) {
                        threeFingerActive = false
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (threeFingerActive) {
                        val dx = kotlin.math.abs(ev.getX(0) - threeFingerStartX)
                        val dy = kotlin.math.abs(ev.getY(0) - threeFingerStartY)
                        if (dx > 55f || dy > 55f) threeFingerActive = false
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (threeFingerActive && !threeFingerTriggered && ev.pointerCount == 3 && (ev.eventTime - threeFingerDownTime) <= 550L) {
                        threeFingerTriggered = true
                        threeFingerActive = false
                        binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        if (isAutoScrolling) {
                            stopAutoScroll()
                            Toast.makeText(this, "Auto-scroll OFF", Toast.LENGTH_SHORT).show()
                        } else {
                            startAutoScroll()
                            Toast.makeText(this, String.format(java.util.Locale.US, "Auto-scroll ON • %.1fx", store.settings.autoScrollSpeedFloat), Toast.LENGTH_SHORT).show()
                        }
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (threeFingerTriggered) {
                        threeFingerTriggered = false
                        threeFingerActive = false
                        return true
                    }
                    threeFingerActive = false
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private lateinit var webtoonAdapter: WebtoonAdapter
    private lateinit var pagedAdapter: PagedAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMangaReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val initial = ReaderSession.currentChapter
        if (initial == null || initial.imageUrls.isEmpty()) {
            Toast.makeText(this, "No manga pages found to display", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        currentMode = store.settings.defaultReaderMode
        enterImmersiveMode()
        applyReaderVisualPrefs()
        setupViews()
        loadChapter(initial)
    }

    private fun enterImmersiveMode() {
        if (store.settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                )
        }
    }

    private fun applyReaderVisualPrefs() {
        binding.readerRoot.setBackgroundColor(store.settings.readerBgTheme.colorHex)
        binding.readerDimmerOverlay.alpha = store.settings.dimmerAlpha.coerceIn(0f, 0.75f)
        binding.readerWarmthOverlay.alpha = store.settings.warmthAlpha.coerceIn(0f, 0.45f)
        if (store.settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun setupViews() {
        webtoonAdapter = WebtoonAdapter()
        val lm = LinearLayoutManager(this)
        binding.rvWebtoon.layoutManager = lm
        binding.rvWebtoon.adapter = webtoonAdapter
        binding.rvWebtoon.setItemViewCacheSize(6)
        binding.rvWebtoon.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val pos = lm.findFirstVisibleItemPosition()
                if (pos >= 0 && pos != currentPage) {
                    onPageChanged(pos)
                }
            }
        })

        pagedAdapter = PagedAdapter()
        binding.vpPaged.adapter = pagedAdapter
        binding.vpPaged.offscreenPageLimit = 2
        binding.vpPaged.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                onPageChanged(position)
            }
        })

        binding.btnReaderBack.setOnClickListener { finish() }

        binding.btnReaderDownload.setOnClickListener {
            val ch = chapter ?: return@setOnClickListener
            if (ch.isOffline) {
                Toast.makeText(this, "Already saved offline!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "Saving ${ch.imageUrls.size} pages offline...", Toast.LENGTH_SHORT).show()
            app.offlineDownloader.downloadChapter(ch) { saved ->
                runOnUiThread {
                    if (saved != null) {
                        Toast.makeText(this, "Saved offline: ${saved.chapterTitle}", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Some pages failed to save offline", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        binding.btnReaderBookmark.setOnClickListener {
            val ch = chapter ?: return@setOnClickListener
            if (!ch.localComicId.isNullOrBlank()) {
                Toast.makeText(this, "Progress saved in Local Reader shelf!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            store.upsertMangaProgress(
                url = ch.sourceUrl,
                title = ch.mangaTitle,
                chapterTitle = ch.chapterTitle,
                coverUrl = ch.coverUrl,
                pageIndex = currentPage,
                totalPages = ch.imageUrls.size
            )
            binding.btnReaderBookmark.setImageResource(R.drawable.ic_bookmark)
            Toast.makeText(this, "Saved to Manga Library!", Toast.LENGTH_SHORT).show()
        }

        binding.btnReaderSettings.setOnClickListener { showReaderSettingsSheet() }

        binding.btnToggleMode.setOnClickListener {
            currentMode = when (currentMode) {
                ReaderMode.WEBTOON -> ReaderMode.MANGA_RTL
                ReaderMode.MANGA_RTL -> ReaderMode.COMIC_LTR
                ReaderMode.COMIC_LTR -> ReaderMode.WEBTOON
            }
            store.settings.defaultReaderMode = currentMode
            store.saveSettings()
            applyMode()
            Toast.makeText(this, currentMode.label, Toast.LENGTH_SHORT).show()
        }

        binding.btnReaderAutoScroll.setOnClickListener {
            if (isAutoScrolling) stopAutoScroll() else startAutoScroll()
        }

        binding.btnReaderScrollPause.setOnClickListener {
            stopAutoScroll()
        }
        binding.btnReaderScrollStop.setOnClickListener {
            stopAutoScroll()
        }

        binding.btnPrevChapter.setOnClickListener {
            val prevLocalId = chapter?.prevLocalComicId
            if (!prevLocalId.isNullOrBlank()) {
                loadLocalChapterById(prevLocalId)
                return@setOnClickListener
            }
            val url = chapter?.prevChapterUrl.orEmpty()
            if (url.isBlank()) {
                Toast.makeText(this, "No previous chapter available", Toast.LENGTH_SHORT).show()
            } else {
                loadRemoteChapterUrl(url)
            }
        }

        binding.btnNextChapter.setOnClickListener {
            val nextLocalId = chapter?.nextLocalComicId
            if (!nextLocalId.isNullOrBlank()) {
                loadLocalChapterById(nextLocalId)
                return@setOnClickListener
            }
            val url = chapter?.nextChapterUrl.orEmpty()
            if (url.isBlank()) {
                Toast.makeText(this, "No next chapter available", Toast.LENGTH_SHORT).show()
            } else {
                loadRemoteChapterUrl(url)
            }
        }

        binding.pageSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.tvPageCurrent.text = (progress + 1).toString()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.let { jumpToPage(it.progress) }
            }
        })
    }

    private fun loadLocalChapterById(comicId: String) {
        val target = store.localComics.firstOrNull { it.id == comicId } ?: run {
            Toast.makeText(this, "Chapter not found — rescan folder", Toast.LENGTH_SHORT).show()
            return
        }
        stopAutoScroll()
        onPageChanged(currentPage)
        binding.readerLoading.visibility = View.VISIBLE
        binding.tvReaderLoading.text = "Loading ${target.title}..."
        lifecycleScope.launch {
            val res = app.localComicEngine.openComic(target, startFromBeginning = true)
            binding.readerLoading.visibility = View.GONE
            if (res.chapter != null) {
                ReaderSession.currentChapter = res.chapter
                loadChapter(res.chapter)
            } else {
                Toast.makeText(this@MangaReaderActivity, res.error ?: "Could not open chapter", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun loadChapter(newChapter: ExtractedChapter) {
        chapter = newChapter
        currentPage = newChapter.startPageIndex.coerceIn(0, (newChapter.imageUrls.size - 1).coerceAtLeast(0))

        binding.tvReaderMangaTitle.text = newChapter.mangaTitle.ifBlank { "Manga Reader" }
        binding.tvReaderChapterTitle.text = newChapter.chapterTitle
        val hasPrev = newChapter.prevChapterUrl.isNotBlank() || !newChapter.prevLocalComicId.isNullOrBlank()
        val hasNext = newChapter.nextChapterUrl.isNotBlank() || !newChapter.nextLocalComicId.isNullOrBlank()
        binding.btnPrevChapter.alpha = if (hasPrev) 1f else 0.4f
        binding.btnNextChapter.alpha = if (hasNext) 1f else 0.4f

        val isInLib = store.library.any { it.lastReadUrl == newChapter.sourceUrl || it.sourceUrl == newChapter.sourceUrl }
        binding.btnReaderBookmark.setImageResource(if (isInLib) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline)

        binding.pageSeekBar.max = (newChapter.imageUrls.size - 1).coerceAtLeast(0)
        binding.tvPageTotal.text = newChapter.imageUrls.size.toString()

        webtoonAdapter.submit(newChapter)
        pagedAdapter.submit(newChapter)
        applyMode()
        updateProgressUi()
        prefetchAround(currentPage)

        // Automatically record/update progress in library if series already tracked
        if (isInLib) {
            store.upsertMangaProgress(
                url = newChapter.sourceUrl,
                title = newChapter.mangaTitle,
                chapterTitle = newChapter.chapterTitle,
                coverUrl = newChapter.coverUrl,
                pageIndex = currentPage,
                totalPages = newChapter.imageUrls.size
            )
        }
    }

    private fun applyMode() {
        binding.tvModeBadge.text = when (currentMode) {
            ReaderMode.WEBTOON -> "Webtoon"
            ReaderMode.MANGA_RTL -> "Manga RTL"
            ReaderMode.COMIC_LTR -> "Comic LTR"
        }
        if (currentMode == ReaderMode.WEBTOON) {
            binding.rvWebtoon.visibility = View.VISIBLE
            binding.vpPaged.visibility = View.GONE
            binding.rvWebtoon.scrollToPosition(currentPage)
        } else {
            binding.rvWebtoon.visibility = View.GONE
            binding.vpPaged.visibility = View.VISIBLE
            binding.vpPaged.layoutDirection =
                if (currentMode == ReaderMode.MANGA_RTL) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            binding.vpPaged.setCurrentItem(currentPage, false)
        }
    }

    private fun jumpToPage(index: Int) {
        val total = chapter?.imageUrls?.size ?: return
        val clamped = index.coerceIn(0, (total - 1).coerceAtLeast(0))
        currentPage = clamped
        if (currentMode == ReaderMode.WEBTOON) {
            binding.rvWebtoon.scrollToPosition(clamped)
        } else {
            binding.vpPaged.setCurrentItem(clamped, false)
        }
        updateProgressUi()
        prefetchAround(clamped)
    }

    private fun onPageChanged(index: Int) {
        currentPage = index
        updateProgressUi()
        prefetchAround(index)

        // Save exact page locally for tracked manga OR local comic files
        val ch = chapter ?: return
        if (!ch.localComicId.isNullOrBlank()) {
            val lc = store.localComics.firstOrNull { it.id == ch.localComicId }
            if (lc != null) {
                lc.lastPageIndex = index
                lc.pageCount = ch.imageUrls.size
                lc.lastReadAt = System.currentTimeMillis()
                store.saveLocalComics()
            }
            return
        }
        val tracked = store.library.firstOrNull { it.lastReadUrl == ch.sourceUrl || it.sourceUrl == ch.sourceUrl }
        if (tracked != null) {
            tracked.lastPageIndex = index
            tracked.totalPages = ch.imageUrls.size
            tracked.lastReadTime = System.currentTimeMillis()
            store.saveLibrary()
        }
    }

    private fun updateProgressUi() {
        val total = chapter?.imageUrls?.size ?: 1
        val cur = (currentPage + 1).coerceAtMost(total)
        binding.tvPageCurrent.text = cur.toString()
        binding.pageSeekBar.progress = currentPage
        binding.tvCornerProgress.text = "$cur / $total"
    }

    private fun prefetchAround(index: Int) {
        val ch = chapter ?: return
        if (ch.isOffline) return
        val end = (index + 4).coerceAtMost(ch.imageUrls.lastIndex)
        for (i in (index + 1)..end) {
            val url = ch.imageUrls[i]
            lifecycleScope.launch {
                imageLoader.prefetch(url, ch.referer, ch.cookie, ch.userAgent)
            }
        }
    }

    private fun handleTap(xFraction: Float) {
        if (store.settings.tapZonesEnabled && currentMode != ReaderMode.WEBTOON) {
            val total = chapter?.imageUrls?.size ?: 1
            val isRtl = currentMode == ReaderMode.MANGA_RTL
            when {
                xFraction < 0.28f -> {
                    val target = if (isRtl) currentPage + 1 else currentPage - 1
                    if (target in 0 until total) jumpToPage(target)
                }
                xFraction > 0.72f -> {
                    val target = if (isRtl) currentPage - 1 else currentPage + 1
                    if (target in 0 until total) jumpToPage(target)
                }
                else -> toggleHud()
            }
        } else {
            toggleHud()
        }
    }

    private fun toggleHud() {
        hudVisible = !hudVisible
        val vis = if (hudVisible) View.VISIBLE else View.GONE
        binding.topHud.visibility = vis
        binding.bottomHud.visibility = vis
    }

    private fun startAutoScroll() {
        isAutoScrolling = true
        lastAutoScrollFrameMs = 0L
        autoScrollPixelAccum = 0f
        binding.tvReaderScrollSpeed.text = String.format(java.util.Locale.US, "Auto %.1fx", store.settings.autoScrollSpeedFloat)
        binding.readerAutoScrollPill.visibility = if (store.settings.hideButtonsCompletelyInFullscreen) View.GONE else View.VISIBLE
        binding.tvCornerProgress.visibility = if (store.settings.hideButtonsCompletelyInFullscreen) View.GONE else View.VISIBLE
        hudVisible = false
        binding.topHud.visibility = View.GONE
        binding.bottomHud.visibility = View.GONE
        binding.rvWebtoon.removeCallbacks(autoScrollRunnable)
        handler.removeCallbacks(autoScrollRunnable)
        binding.rvWebtoon.postOnAnimation(autoScrollRunnable)
    }

    private fun stopAutoScroll() {
        isAutoScrolling = false
        binding.rvWebtoon.removeCallbacks(autoScrollRunnable)
        handler.removeCallbacks(autoScrollRunnable)
        binding.readerAutoScrollPill.visibility = View.GONE
        binding.tvCornerProgress.visibility = View.VISIBLE
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (store.settings.volumeKeysNavigation) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (currentMode == ReaderMode.WEBTOON) {
                    binding.rvWebtoon.smoothScrollBy(0, (resources.displayMetrics.heightPixels * 0.75f).toInt())
                } else {
                    jumpToPage(currentPage + 1)
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                if (currentMode == ReaderMode.WEBTOON) {
                    binding.rvWebtoon.smoothScrollBy(0, -(resources.displayMetrics.heightPixels * 0.75f).toInt())
                } else {
                    jumpToPage(currentPage - 1)
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun showReaderSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_reader_settings, null)
        dialog.setContentView(view)

        val btnWebtoon = view.findViewById<TextView>(R.id.btnModeWebtoon)
        val btnRtl = view.findViewById<TextView>(R.id.btnModeRtl)
        val btnLtr = view.findViewById<TextView>(R.id.btnModeLtr)
        val btnOled = view.findViewById<TextView>(R.id.btnBgOled)
        val btnDark = view.findViewById<TextView>(R.id.btnBgDark)
        val btnSepia = view.findViewById<TextView>(R.id.btnBgSepia)
        val btnWhite = view.findViewById<TextView>(R.id.btnBgWhite)

        fun refreshChips() {
            listOf(btnWebtoon to ReaderMode.WEBTOON, btnRtl to ReaderMode.MANGA_RTL, btnLtr to ReaderMode.COMIC_LTR)
                .forEach { (tv, m) ->
                    val active = currentMode == m
                    tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
                    tv.setTextColor(if (active) Color.WHITE else getColor(R.color.text_secondary))
                }
            listOf(
                btnOled to ReaderBgTheme.OLED_BLACK,
                btnDark to ReaderBgTheme.DARK,
                btnSepia to ReaderBgTheme.SEPIA,
                btnWhite to ReaderBgTheme.WHITE
            ).forEach { (tv, t) ->
                val active = store.settings.readerBgTheme == t
                tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
                tv.setTextColor(if (active) Color.WHITE else getColor(R.color.text_secondary))
            }
        }
        refreshChips()

        btnWebtoon.setOnClickListener { currentMode = ReaderMode.WEBTOON; store.settings.defaultReaderMode = currentMode; store.saveSettings(); applyMode(); refreshChips() }
        btnRtl.setOnClickListener { currentMode = ReaderMode.MANGA_RTL; store.settings.defaultReaderMode = currentMode; store.saveSettings(); applyMode(); refreshChips() }
        btnLtr.setOnClickListener { currentMode = ReaderMode.COMIC_LTR; store.settings.defaultReaderMode = currentMode; store.saveSettings(); applyMode(); refreshChips() }

        btnOled.setOnClickListener { store.settings.readerBgTheme = ReaderBgTheme.OLED_BLACK; store.saveSettings(); applyReaderVisualPrefs(); refreshChips() }
        btnDark.setOnClickListener { store.settings.readerBgTheme = ReaderBgTheme.DARK; store.saveSettings(); applyReaderVisualPrefs(); refreshChips() }
        btnSepia.setOnClickListener { store.settings.readerBgTheme = ReaderBgTheme.SEPIA; store.saveSettings(); applyReaderVisualPrefs(); refreshChips() }
        btnWhite.setOnClickListener { store.settings.readerBgTheme = ReaderBgTheme.WHITE; store.saveSettings(); applyReaderVisualPrefs(); refreshChips() }

        val sbDimmer = view.findViewById<SeekBar>(R.id.sbDimmer)
        val tvDimmer = view.findViewById<TextView>(R.id.tvDimmerLabel)
        sbDimmer.progress = (store.settings.dimmerAlpha * 100).toInt()
        tvDimmer.text = "Screen Dimmer (Extra Dark): ${sbDimmer.progress}%"
        sbDimmer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                store.settings.dimmerAlpha = p / 100f
                tvDimmer.text = "Screen Dimmer (Extra Dark): $p%"
                applyReaderVisualPrefs()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { store.saveSettings() }
        })

        val sbWarmth = view.findViewById<SeekBar>(R.id.sbWarmth)
        val tvWarmth = view.findViewById<TextView>(R.id.tvWarmthLabel)
        sbWarmth.progress = (store.settings.warmthAlpha * 100).toInt()
        tvWarmth.text = "Blue-Light Warmth Filter: ${sbWarmth.progress}%"
        sbWarmth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                store.settings.warmthAlpha = p / 100f
                tvWarmth.text = "Blue-Light Warmth Filter: $p%"
                applyReaderVisualPrefs()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { store.saveSettings() }
        })

        val sbSpeed = view.findViewById<SeekBar>(R.id.sbAutoSpeed)
        val tvSpeed = view.findViewById<TextView>(R.id.tvSpeedLabel)
        sbSpeed.max = 28
        sbSpeed.progress = (((store.settings.autoScrollSpeedFloat - 0.4f) / 0.2f).toInt()).coerceIn(0, 28)
        tvSpeed.text = String.format(java.util.Locale.US, "Auto-Scroll Speed: %.1fx", store.settings.autoScrollSpeedFloat)
        sbSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val spd = Math.round((0.4f + p * 0.2f) * 10f) / 10f
                store.settings.autoScrollSpeedFloat = spd
                tvSpeed.text = String.format(java.util.Locale.US, "Auto-Scroll Speed: %.1fx", spd)
                binding.tvReaderScrollSpeed.text = String.format(java.util.Locale.US, "Auto %.1fx", spd)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { store.saveSettings() }
        })

        val swVol = view.findViewById<MaterialSwitch>(R.id.swVolumeKeys)
        swVol.isChecked = store.settings.volumeKeysNavigation
        swVol.setOnCheckedChangeListener { _, checked -> store.settings.volumeKeysNavigation = checked; store.saveSettings() }

        val swKeep = view.findViewById<MaterialSwitch>(R.id.swKeepScreenOn)
        swKeep.isChecked = store.settings.keepScreenOn
        swKeep.setOnCheckedChangeListener { _, checked -> store.settings.keepScreenOn = checked; store.saveSettings(); applyReaderVisualPrefs() }

        val swTap = view.findViewById<MaterialSwitch>(R.id.swTapZones)
        swTap.isChecked = store.settings.tapZonesEnabled
        swTap.setOnCheckedChangeListener { _, checked -> store.settings.tapZonesEnabled = checked; store.saveSettings() }

        view.findViewById<View>(R.id.btnOpenInBrowser).setOnClickListener {
            val ch = chapter
            dialog.dismiss()
            if (ch == null || !ch.localComicId.isNullOrBlank() || ch.isOffline) {
                Toast.makeText(this, "This is a local/offline file", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (ch.sourceUrl.isNotBlank()) {
                ReaderSession.onNavigateInBrowser?.invoke(ch.sourceUrl)
                finish()
            }
        }

        dialog.show()
    }

    /**
     * Seamlessly loads the Next/Previous chapter URL in a hidden ad-blocked WebView
     * and extracts its manga pages without leaving Reader Mode.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun loadRemoteChapterUrl(url: String) {
        stopAutoScroll()
        binding.readerLoading.visibility = View.VISIBLE
        binding.tvReaderLoading.text = "Loading next chapter..."

        hiddenWebView?.destroy()
        val wv = WebView(this)
        hiddenWebView = wv
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.blockNetworkImage = true
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                if (request.isForMainFrame) return null
                val res = app.adBlockEngine.shouldBlockRequest(reqUrl, url)
                return if (res.blocked) app.adBlockEngine.createEmptyResponse(reqUrl) else null
            }

            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                if (view == null || loadedUrl.isNullOrBlank()) return
                handler.postDelayed({
                    view.evaluateJavascript(WebScripts.EXTRACT_MANGA_CHAPTER) { raw ->
                        binding.readerLoading.visibility = View.GONE
                        val json = BrowserTabManager.unquoteJsJson(raw)
                        if (json != null) {
                            try {
                                val o = JSONObject(json)
                                val arr = o.optJSONArray("imageUrls")
                                val urls = mutableListOf<String>()
                                if (arr != null) for (i in 0 until arr.length()) urls.add(arr.getString(i))
                                if (urls.isNotEmpty()) {
                                    val cookie = CookieManager.getInstance().getCookie(loadedUrl) ?: ""
                                    val ua = view.settings.userAgentString ?: ""
                                    val extracted = ExtractedChapter(
                                        sourceUrl = loadedUrl,
                                        chapterTitle = o.optString("chapterTitle", loadedUrl),
                                        mangaTitle = o.optString("mangaTitle", chapter?.mangaTitle.orEmpty()),
                                        coverUrl = o.optString("coverUrl", chapter?.coverUrl.orEmpty()),
                                        imageUrls = urls,
                                        prevChapterUrl = o.optString("prevChapterUrl"),
                                        nextChapterUrl = o.optString("nextChapterUrl"),
                                        referer = loadedUrl,
                                        cookie = cookie,
                                        userAgent = ua
                                    )
                                    ReaderSession.currentChapter = extracted
                                    ReaderSession.onNavigateInBrowser?.invoke(loadedUrl)
                                    loadChapter(extracted)
                                    wv.destroy()
                                    hiddenWebView = null
                                    return@evaluateJavascript
                                }
                            } catch (_: Exception) {}
                        }
                        Toast.makeText(
                            this@MangaReaderActivity,
                            "Opening chapter in browser (needs page view)...",
                            Toast.LENGTH_SHORT
                        ).show()
                        ReaderSession.onNavigateInBrowser?.invoke(loadedUrl)
                        finish()
                    }
                }, 1200)
            }
        }
        wv.loadUrl(url)
    }

    override fun onDestroy() {
        stopAutoScroll()
        hiddenWebView?.destroy()
        hiddenWebView = null
        super.onDestroy()
    }

    // ---- Adapters ----
    private inner class WebtoonAdapter : RecyclerView.Adapter<WebtoonAdapter.VH>() {
        private var ch: ExtractedChapter? = null

        fun submit(chapter: ExtractedChapter) {
            ch = chapter
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.ivWebtoonPage)
            val pb: ProgressBar = v.findViewById(R.id.pbWebtoonLoad)
            val err: TextView = v.findViewById(R.id.tvWebtoonError)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_reader_webtoon, parent, false))

        override fun getItemCount(): Int = ch?.imageUrls?.size ?: 0

        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = ch ?: return
            val url = c.imageUrls[position]
            holder.img.setImageDrawable(null)
            holder.pb.visibility = View.VISIBLE
            holder.err.visibility = View.GONE
            holder.img.setOnClickListener { toggleHud() }
            holder.err.setOnClickListener { onBindViewHolder(holder, position) }

            val boundUrl = url
            holder.img.tag = boundUrl
            lifecycleScope.launch {
                val bmp = imageLoader.loadBitmap(url, c.referer, c.cookie, c.userAgent, maxWidth = 1440, maxHeight = 6000)
                if (holder.img.tag == boundUrl) {
                    holder.pb.visibility = View.GONE
                    if (bmp != null) {
                        holder.img.setImageBitmap(bmp)
                    } else {
                        holder.err.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private inner class PagedAdapter : RecyclerView.Adapter<PagedAdapter.VH>() {
        private var ch: ExtractedChapter? = null

        fun submit(chapter: ExtractedChapter) {
            ch = chapter
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ZoomableImageView = v.findViewById(R.id.ivPagedImage)
            val pb: ProgressBar = v.findViewById(R.id.pbPagedLoad)
            val err: TextView = v.findViewById(R.id.tvPagedError)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_reader_page, parent, false))

        override fun getItemCount(): Int = ch?.imageUrls?.size ?: 0

        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = ch ?: return
            val url = c.imageUrls[position]
            holder.img.setImageDrawable(null)
            holder.img.resetZoom()
            holder.pb.visibility = View.VISIBLE
            holder.err.visibility = View.GONE
            holder.img.onSingleTapListener = { frac -> handleTap(frac) }
            holder.err.setOnClickListener { onBindViewHolder(holder, position) }

            holder.img.tag = url
            lifecycleScope.launch {
                val bmp = imageLoader.loadBitmap(url, c.referer, c.cookie, c.userAgent, maxWidth = 1800, maxHeight = 3200)
                if (holder.img.tag == url) {
                    holder.pb.visibility = View.GONE
                    if (bmp != null) {
                        holder.img.setImageBitmap(bmp)
                    } else {
                        holder.err.visibility = View.VISIBLE
                    }
                }
            }
        }
    }
}
