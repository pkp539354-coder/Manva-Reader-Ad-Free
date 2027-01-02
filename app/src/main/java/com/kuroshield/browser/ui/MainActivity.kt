package com.kuroshield.browser.ui

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.kuroshield.browser.KuroApplication
import com.kuroshield.browser.R
import com.kuroshield.browser.adblock.WebScripts
import com.kuroshield.browser.browser.BrowserCallbacks
import com.kuroshield.browser.browser.BrowserTabManager
import com.kuroshield.browser.data.Bookmark
import com.kuroshield.browser.data.BrowserTab
import com.kuroshield.browser.data.ExtractedChapter
import com.kuroshield.browser.data.HistoryEntry
import com.kuroshield.browser.data.LocalComic
import com.kuroshield.browser.data.MangaItem
import com.kuroshield.browser.data.MangaPageDetection
import com.kuroshield.browser.data.OfflineChapter
import com.kuroshield.browser.data.ReadingStatus
import com.kuroshield.browser.data.SearchEngine
import com.kuroshield.browser.data.ShieldLevel
import com.kuroshield.browser.data.TabGroup
import com.kuroshield.browser.databinding.ActivityMainBinding
import com.kuroshield.browser.reader.MangaReaderActivity
import com.kuroshield.browser.reader.ReaderSession
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), BrowserCallbacks {

    private lateinit var binding: ActivityMainBinding
    private val app by lazy { KuroApplication.instance }
    private val store by lazy { app.store }
    private val adBlock by lazy { app.adBlockEngine }
    private lateinit var tabManager: BrowserTabManager

    private var activeWebView: WebView? = null
    private var isEditingUrl = false
    private var isZapperActive = false
    private var isBrowserAutoScrolling = false
    private var isFullscreenBarsHidden = false
    private var isManualFullscreen = false
    private var isLoading = false
    private var currentPrevChapterUrl = ""
    private var currentNextChapterUrl = ""
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var scrollDeltaAccum = 0
    private var autoScrollPixelAccum = 0f
    private var lastAutoScrollFrameMs = 0L

    // 3-finger tap gesture detector state
    private var threeFingerDownTime = 0L
    private var threeFingerStartX = 0f
    private var threeFingerStartY = 0f
    private var threeFingerTriggered = false
    private var threeFingerActive = false

    private val handler = Handler(Looper.getMainLooper())
    private val hideToastRunnable = Runnable {
        binding.tvGestureToast.animate().alpha(0f).setDuration(220).withEndAction {
            binding.tvGestureToast.visibility = View.GONE
            binding.tvGestureToast.alpha = 1f
        }.start()
    }
    private val sessionStartMs = System.currentTimeMillis()
    private val autoFadeScrollPillRunnable = Runnable {
        if (isFullscreenBarsHidden && store.settings.hideButtonsCompletelyInFullscreen) {
            binding.autoScrollPill.animate().alpha(0f).setDuration(260).withEndAction {
                binding.autoScrollPill.visibility = View.GONE
                binding.autoScrollPill.alpha = 1f
            }.start()
        }
    }
    private val browserScrollRunnable = object : Runnable {
        override fun run() {
            if (!isBrowserAutoScrolling) return
            val wv = activeWebView
            if (wv == null) {
                stopBrowserAutoScroll()
                return
            }
            val now = android.os.SystemClock.uptimeMillis()
            val dtSec = if (lastAutoScrollFrameMs == 0L) 0.016f else ((now - lastAutoScrollFrameMs) / 1000f).coerceIn(0.008f, 0.08f)
            lastAutoScrollFrameMs = now

            // Calibrated curve: 1.0x = ~120 px/s on a typical phone (1.5x default = ~180 px/s)
            val speed = store.settings.autoScrollSpeedFloat.coerceIn(0.4f, 10.0f)
            val pxPerSec = speed * 44f * resources.displayMetrics.density
            autoScrollPixelAccum += pxPerSec * dtSec
            val wholePx = autoScrollPixelAccum.toInt()
            if (wholePx >= 1) {
                autoScrollPixelAccum -= wholePx
                if (wv.canScrollVertically(1)) {
                    wv.scrollBy(0, wholePx)
                } else {
                    showGestureToast("Reached end of chapter")
                    stopBrowserAutoScroll()
                    return
                }
            }
            binding.root.postOnAnimation(this)
        }
    }

    private lateinit var speedDialAdapter: SpeedDialAdapter
    private lateinit var continueAdapter: ContinueAdapter
    private lateinit var suggestionAdapter: SimpleRowAdapter
    private var localShelfRefreshCallback: (() -> Unit)? = null

    private val pickLocalComicFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openLocalComicUri(uri)
    }

    private val pickLocalComicFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            Toast.makeText(this, "Scanning comic folder...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = app.localComicEngine.importFolder(uri)
                localShelfRefreshCallback?.invoke()
                if (res.chapter != null) {
                    ReaderSession.currentChapter = res.chapter
                    startActivity(Intent(this@MainActivity, MangaReaderActivity::class.java))
                } else {
                    Toast.makeText(this@MainActivity, res.error ?: "Could not open folder", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val pickLibraryRootFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            Toast.makeText(this, "Mapping library folder...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = app.localComicEngine.mapLibraryFolder(uri)
                app.syncEngine.reconcileRemoteLocalSeries()
                localShelfRefreshCallback?.invoke()
                if (res.error != null) {
                    Toast.makeText(this@MainActivity, res.error, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Mapped! Added ${res.addedCount} item(s) • ${res.totalSeries} series (${res.totalChapters} total)",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val pickLocalComicImages = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            Toast.makeText(this, "Importing ${uris.size} images...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = app.localComicEngine.importMultipleImages(uris)
                localShelfRefreshCallback?.invoke()
                if (res.chapter != null) {
                    ReaderSession.currentChapter = res.chapter
                    startActivity(Intent(this@MainActivity, MangaReaderActivity::class.java))
                } else {
                    Toast.makeText(this@MainActivity, res.error ?: "Could not open images", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun openLocalComicUri(uri: Uri) {
        Toast.makeText(this, "Opening local comic...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = app.localComicEngine.importAndPrepareUri(uri, persistPermission = true)
            localShelfRefreshCallback?.invoke()
            if (res.chapter != null) {
                ReaderSession.currentChapter = res.chapter
                startActivity(Intent(this@MainActivity, MangaReaderActivity::class.java))
            } else {
                Toast.makeText(this@MainActivity, res.error ?: "Could not open file", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        tabManager = BrowserTabManager(this, store, adBlock, this)
        ReaderSession.onNavigateInBrowser = { url ->
            runOnUiThread { loadUrlInCurrentTab(url) }
        }
        app.syncEngine.getTabsSnapshot = {
            tabManager.tabs.toList() to tabManager.currentTabId
        }
        app.syncEngine.onApplyRemoteTabs = { remoteTabs, activeUrl ->
            if (!isFinishing && !isDestroyed) {
                val target = tabManager.applyRemoteTabs(remoteTabs, activeUrl)
                if (target != null) {
                    displayTab(target)
                    showGestureToast("Synced ${remoteTabs.size} tabs from PC")
                }
            }
        }
        app.syncEngine.onDataChanged = {
            if (!isFinishing && !isDestroyed) {
                refreshHomeDashboard()
                localShelfRefreshCallback?.invoke()
            }
        }

        setupInsetsAndSystemBars()
        setupToolbar()
        setupBottomBar()
        setupHomeDashboard()
        setupOverlays()
        setupBackNavigation()

        val initial = tabManager.initInitialTabs()
        displayTab(initial)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && (isFullscreenBarsHidden || isManualFullscreen)) {
            applySystemBarsVisibility(hideSystemBars = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW) {
            val uri = intent.data
            if (uri != null && (uri.scheme == "content" || uri.scheme == "file")) {
                openLocalComicUri(uri)
                return
            }
        }
        val data = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> {
                val txt = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!txt.isNullOrBlank()) extractUrlOrQuery(txt) else null
            }
            else -> null
        }
        if (!data.isNullOrBlank()) {
            val tab = tabManager.createTab(data, isPrivate = false, switchTo = true)
            displayTab(tab)
        }
    }

    private fun setupInsetsAndSystemBars() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topInsetPx = sysBars.top
            bottomInsetPx = sysBars.bottom

            val topBarHeight = (54 * resources.displayMetrics.density).toInt()
            val bottomBarHeight = (52 * resources.displayMetrics.density).toInt()

            binding.topToolbar.setPadding(
                (4 * resources.displayMetrics.density).toInt(),
                topInsetPx,
                (4 * resources.displayMetrics.density).toInt(),
                0
            )
            binding.topToolbar.layoutParams = binding.topToolbar.layoutParams.apply {
                height = topBarHeight + topInsetPx
            }

            binding.bottomBar.setPadding(0, 0, 0, bottomInsetPx)
            binding.bottomBar.layoutParams = binding.bottomBar.layoutParams.apply {
                height = bottomBarHeight + bottomInsetPx
            }

            // Home dashboard stays safely inside insets so header & shortcuts never overlap status bar
            binding.homeDashboard.root.setPadding(0, topBarHeight + topInsetPx, 0, bottomBarHeight + bottomInsetPx)

            // When bars are NOT hidden on a web page, pad contentFrame cleanly beneath bars
            updateContentPaddingForBars()
            insets
        }
        applySystemBarsVisibility(hideSystemBars = false)
    }

    private fun updateContentPaddingForBars() {
        val tab = tabManager.currentTab
        val isHome = tab?.isHome ?: true
        if (isHome || isFullscreenBarsHidden || isManualFullscreen) {
            binding.webViewContainer.setPadding(0, 0, 0, 0)
        } else {
            val topTotal = (54 * resources.displayMetrics.density).toInt() + topInsetPx
            val botTotal = (52 * resources.displayMetrics.density).toInt() + bottomInsetPx
            binding.webViewContainer.setPadding(0, topTotal, 0, botTotal)
        }
    }

    private fun applySystemBarsVisibility(hideSystemBars: Boolean) {
        val controller = WindowCompat.getInsetsController(window, binding.root)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hideSystemBars) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        if (store.settings.keepScreenOn && (hideSystemBars || isBrowserAutoScrolling)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else if (!isBrowserAutoScrolling) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun setFullscreenBarsHidden(hidden: Boolean, manual: Boolean = isManualFullscreen) {
        val tab = tabManager.currentTab
        if (tab?.isHome == true && hidden) return
        isManualFullscreen = manual
        if (isFullscreenBarsHidden == hidden && !manual) return
        isFullscreenBarsHidden = hidden

        val topHideY = -(binding.topToolbar.height.takeIf { it > 0 } ?: 260).toFloat()
        val botHideY = (binding.bottomBar.height.takeIf { it > 0 } ?: 240).toFloat()

        if (hidden) {
            binding.topToolbar.animate().translationY(topHideY).setDuration(200).start()
            binding.progressBar.animate().translationY(topHideY).setDuration(200).start()
            binding.bottomBar.animate().translationY(botHideY).setDuration(200).start()
            binding.btnFullscreen.setImageResource(R.drawable.ic_fullscreen_exit)

            // Hide ALL visible buttons completely in fullscreen!
            binding.fullscreenRestorePill.visibility = View.GONE
            binding.mangaDetectedBanner.visibility = View.GONE
            if (store.settings.hideButtonsCompletelyInFullscreen) {
                handler.removeCallbacks(autoFadeScrollPillRunnable)
                binding.autoScrollPill.visibility = View.GONE
            }
            // Activate invisible bottom-right & top-right corner touch hotspots
            binding.btnCornerReveal.visibility = View.VISIBLE
            binding.btnCornerRevealTop.visibility = View.VISIBLE

            if (!store.settings.showChapterProgressBar) {
                binding.readingProgressBar.visibility = View.GONE
            }
            if (store.settings.fullscreenEnabled) {
                applySystemBarsVisibility(hideSystemBars = true)
            }
            binding.webViewContainer.setPadding(0, 0, 0, 0)
        } else {
            binding.btnCornerReveal.visibility = View.GONE
            binding.btnCornerRevealTop.visibility = View.GONE
            binding.topToolbar.animate().translationY(0f).setDuration(190).start()
            binding.progressBar.animate().translationY(0f).setDuration(190).start()
            binding.bottomBar.animate().translationY(0f).setDuration(190).start()
            binding.btnFullscreen.setImageResource(R.drawable.ic_fullscreen)

            // Show chapter quick-bar & auto-scroll pill only while bars are revealed!
            if (tab?.isHome == false) {
                binding.fullscreenRestorePill.visibility = View.VISIBLE
                binding.fullscreenRestorePill.alpha = 1f
                if (isBrowserAutoScrolling) {
                    handler.removeCallbacks(autoFadeScrollPillRunnable)
                    binding.autoScrollPill.alpha = 1f
                    binding.autoScrollPill.visibility = View.VISIBLE
                }
            } else {
                binding.fullscreenRestorePill.visibility = View.GONE
                binding.autoScrollPill.visibility = View.GONE
            }
            applySystemBarsVisibility(hideSystemBars = false)
            updateContentPaddingForBars()
        }
        updateMiniChapterButtons()
    }

    private fun updateMiniChapterButtons() {
        binding.btnMiniPrevCh.visibility = if (currentPrevChapterUrl.isNotBlank()) View.VISIBLE else View.GONE
        binding.btnMiniNextCh.visibility = if (currentNextChapterUrl.isNotBlank()) View.VISIBLE else View.GONE
    }

    private fun showGestureToast(msg: String) {
        handler.removeCallbacks(hideToastRunnable)
        binding.tvGestureToast.text = msg
        binding.tvGestureToast.alpha = 1f
        binding.tvGestureToast.visibility = View.VISIBLE
        handler.postDelayed(hideToastRunnable, 1600L)
    }

    /**
     * Global 3-finger tap detector:
     * Quickly tap anywhere on a manga page with 3 fingers simultaneously
     * to toggle smooth slow auto-scrolling ON/OFF (with haptic pulse!).
     * Never interferes with normal 1-finger scrolling or 2-finger pinch-zoom.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val tab = tabManager.currentTab
        val onWebPage = tab != null && !tab.isHome && !isEditingUrl && !isZapperActive
        if (onWebPage && store.settings.tripleFingerAutoScroll) {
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
                        if (dx > 55f || dy > 55f) {
                            threeFingerActive = false
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (threeFingerActive && !threeFingerTriggered && ev.pointerCount == 3) {
                        val dur = ev.eventTime - threeFingerDownTime
                        if (dur in 0..550L) {
                            threeFingerTriggered = true
                            threeFingerActive = false
                            binding.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            toggleBrowserAutoScrollFromGesture()
                            // Cancel the gesture cleanly so WebView doesn't click a link or zoom!
                            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            return true
                        }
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

    private fun toggleBrowserAutoScrollFromGesture() {
        if (isBrowserAutoScrolling) {
            stopBrowserAutoScroll()
            showGestureToast("Auto-scroll OFF")
        } else {
            startBrowserAutoScroll()
            val label = String.format(Locale.US, "%.1fx", store.settings.autoScrollSpeedFloat)
            showGestureToast("Auto-scroll ON • $label (3-finger tap to stop)")
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val wv = activeWebView
        if (store.settings.browserVolumeKeysScroll && wv != null && tabManager.currentTab?.isHome == false && !isEditingUrl) {
            val step = (resources.displayMetrics.heightPixels * 0.78f).toInt()
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                wv.evaluateJavascript("window.scrollBy({top: $step, behavior: 'smooth'});", null)
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                wv.evaluateJavascript("window.scrollBy({top: -$step, behavior: 'smooth'});", null)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupToolbar() {
        binding.btnHome.setOnClickListener {
            setFullscreenBarsHidden(false, manual = false)
            loadUrlInCurrentTab(BrowserTab.HOME_URL)
        }

        binding.btnFullscreen.setOnClickListener {
            val enter = !isFullscreenBarsHidden
            setFullscreenBarsHidden(enter, manual = enter)
            if (enter) {
                showGestureToast("Fullscreen • Tap right corner for buttons")
            }
        }

        binding.btnCornerReveal.setOnClickListener {
            binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setFullscreenBarsHidden(false, manual = false)
        }

        binding.btnCornerRevealTop.setOnClickListener {
            binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setFullscreenBarsHidden(false, manual = false)
        }

        binding.btnRestoreBars.setOnClickListener {
            setFullscreenBarsHidden(true, manual = true)
            showGestureToast("Fullscreen • Tap right corner for buttons")
        }

        binding.btnMiniAutoScroll.setOnClickListener {
            toggleBrowserAutoScrollFromGesture()
        }

        binding.btnMiniPrevCh.setOnClickListener {
            if (currentPrevChapterUrl.isNotBlank()) loadUrlInCurrentTab(currentPrevChapterUrl)
        }

        binding.btnMiniNextCh.setOnClickListener {
            if (currentNextChapterUrl.isNotBlank()) loadUrlInCurrentTab(currentNextChapterUrl)
        }

        binding.omnibox.setOnClickListener { enterUrlEditMode() }
        binding.tvUrlDisplay.setOnClickListener { enterUrlEditMode() }

        binding.etUrlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                val text = binding.etUrlInput.text.toString().trim()
                exitUrlEditMode()
                if (text.isNotEmpty()) loadUrlInCurrentTab(toNavigableUrl(text))
                true
            } else false
        }

        binding.etUrlInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && isEditingUrl) exitUrlEditMode()
        }

        suggestionAdapter = SimpleRowAdapter(
            showDelete = false,
            onClick = { item ->
                exitUrlEditMode()
                loadUrlInCurrentTab(item.second)
            }
        )
        binding.rvSuggestions.layoutManager = LinearLayoutManager(this)
        binding.rvSuggestions.adapter = suggestionAdapter

        binding.etUrlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!isEditingUrl) return
                val q = s?.toString()?.trim().orEmpty()
                if (q.isEmpty()) {
                    binding.rvSuggestions.visibility = View.GONE
                    return
                }
                val items = mutableListOf<Triple<String, String, Int>>()
                store.bookmarks.filter {
                    it.title.contains(q, true) || it.url.contains(q, true)
                }.take(3).forEach {
                    items.add(Triple(it.title, it.url, R.drawable.ic_bookmark))
                }
                store.history.filter {
                    it.title.contains(q, true) || it.url.contains(q, true)
                }.distinctBy { it.url }.take(4).forEach {
                    if (items.none { existing -> existing.second == it.url }) {
                        items.add(Triple(it.title, it.url, R.drawable.ic_history))
                    }
                }
                suggestionAdapter.submit(items)
                binding.rvSuggestions.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            }
        })

        binding.btnReload.setOnClickListener {
            val wv = activeWebView ?: return@setOnClickListener
            if (isLoading) wv.stopLoading() else wv.reload()
        }

        binding.btnShields.setOnClickListener { showShieldsSheet() }
        binding.btnReaderMode.setOnClickListener { launchReaderFromCurrentPage(saveOfflineInstead = false) }
        binding.mangaDetectedBanner.setOnClickListener {
            binding.mangaDetectedBanner.visibility = View.GONE
            launchReaderFromCurrentPage(saveOfflineInstead = false)
        }
    }

    private fun setupBottomBar() {
        binding.btnBack.setOnClickListener {
            val wv = activeWebView
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
            } else {
                val tab = tabManager.currentTab
                if (tab != null && !tab.isHome) {
                    loadUrlInCurrentTab(BrowserTab.HOME_URL)
                }
            }
        }
        binding.btnForward.setOnClickListener {
            val wv = activeWebView
            if (wv != null && wv.canGoForward()) wv.goForward()
        }
        binding.btnLibrary.setOnClickListener { showLibrarySheet() }
        binding.btnTabs.setOnClickListener { showTabsSheet() }
        binding.btnMenu.setOnClickListener { showMenuSheet() }
    }

    private fun setupHomeDashboard() {
        val home = binding.homeDashboard
        home.homeSearchCard.setOnClickListener { enterUrlEditMode() }
        home.btnSeeAllLibrary.setOnClickListener { showLibrarySheet() }
        home.homeBtnHistory.setOnClickListener { showHistorySheet() }
        home.homeBtnLocalReader.setOnClickListener { showLocalReaderSheet() }
        home.homeBtnDownloads.setOnClickListener { showOfflineDownloadsSheet() }
        home.homeBtnPrivate.setOnClickListener {
            val t = tabManager.createTab(BrowserTab.HOME_URL, isPrivate = true, switchTo = true)
            displayTab(t)
        }
        home.btnAddShortcut.setOnClickListener { showAddBookmarkDialog() }

        speedDialAdapter = SpeedDialAdapter(
            onClick = { loadUrlInCurrentTab(it.url) },
            onLongClick = { bm ->
                AlertDialog.Builder(this)
                    .setTitle(bm.title)
                    .setItems(arrayOf("Open in New Tab", "Remove Shortcut")) { _, which ->
                        if (which == 0) {
                            displayTab(tabManager.createTab(bm.url))
                        } else {
                            store.bookmarks.remove(bm)
                            store.saveBookmarks()
                            refreshHomeDashboard()
                        }
                    }.show()
            }
        )
        home.rvSpeedDial.layoutManager = GridLayoutManager(this, 4)
        home.rvSpeedDial.adapter = speedDialAdapter

        continueAdapter = ContinueAdapter { item ->
            val targetUrl = item.lastReadUrl.ifBlank { item.sourceUrl }
            if (store.settings.openWebtoonInApp && WebtoonAppHelper.isWebtoonUrl(targetUrl)) {
                WebtoonAppHelper.openInWebtoonApp(this, targetUrl) { fallbackUrl ->
                    val tab = tabManager.createTab(fallbackUrl, isPrivate = false, switchTo = true)
                    tab.isMangaTab = true
                    displayTab(tab)
                }
            } else {
                val tab = tabManager.createTab(targetUrl, isPrivate = false, switchTo = true)
                tab.isMangaTab = true
                displayTab(tab)
                Toast.makeText(this, "Resuming ${item.title}", Toast.LENGTH_SHORT).show()
            }
        }
        home.rvContinueReading.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        home.rvContinueReading.adapter = continueAdapter

        val hubs = listOf(
            ManhwaHub("WEBTOON", "Official free manhwa", "https://www.webtoons.com/en/", "OFFICIAL", 0xFF00D564.toInt()),
            ManhwaHub("Toonsutra", "EN / HI / TA / BN+", "https://www.toonsutra.com/manhwa", "MULTI-LANG", 0xFFFF6B00.toInt()),
            ManhwaHub("Tapas", "Official webcomics", "https://tapas.io/", "FREE EP.", 0xFFF59E0B.toInt()),
            ManhwaHub("MangaDex", "Ad-free community", "https://mangadex.org/", "NO ADS", 0xFFFF6740.toInt()),
            ManhwaHub("Comix", "Clean manhwa reader", "https://comix.to/", "FREE", 0xFF14B8A6.toInt()),
            ManhwaHub("ComicK", "Huge manhwa catalog", "https://comick.io/", "FREE", 0xFF3B82F6.toInt()),
            ManhwaHub("MANGA Plus", "Shueisha official", "https://mangaplus.shueisha.co.jp/", "OFFICIAL", 0xFFDC0914.toInt()),
            ManhwaHub("Manta", "Romance & fantasy", "https://www.manta.net/", "OFFICIAL", 0xFF8B5CF6.toInt()),
            ManhwaHub("EverythingMoe", "Updated site list", "https://everythingmoe.com/section/manga", "DIRECTORY", 0xFFEC4899.toInt())
        )
        home.rvManhwaHubs.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        home.rvManhwaHubs.adapter = ManhwaHubAdapter(hubs) { hub ->
            loadUrlInCurrentTab(hub.url)
        }

        refreshHomeDashboard()
    }

    private fun refreshHomeDashboard() {
        val home = binding.homeDashboard
        val s = store.settings
        home.tvStatBlocked.text = formatCompact(s.totalAdsBlocked + s.totalTrackersBlocked)
        home.tvStatPopups.text = formatCompact(s.totalPopupsBlocked)
        home.tvStatData.text = adBlock.formatSavedData(s.totalBlockedAllTime)

        speedDialAdapter.submit(store.bookmarks.take(12))

        val recent = store.library.sortedByDescending { it.lastReadTime }.take(10)
        if (recent.isNotEmpty()) {
            home.continueSection.visibility = View.VISIBLE
            continueAdapter.submit(recent)
        } else {
            home.continueSection.visibility = View.GONE
        }

        // Local / Gist-synced Continue Reading card (works even with different nested folders!)
        val latestLocal = store.localComics.filter { it.lastReadAt > 0L }.maxByOrNull { it.lastReadAt }
        val latestRemote = store.remoteLocalSeries.filter { it.lastReadAt > 0L }.maxByOrNull { it.lastReadAt }
        val useRemote = latestRemote != null && (latestLocal == null || latestRemote.lastReadAt > latestLocal.lastReadAt)

        when {
            latestLocal != null && !useRemote -> {
                home.localContinueCard.visibility = View.VISIBLE
                val seriesName = latestLocal.seriesTitle.ifBlank { latestLocal.title }
                val pgText = if (latestLocal.pageCount > 0) {
                    "Page ${latestLocal.lastPageIndex + 1}/${latestLocal.pageCount}"
                } else {
                    "Page ${latestLocal.lastPageIndex + 1}"
                }
                home.tvLocalContinueLabel.text = "CONTINUE LOCAL READING"
                home.tvLocalContinueLabel.setTextColor(getColor(R.color.accent_green))
                home.tvLocalContinueTitle.text = seriesName
                home.tvLocalContinueSub.text = if (latestLocal.title != seriesName) {
                    "${latestLocal.title} • $pgText"
                } else {
                    "${latestLocal.format} • $pgText"
                }
                home.btnLocalContinue.text = "Continue ▶"
                val openAction = View.OnClickListener {
                    Toast.makeText(this, "Opening $seriesName — ${latestLocal.title}...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = app.localComicEngine.openComic(latestLocal, startFromBeginning = false)
                        if (res.chapter != null) {
                            ReaderSession.currentChapter = res.chapter
                            startActivity(Intent(this@MainActivity, MangaReaderActivity::class.java))
                        } else {
                            Toast.makeText(this@MainActivity, res.error ?: "Could not open comic", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                home.localContinueCard.setOnClickListener(openAction)
                home.btnLocalContinue.setOnClickListener(openAction)
            }
            latestRemote != null -> {
                home.localContinueCard.visibility = View.VISIBLE
                val pgText = if (latestRemote.totalPages > 0) {
                    "Page ${latestRemote.lastPageIndex + 1}/${latestRemote.totalPages}"
                } else {
                    "Page ${latestRemote.lastPageIndex + 1}"
                }
                home.tvLocalContinueLabel.text = "☁ SYNCED FROM ${latestRemote.fromDevice.uppercase(Locale.US)}"
                home.tvLocalContinueLabel.setTextColor(getColor(R.color.accent_manga))
                home.tvLocalContinueTitle.text = latestRemote.title
                home.tvLocalContinueSub.text = "${latestRemote.lastChapterTitle.ifBlank { "Latest" }} • $pgText — Copy file & Rescan"
                home.btnLocalContinue.text = "Details"
                val infoAction = View.OnClickListener {
                    showRemoteLocalSeriesDialog(latestRemote) { refreshHomeDashboard() }
                }
                home.localContinueCard.setOnClickListener(infoAction)
                home.btnLocalContinue.setOnClickListener(infoAction)
            }
            else -> {
                home.localContinueCard.visibility = View.GONE
            }
        }
    }

    private fun setupOverlays() {
        applyGlobalVisualOverlays()

        // Find in page
        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                activeWebView?.findAllAsync(s?.toString().orEmpty())
            }
        })
        binding.btnFindPrev.setOnClickListener { activeWebView?.findNext(false) }
        binding.btnFindNext.setOnClickListener { activeWebView?.findNext(true) }
        binding.btnFindClose.setOnClickListener {
            binding.findBar.visibility = View.GONE
            activeWebView?.clearMatches()
            hideKeyboard(binding.etFindQuery)
        }

        // Element zapper
        binding.btnZapperUndo.setOnClickListener {
            val tab = tabManager.currentTab ?: return@setOnClickListener
            val undone = tabManager.undoLastZap(tab)
            if (undone != null) {
                Toast.makeText(this, "Restored: ${undone.take(48)}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Nothing to undo on this site", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnZapperDone.setOnClickListener { setZapperMode(false) }

        // Browser Auto-scroll pill
        fun setAutoScrollSpeed(newSpeed: Float) {
            handler.removeCallbacks(autoFadeScrollPillRunnable)
            binding.autoScrollPill.alpha = 1f
            val clamped = (Math.round(newSpeed * 10f) / 10f).coerceIn(0.4f, 10.0f)
            store.settings.autoScrollSpeedFloat = clamped
            store.saveSettings()
            binding.tvScrollSpeed.text = String.format(Locale.US, "%.1fx", clamped)
            if (isBrowserAutoScrolling && isFullscreenBarsHidden && store.settings.hideButtonsCompletelyInFullscreen) {
                handler.postDelayed(autoFadeScrollPillRunnable, 2200L)
            }
        }
        binding.btnScrollPlayPause.setOnClickListener {
            handler.removeCallbacks(autoFadeScrollPillRunnable)
            binding.autoScrollPill.alpha = 1f
            isBrowserAutoScrolling = !isBrowserAutoScrolling
            if (isBrowserAutoScrolling) {
                binding.btnScrollPlayPause.setImageResource(R.drawable.ic_pause)
                lastAutoScrollFrameMs = 0L
                autoScrollPixelAccum = 0f
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                binding.root.postOnAnimation(browserScrollRunnable)
                if (isFullscreenBarsHidden && store.settings.hideButtonsCompletelyInFullscreen) {
                    handler.postDelayed(autoFadeScrollPillRunnable, 2000L)
                }
            } else {
                binding.btnScrollPlayPause.setImageResource(R.drawable.ic_play)
                binding.root.removeCallbacks(browserScrollRunnable)
                if (!isFullscreenBarsHidden) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        binding.btnScrollSlower.setOnClickListener {
            val cur = store.settings.autoScrollSpeedFloat
            val step = if (cur <= 1.6f) 0.2f else 0.5f
            setAutoScrollSpeed(cur - step)
        }
        binding.btnScrollFaster.setOnClickListener {
            val cur = store.settings.autoScrollSpeedFloat
            val step = if (cur < 1.6f) 0.2f else 0.5f
            setAutoScrollSpeed(cur + step)
        }
        binding.btnSpeedSlow.setOnClickListener { setAutoScrollSpeed(0.8f) }
        binding.btnSpeedFast.setOnClickListener { setAutoScrollSpeed(2.5f) }
        binding.btnScrollClose.setOnClickListener { stopBrowserAutoScroll() }
    }

    private fun applyGlobalVisualOverlays() {
        binding.dimmerOverlay.alpha = store.settings.dimmerAlpha.coerceIn(0f, 0.75f)
        binding.warmthOverlay.alpha = store.settings.warmthAlpha.coerceIn(0f, 0.45f)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isEditingUrl -> exitUrlEditMode()
                    isZapperActive -> setZapperMode(false)
                    binding.findBar.visibility == View.VISIBLE -> {
                        binding.findBar.visibility = View.GONE
                        activeWebView?.clearMatches()
                    }
                    isManualFullscreen -> setFullscreenBarsHidden(false, manual = false)
                    activeWebView != null && activeWebView!!.canGoBack() -> activeWebView!!.goBack()
                    tabManager.currentTab?.isHome == false -> {
                        setFullscreenBarsHidden(false, manual = false)
                        loadUrlInCurrentTab(BrowserTab.HOME_URL)
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun displayTab(tab: BrowserTab) {
        updateTabCountBadge()
        binding.mangaDetectedBanner.visibility = View.GONE
        binding.btnReaderMode.setColorFilter(getColor(R.color.text_secondary))
        currentPrevChapterUrl = ""
        currentNextChapterUrl = ""
        updateMiniChapterButtons()

        // Theme top/bottom bars subtly in Private mode
        val barColor = if (tab.isPrivate) getColor(R.color.bg_private) else getColor(R.color.bg_surface)
        binding.topToolbar.setBackgroundColor(barColor)
        binding.bottomBar.setBackgroundColor(barColor)

        if (tab.isHome) {
            setFullscreenBarsHidden(false, manual = false)
            binding.webViewContainer.removeAllViews()
            activeWebView = null
            binding.homeDashboard.root.visibility = View.VISIBLE
            binding.readingProgressBar.visibility = View.GONE
            binding.tvUrlDisplay.text = if (tab.isPrivate) "Private Tab • Search or URL" else getString(R.string.search_or_type_url)
            binding.ivSecure.setImageResource(if (tab.isPrivate) R.drawable.ic_incognito else R.drawable.ic_search)
            binding.ivSecure.setColorFilter(getColor(if (tab.isPrivate) R.color.accent_private else R.color.text_muted))
            binding.progressBar.visibility = View.GONE
            refreshHomeDashboard()
        } else {
            binding.homeDashboard.root.visibility = View.GONE
            binding.readingProgressBar.visibility = if (store.settings.showChapterProgressBar) View.VISIBLE else View.GONE
            val wv = tabManager.getOrCreateWebView(tab)
            if (wv.parent != binding.webViewContainer) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                binding.webViewContainer.removeAllViews()
                binding.webViewContainer.addView(
                    wv,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
            activeWebView = wv
            updateContentPaddingForBars()
            updateUrlBar(tab)
            if (tab.isMangaTab) {
                binding.btnReaderMode.setColorFilter(getColor(R.color.accent_manga))
            }
        }
        updateShieldBadge(tab)
        updateNavButtons()
    }

    private fun loadUrlInCurrentTab(url: String) {
        val tab = tabManager.currentTab ?: tabManager.createTab(url)
        tab.url = url
        if (url == BrowserTab.HOME_URL) {
            tab.title = if (tab.isPrivate) "Private Tab" else "New Tab"
            if (!tab.isPrivate) store.saveTabs()
            displayTab(tab)
            return
        }
        if (!tab.isPrivate) store.saveTabs()
        displayTab(tab)
        activeWebView?.loadUrl(url)
    }

    private fun enterUrlEditMode() {
        isEditingUrl = true
        val cur = tabManager.currentTab?.url.orEmpty()
        binding.tvUrlDisplay.visibility = View.GONE
        binding.etUrlInput.visibility = View.VISIBLE
        binding.etUrlInput.setText(if (cur.startsWith("about:")) "" else cur)
        binding.etUrlInput.selectAll()
        binding.etUrlInput.requestFocus()
        showKeyboard(binding.etUrlInput)
    }

    private fun exitUrlEditMode() {
        isEditingUrl = false
        binding.rvSuggestions.visibility = View.GONE
        binding.etUrlInput.visibility = View.GONE
        binding.tvUrlDisplay.visibility = View.VISIBLE
        hideKeyboard(binding.etUrlInput)
        tabManager.currentTab?.let { updateUrlBar(it) }
    }

    private fun updateUrlBar(tab: BrowserTab) {
        if (tab.isHome) return
        val domain = store.domainOf(tab.url)
        binding.tvUrlDisplay.text = domain.ifBlank { tab.url }
        val isHttps = tab.url.startsWith("https://", ignoreCase = true)
        binding.ivSecure.setImageResource(if (tab.isPrivate) R.drawable.ic_incognito else R.drawable.ic_lock)
        binding.ivSecure.setColorFilter(
            getColor(
                when {
                    tab.isPrivate -> R.color.accent_private
                    isHttps -> R.color.accent_green
                    else -> R.color.accent_amber
                }
            )
        )
    }

    private fun updateShieldBadge(tab: BrowserTab) {
        val site = store.getShieldsFor(tab.url)
        val active = store.settings.globalShieldsEnabled && site.shieldsEnabled
        binding.ivShieldIcon.setColorFilter(getColor(if (active) R.color.accent_shield else R.color.text_muted))
        val count = tab.totalBlocked
        if (active && count > 0 && !tab.isHome) {
            binding.tvShieldBadge.visibility = View.VISIBLE
            binding.tvShieldBadge.text = if (count > 99) "99+" else count.toString()
        } else {
            binding.tvShieldBadge.visibility = View.GONE
        }
    }

    private fun updateTabCountBadge() {
        val c = tabManager.tabs.size
        binding.tvTabCount.text = if (c > 99) "∞" else c.toString()
    }

    private fun updateNavButtons() {
        val canBack = (activeWebView?.canGoBack() == true) || (tabManager.currentTab?.isHome == false)
        val canFwd = activeWebView?.canGoForward() == true
        binding.btnBack.alpha = if (canBack) 1f else 0.35f
        binding.btnForward.alpha = if (canFwd) 1f else 0.35f
    }

    private fun startBrowserAutoScroll() {
        isBrowserAutoScrolling = true
        binding.autoScrollPill.visibility = View.VISIBLE
        binding.btnScrollPlayPause.setImageResource(R.drawable.ic_pause)
        binding.tvScrollSpeed.text = "${store.settings.autoScrollSpeed}x"
        handler.post(browserScrollRunnable)
    }

    private fun stopBrowserAutoScroll() {
        isBrowserAutoScrolling = false
        handler.removeCallbacks(browserScrollRunnable)
        binding.autoScrollPill.visibility = View.GONE
    }

    private fun setZapperMode(enabled: Boolean) {
        isZapperActive = enabled
        binding.zapperBar.visibility = if (enabled) View.VISIBLE else View.GONE
        val wv = activeWebView ?: return
        wv.evaluateJavascript(
            if (enabled) WebScripts.ENABLE_ELEMENT_ZAPPER else WebScripts.DISABLE_ELEMENT_ZAPPER,
            null
        )
    }

    // ---- Manga Reader Extraction ----
    private fun launchReaderFromCurrentPage(saveOfflineInstead: Boolean) {
        val tab = tabManager.currentTab
        val wv = activeWebView
        if (tab == null || tab.isHome || wv == null) {
            Toast.makeText(this, "Open a manga chapter page first!", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Scanning chapter pages...", Toast.LENGTH_SHORT).show()
        wv.evaluateJavascript(WebScripts.EXTRACT_MANGA_CHAPTER) { raw ->
            val json = BrowserTabManager.unquoteJsJson(raw)
            if (json == null) {
                Toast.makeText(this, "Couldn't extract images from this page", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            try {
                val o = JSONObject(json)
                val arr = o.optJSONArray("imageUrls")
                val urls = mutableListOf<String>()
                if (arr != null) for (i in 0 until arr.length()) urls.add(arr.getString(i))
                if (urls.isEmpty()) {
                    Toast.makeText(this, "No manga page images detected here", Toast.LENGTH_SHORT).show()
                    return@evaluateJavascript
                }
                val pageUrl = o.optString("sourceUrl", tab.url)
                val cookie = CookieManager.getInstance().getCookie(pageUrl) ?: ""
                val ua = wv.settings.userAgentString ?: ""
                val prevSavedPage = store.library.firstOrNull { it.lastReadUrl == pageUrl }?.lastPageIndex ?: 0

                val extracted = ExtractedChapter(
                    sourceUrl = pageUrl,
                    chapterTitle = o.optString("chapterTitle", tab.title),
                    mangaTitle = o.optString("mangaTitle", tab.title),
                    coverUrl = o.optString("coverUrl"),
                    imageUrls = urls,
                    prevChapterUrl = o.optString("prevChapterUrl"),
                    nextChapterUrl = o.optString("nextChapterUrl"),
                    referer = pageUrl,
                    cookie = cookie,
                    userAgent = ua,
                    startPageIndex = prevSavedPage
                )

                tab.isMangaTab = true
                if (!tab.isPrivate) store.saveTabs()

                if (saveOfflineInstead) {
                    Toast.makeText(this, "Saving ${urls.size} pages offline...", Toast.LENGTH_SHORT).show()
                    app.offlineDownloader.downloadChapter(extracted) { saved ->
                        runOnUiThread {
                            if (saved != null) {
                                Toast.makeText(this, "Saved offline (${saved.imagePaths.size} pages)!", Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(this, "Download failed for this chapter", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    ReaderSession.currentChapter = extracted
                    startActivity(Intent(this, MangaReaderActivity::class.java))
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Error extracting chapter: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---- BrowserCallbacks ----
    override fun onTabUpdated(tab: BrowserTab) {
        if (tab.id == tabManager.currentTabId) {
            if (!isEditingUrl) updateUrlBar(tab)
            updateNavButtons()
            updateShieldBadge(tab)
        }
        updateTabCountBadge()
        if (!tab.isPrivate) app.syncEngine.schedulePush()
    }

    override fun onProgressChanged(tab: BrowserTab, progress: Int) {
        if (tab.id != tabManager.currentTabId || tab.isHome) return
        if (progress in 1..99) {
            isLoading = true
            binding.progressBar.visibility = View.VISIBLE
            binding.progressBar.progress = progress
            binding.btnReload.setImageResource(R.drawable.ic_close)
        } else {
            isLoading = false
            binding.progressBar.visibility = View.GONE
            binding.btnReload.setImageResource(R.drawable.ic_reload)
        }
    }

    override fun onShieldCountChanged(tab: BrowserTab) {
        if (tab.id == tabManager.currentTabId) {
            updateShieldBadge(tab)
        }
    }

    override fun onMangaDetected(tab: BrowserTab, detection: MangaPageDetection) {
        if (tab.id != tabManager.currentTabId) return
        if (detection.isLikelyManga) {
            binding.btnReaderMode.setColorFilter(getColor(R.color.accent_manga))
            if (!isFullscreenBarsHidden) {
                binding.tvMangaDetected.text = "${detection.imageCount} pages detected • Open Reader"
                binding.mangaDetectedBanner.visibility = View.VISIBLE
                handler.postDelayed({ binding.mangaDetectedBanner.visibility = View.GONE }, 4500)
            }
        }
    }

    override fun onPopupBlocked(tab: BrowserTab, url: String) {
        if (tab.id == tabManager.currentTabId) {
            updateShieldBadge(tab)
        }
    }

    override fun onElementZapped(tab: BrowserTab, selector: String) {
        Snackbar.make(binding.root, "Element hidden for ${store.domainOf(tab.url)}", Snackbar.LENGTH_LONG)
            .setAction("UNDO") {
                val undone = tabManager.removeZappedSelector(tab, selector)
                if (undone) {
                    Toast.makeText(this, "Element restored", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    override fun onFindResult(activeIndex: Int, total: Int) {
        binding.tvFindCount.text = if (total == 0) "0/0" else "${activeIndex + 1}/$total"
    }

    override fun onDownloadRequested(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("Downloading via KuroShield")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                addRequestHeader("User-Agent", userAgent)
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            Toast.makeText(this, "Downloading $fileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPageScroll(tab: BrowserTab, scrollY: Int, oldScrollY: Int, progressPercent: Int) {
        if (tab.id != tabManager.currentTabId || tab.isHome) return

        // Update thin bottom chapter reading progress bar
        if (store.settings.showChapterProgressBar) {
            binding.readingProgressBar.visibility = View.VISIBLE
            binding.readingProgressBar.progress = progressPercent
        } else {
            binding.readingProgressBar.visibility = View.GONE
        }

        // Auto-hide top & bottom bars smoothly when scrolling down while reading!
        // When hideButtonsCompletelyInFullscreen is ON, ONLY tapping the invisible corner brings them back!
        if (!store.settings.autoHideBarsOnScroll || isEditingUrl || isZapperActive || isManualFullscreen) return
        val dy = scrollY - oldScrollY
        if ((dy > 0 && scrollDeltaAccum < 0) || (dy < 0 && scrollDeltaAccum > 0)) {
            scrollDeltaAccum = 0
        }
        scrollDeltaAccum += dy
        val hideThreshold = (60 * resources.displayMetrics.density).toInt()
        val showThreshold = (140 * resources.displayMetrics.density).toInt()
        if (scrollY > 120 && scrollDeltaAccum > hideThreshold && !isFullscreenBarsHidden) {
            setFullscreenBarsHidden(true, manual = false)
            scrollDeltaAccum = 0
        } else if (!store.settings.hideButtonsCompletelyInFullscreen &&
            !isBrowserAutoScrolling &&
            (scrollY <= 80 || scrollDeltaAccum < -showThreshold) &&
            isFullscreenBarsHidden
        ) {
            setFullscreenBarsHidden(false, manual = false)
            scrollDeltaAccum = 0
        }
    }

    override fun onPrevNextDetected(tab: BrowserTab, prevUrl: String, nextUrl: String) {
        if (tab.id != tabManager.currentTabId) return
        currentPrevChapterUrl = prevUrl
        currentNextChapterUrl = nextUrl
        updateMiniChapterButtons()
    }

    // ---- Shields Sheet (Brave-style!) ----
    private fun showShieldsSheet() {
        val tab = tabManager.currentTab ?: return
        val domain = store.domainOf(tab.url).ifBlank { "Global Defaults" }
        val site = store.getShieldsFor(tab.url)
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_shields, null)
        dialog.setContentView(v)

        val ivShield = v.findViewById<ImageView>(R.id.ivSheetShield)
        val tvDomain = v.findViewById<TextView>(R.id.tvShieldDomain)
        val tvStatus = v.findViewById<TextView>(R.id.tvShieldStatus)
        val swSite = v.findViewById<MaterialSwitch>(R.id.swSiteShields)
        val tvAds = v.findViewById<TextView>(R.id.tvSiteAdsCount)
        val tvTrackers = v.findViewById<TextView>(R.id.tvSiteTrackersCount)
        val tvPopups = v.findViewById<TextView>(R.id.tvSitePopupsCount)
        val btnStd = v.findViewById<TextView>(R.id.btnLevelStandard)
        val btnAgg = v.findViewById<TextView>(R.id.btnLevelAggressive)
        val swPop = v.findViewById<MaterialSwitch>(R.id.swBlockPopups)
        val swCos = v.findViewById<MaterialSwitch>(R.id.swCosmeticFilter)
        val swHttps = v.findViewById<MaterialSwitch>(R.id.swUpgradeHttps)
        val swCookies = v.findViewById<MaterialSwitch>(R.id.swBlockThirdPartyCookies)
        val swScripts = v.findViewById<MaterialSwitch>(R.id.swBlockScripts)
        val tvMeta = v.findViewById<TextView>(R.id.tvFilterMeta)

        tvDomain.text = domain
        tvAds.text = tab.adsBlockedOnTab.toString()
        tvTrackers.text = tab.trackersBlockedOnTab.toString()
        tvPopups.text = tab.popupsBlockedOnTab.toString()

        fun refreshState() {
            val up = if (tab.isHome) store.settings.globalShieldsEnabled else site.shieldsEnabled
            swSite.isChecked = up
            ivShield.setColorFilter(getColor(if (up) R.color.accent_shield else R.color.text_muted))
            tvStatus.text = if (up) "Shields are UP • Blocking ads, trackers & popups" else "Shields are DOWN for this site"
            tvStatus.setTextColor(getColor(if (up) R.color.accent_shield else R.color.text_muted))
            btnStd.setBackgroundResource(if (site.blockLevel == ShieldLevel.STANDARD) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
            btnAgg.setBackgroundResource(if (site.blockLevel == ShieldLevel.AGGRESSIVE) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
            tvMeta.text = "Active rules: ${adBlock.ruleCount} • Saved ${adBlock.formatSavedData(store.settings.totalBlockedAllTime)} (${adBlock.formatTimeSaved(store.settings.totalBlockedAllTime)})"
        }
        refreshState()

        swSite.setOnCheckedChangeListener { _, checked ->
            if (tab.isHome) {
                store.settings.globalShieldsEnabled = checked
                store.saveSettings()
            } else {
                site.shieldsEnabled = checked
                store.saveSiteShield(site)
            }
            refreshState()
            updateShieldBadge(tab)
            activeWebView?.reload()
        }

        btnStd.setOnClickListener { site.blockLevel = ShieldLevel.STANDARD; store.saveSiteShield(site); refreshState() }
        btnAgg.setOnClickListener { site.blockLevel = ShieldLevel.AGGRESSIVE; store.saveSiteShield(site); refreshState() }

        swPop.isChecked = site.blockPopups
        swPop.setOnCheckedChangeListener { _, c -> site.blockPopups = c; store.saveSiteShield(site) }
        swCos.isChecked = site.cosmeticFiltering
        swCos.setOnCheckedChangeListener { _, c -> site.cosmeticFiltering = c; store.saveSiteShield(site) }
        swHttps.isChecked = site.upgradeHttps
        swHttps.setOnCheckedChangeListener { _, c -> site.upgradeHttps = c; store.saveSiteShield(site) }
        swCookies.isChecked = site.blockThirdPartyCookies
        swCookies.setOnCheckedChangeListener { _, c ->
            site.blockThirdPartyCookies = c
            store.saveSiteShield(site)
            tabManager.refreshAllWebViewShields()
        }
        swScripts.isChecked = site.blockScripts
        swScripts.setOnCheckedChangeListener { _, c -> site.blockScripts = c; store.saveSiteShield(site); activeWebView?.reload() }

        v.findViewById<MaterialButton>(R.id.btnLaunchZapper).setOnClickListener {
            dialog.dismiss()
            if (tab.isHome) {
                Toast.makeText(this, "Open a website to zap elements", Toast.LENGTH_SHORT).show()
            } else {
                setZapperMode(true)
            }
        }

        val btnUpdate = v.findViewById<MaterialButton>(R.id.btnUpdateFilters)
        btnUpdate.setOnClickListener {
            btnUpdate.isEnabled = false
            btnUpdate.text = "Updating..."
            lifecycleScope.launch {
                val res = adBlock.updateFilterLists()
                btnUpdate.isEnabled = true
                btnUpdate.text = "Update Lists"
                res.onSuccess { count ->
                    Toast.makeText(this@MainActivity, "Updated! $count rules active.", Toast.LENGTH_LONG).show()
                    refreshState()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, err.message ?: "Update failed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val zappedSection = v.findViewById<LinearLayout>(R.id.zappedSection)
        val tvZappedTitle = v.findViewById<TextView>(R.id.tvZappedTitle)
        val btnUndoZap = v.findViewById<MaterialButton>(R.id.btnUndoZap)
        val btnManageZaps = v.findViewById<MaterialButton>(R.id.btnManageZaps)
        val btnClearZaps = v.findViewById<MaterialButton>(R.id.btnClearZaps)

        fun refreshZappedUi() {
            val current = store.getShieldsFor(tab.url).customHideSelectors
            zappedSection.visibility = if (!tab.isHome && current.isNotEmpty()) View.VISIBLE else View.GONE
            tvZappedTitle.text = "Zapped elements on this site (${current.size})"
        }
        refreshZappedUi()

        btnUndoZap.setOnClickListener {
            val undone = tabManager.undoLastZap(tab)
            refreshZappedUi()
            if (undone != null) {
                Toast.makeText(this, "Restored: ${undone.take(48)}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Nothing to undo", Toast.LENGTH_SHORT).show()
            }
        }
        btnManageZaps.setOnClickListener {
            val list = store.getShieldsFor(tab.url).customHideSelectors.reversed()
            if (list.isEmpty()) {
                refreshZappedUi()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("Tap to Restore Element")
                .setItems(list.toTypedArray()) { _, idx ->
                    val sel = list[idx]
                    tabManager.removeZappedSelector(tab, sel)
                    refreshZappedUi()
                    Toast.makeText(this, "Restored: ${sel.take(48)}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Close", null)
                .show()
        }
        btnClearZaps.setOnClickListener {
            val count = tabManager.clearAllZaps(tab)
            refreshZappedUi()
            Toast.makeText(this, "Restored $count zapped element(s)", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    // ---- Tab Switcher Sheet ----
    private fun showTabsSheet() {
        activeWebView?.let { wv ->
            tabManager.currentTab?.let { tabManager.captureThumbnail(it.id, wv) }
        }
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_tabs, null)
        dialog.setContentView(v)

        val rv = v.findViewById<RecyclerView>(R.id.rvTabGrid)
        val tvHeader = v.findViewById<TextView>(R.id.tvTabsHeader)
        val btnUndo = v.findViewById<TextView>(R.id.btnUndoCloseTab)
        val chipAll = v.findViewById<TextView>(R.id.chipTabAll)
        val chipManga = v.findViewById<TextView>(R.id.chipTabManga)
        val chipPrivate = v.findViewById<TextView>(R.id.chipTabPrivate)
        var group = TabGroup.ALL

        lateinit var adapter: TabGridAdapter
        fun refreshGrid() {
            val filtered = when (group) {
                TabGroup.ALL -> tabManager.tabs.toList()
                TabGroup.MANGA -> tabManager.tabs.filter { it.isMangaTab }
                TabGroup.PRIVATE -> tabManager.tabs.filter { it.isPrivate }
            }
            tvHeader.text = "Tabs (${tabManager.tabs.size})"
            btnUndo.visibility = if (store.closedTabs.isNotEmpty()) View.VISIBLE else View.GONE
            adapter.submit(filtered, tabManager.currentTabId)

            listOf(chipAll to TabGroup.ALL, chipManga to TabGroup.MANGA, chipPrivate to TabGroup.PRIVATE).forEach { (tv, g) ->
                val active = group == g
                tv.setBackgroundResource(if (active) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
                tv.setTextColor(if (active) Color.WHITE else getColor(R.color.text_secondary))
            }
        }

        adapter = TabGridAdapter(
            onSelect = { tab ->
                dialog.dismiss()
                tabManager.selectTab(tab.id)?.let { displayTab(it) }
            },
            onClose = { tab ->
                val next = tabManager.closeTab(tab.id)
                next?.let { displayTab(it) }
                refreshGrid()
            }
        )
        rv.layoutManager = GridLayoutManager(this, 2)
        rv.adapter = adapter
        refreshGrid()

        chipAll.setOnClickListener { group = TabGroup.ALL; refreshGrid() }
        chipManga.setOnClickListener { group = TabGroup.MANGA; refreshGrid() }
        chipPrivate.setOnClickListener { group = TabGroup.PRIVATE; refreshGrid() }

        btnUndo.setOnClickListener {
            tabManager.undoCloseTab()?.let { displayTab(it) }
            refreshGrid()
        }

        v.findViewById<View>(R.id.btnCloseAllTabs).setOnClickListener {
            val fresh = tabManager.closeAllTabs()
            displayTab(fresh)
            dialog.dismiss()
        }
        v.findViewById<View>(R.id.btnNewTab).setOnClickListener {
            dialog.dismiss()
            displayTab(tabManager.createTab(BrowserTab.HOME_URL, isPrivate = false))
        }
        v.findViewById<View>(R.id.btnNewPrivateTab).setOnClickListener {
            dialog.dismiss()
            displayTab(tabManager.createTab(BrowserTab.HOME_URL, isPrivate = true))
        }

        dialog.show()
    }

    // ---- Menu Sheet ----
    private fun showMenuSheet() {
        val tab = tabManager.currentTab ?: return
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_menu, null)
        dialog.setContentView(v)

        val ivBm = v.findViewById<ImageView>(R.id.ivMenuBookmark)
        ivBm.setImageResource(if (store.isBookmarked(tab.url)) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline)

        v.findViewById<View>(R.id.menuQuickReader).setOnClickListener {
            dialog.dismiss()
            launchReaderFromCurrentPage(saveOfflineInstead = false)
        }
        v.findViewById<View>(R.id.menuQuickSaveManga).setOnClickListener {
            dialog.dismiss()
            if (tab.isHome) {
                Toast.makeText(this, "Open a manga page first", Toast.LENGTH_SHORT).show()
            } else {
                store.upsertMangaProgress(
                    url = tab.url,
                    title = tab.title,
                    chapterTitle = tab.lastChapterLabel.ifBlank { tab.title },
                    scrollY = activeWebView?.scrollY ?: 0
                )
                tab.isMangaTab = true
                store.saveTabs()
                Toast.makeText(this, "Added to Manga Library!", Toast.LENGTH_SHORT).show()
            }
        }
        v.findViewById<View>(R.id.menuQuickBookmark).setOnClickListener {
            if (!tab.isHome) {
                val added = store.toggleBookmark(tab.title, tab.url)
                ivBm.setImageResource(if (added) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline)
                Toast.makeText(this, if (added) "Bookmarked!" else "Removed bookmark", Toast.LENGTH_SHORT).show()
            }
        }
        v.findViewById<View>(R.id.menuQuickOffline).setOnClickListener {
            dialog.dismiss()
            launchReaderFromCurrentPage(saveOfflineInstead = true)
        }
        v.findViewById<View>(R.id.menuQuickShare).setOnClickListener {
            dialog.dismiss()
            if (!tab.isHome) {
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, tab.url)
                }
                startActivity(Intent.createChooser(i, "Share link"))
            }
        }

        val container = v.findViewById<LinearLayout>(R.id.menuListContainer)
        fun addMenuRow(icon: Int, label: String, tint: Int = R.color.text_primary, action: () -> Unit) {
            val row = layoutInflater.inflate(R.layout.item_simple_row, container, false)
            row.findViewById<ImageView>(R.id.ivRowIcon).apply {
                setImageResource(icon)
                setColorFilter(getColor(tint))
            }
            row.findViewById<TextView>(R.id.tvRowTitle).text = label
            row.findViewById<TextView>(R.id.tvRowSubtitle).visibility = View.GONE
            row.findViewById<View>(R.id.btnRowDelete).visibility = View.GONE
            row.setOnClickListener {
                dialog.dismiss()
                action()
            }
            container.addView(row)
        }

        addMenuRow(
            R.drawable.ic_fullscreen,
            if (isFullscreenBarsHidden) "Exit Fullscreen" else "Enter Fullscreen (Hide Bars)",
            R.color.accent_manga
        ) {
            setFullscreenBarsHidden(!isFullscreenBarsHidden, manual = !isFullscreenBarsHidden)
        }
        addMenuRow(
            R.drawable.ic_scroll,
            if (isBrowserAutoScrolling) "Stop Auto-Scroll" else "Auto-Scroll (or 3-Finger Tap!)",
            R.color.accent_manga
        ) {
            if (isBrowserAutoScrolling) stopBrowserAutoScroll() else startBrowserAutoScroll()
        }
        addMenuRow(
            R.drawable.ic_fit_width,
            "Seamless Webtoon Fit (Remove Gaps): ${if (store.settings.webtoonSeamlessFit) "ON" else "OFF"}",
            R.color.accent_manga
        ) {
            store.settings.webtoonSeamlessFit = !store.settings.webtoonSeamlessFit
            store.saveSettings()
            activeWebView?.evaluateJavascript(
                WebScripts.webtoonSeamlessFitJs(store.settings.webtoonSeamlessFit, store.settings.eagerPreloadImages),
                null
            )
            Toast.makeText(this, "Seamless Fit: ${if (store.settings.webtoonSeamlessFit) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(
            R.drawable.ic_zap,
            "Fix Blank Gaps (Deep Clean Page)",
            R.color.accent_manga
        ) {
            val wv = activeWebView ?: return@addMenuRow
            wv.evaluateJavascript(WebScripts.DEEP_CLEAN_GAPS_JS) { raw ->
                val n = raw?.trim()?.toIntOrNull() ?: 0
                Toast.makeText(this, if (n > 0) "Collapsed $n empty gap boxes!" else "Page already clean!", Toast.LENGTH_SHORT).show()
            }
        }
        addMenuRow(
            R.drawable.ic_invert,
            "Night Invert Colors: ${if (store.settings.browserInvertColors) "ON" else "OFF"}",
            R.color.accent_amber
        ) {
            store.settings.browserInvertColors = !store.settings.browserInvertColors
            store.saveSettings()
            activeWebView?.evaluateJavascript(WebScripts.invertColorsJs(store.settings.browserInvertColors), null)
        }
        addMenuRow(R.drawable.ic_brightness, "Night Dimmer & Blue-Light Filter", R.color.accent_amber) { showDimmerDialog() }
        addMenuRow(R.drawable.ic_expand_less, "Jump to Top of Chapter") {
            activeWebView?.evaluateJavascript("window.scrollTo({top: 0, behavior: 'smooth'});", null)
        }
        addMenuRow(R.drawable.ic_expand_more, "Jump to Bottom of Chapter") {
            activeWebView?.evaluateJavascript("window.scrollTo({top: document.body.scrollHeight, behavior: 'smooth'});", null)
        }
        addMenuRow(R.drawable.ic_plus, "New Tab") { displayTab(tabManager.createTab(BrowserTab.HOME_URL)) }
        addMenuRow(R.drawable.ic_incognito, "New Private Tab", R.color.accent_private) { displayTab(tabManager.createTab(BrowserTab.HOME_URL, isPrivate = true)) }
        addMenuRow(R.drawable.ic_book, "Manga Library", R.color.accent_manga) { showLibrarySheet() }
        addMenuRow(R.drawable.ic_book, "Local Comic Reader (CBZ/CBR/PDF/Folder)", R.color.accent_manga) { showLocalReaderSheet() }
        addMenuRow(
            R.drawable.ic_share,
            "Cloud Sync (Phone ↔ PC): ${if (app.syncEngine.config.enabled && app.syncEngine.isConfigured()) "ON" else "OFF"}",
            if (app.syncEngine.config.enabled && app.syncEngine.isConfigured()) R.color.accent_green else R.color.accent_manga
        ) { showSyncDialog() }
        if (WebtoonAppHelper.isWebtoonUrl(tab.url)) {
            addMenuRow(R.drawable.ic_share, "Open in WEBTOON App", R.color.accent_green) {
                WebtoonAppHelper.openInWebtoonApp(this, tab.url) { loadUrlInCurrentTab(it) }
            }
        }
        addMenuRow(R.drawable.ic_download, "Offline Chapters") { showOfflineDownloadsSheet() }
        addMenuRow(R.drawable.ic_history, "History") { showHistorySheet() }
        addMenuRow(R.drawable.ic_bookmark, "Bookmarks") { showBookmarksSheet() }
        addMenuRow(R.drawable.ic_zap, "Element Zapper (Hide Any Ad)", R.color.accent_shield) {
            if (!tab.isHome) setZapperMode(true)
        }
        addMenuRow(R.drawable.ic_desktop, if (tab.isDesktopMode) "Mobile Site" else "Desktop Site") {
            tab.isDesktopMode = !tab.isDesktopMode
            tabManager.refreshAllWebViewShields()
            activeWebView?.reload()
        }
        addMenuRow(R.drawable.ic_search, "Find in Page") {
            setFullscreenBarsHidden(false, manual = false)
            binding.findBar.visibility = View.VISIBLE
            binding.etFindQuery.requestFocus()
            showKeyboard(binding.etFindQuery)
        }
        addMenuRow(R.drawable.ic_settings, "Settings") { showSettingsDialog() }

        dialog.show()
    }

    // ---- Manga Library Sheet (Unified Online + WEBTOON App + Local Reader) ----
    private fun showLibrarySheet() {
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_list_modal, null)
        dialog.setContentView(v)

        v.findViewById<TextView>(R.id.tvModalTitle).text = "Manga Library"
        val btnAction = v.findViewById<TextView>(R.id.btnModalAction)
        btnAction.visibility = View.VISIBLE
        btnAction.text = "+ Add"
        val etSearch = v.findViewById<EditText>(R.id.etModalSearch)
        etSearch.visibility = View.VISIBLE
        etSearch.hint = "Search your library..."
        val chipScroll = v.findViewById<View>(R.id.chipScroll)
        chipScroll.visibility = View.VISIBLE
        val chipRow = v.findViewById<LinearLayout>(R.id.chipRow)
        val rv = v.findViewById<RecyclerView>(R.id.rvModalList)
        val tvEmpty = v.findViewById<TextView>(R.id.tvModalEmpty)

        var filterStatus: ReadingStatus? = null
        var onlyFav = false
        var query = ""

        lateinit var adapter: MangaLibraryAdapter
        fun refresh() {
            val list = store.library.filter { item ->
                val matchQ = query.isBlank() || item.title.contains(query, true) || item.lastChapterTitle.contains(query, true)
                val matchS = if (onlyFav) item.isFavorite else (filterStatus == null || item.status == filterStatus)
                matchQ && matchS
            }.sortedByDescending { it.lastReadTime }
            adapter.submit(list)
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            tvEmpty.text = "No manga saved yet.\nTap Reader or 'Track' on any manga page — or tap Local Files for CBZ/CBR/PDF!"
        }

        fun buildChips() {
            chipRow.removeAllViews()
            val specs = listOf<Pair<String, () -> Unit>>(
                "All" to { filterStatus = null; onlyFav = false },
                "Local (${store.localComics.size})" to {
                    dialog.dismiss()
                    showLocalReaderSheet()
                },
                "Reading" to { filterStatus = ReadingStatus.READING; onlyFav = false },
                "Plan" to { filterStatus = ReadingStatus.PLAN_TO_READ; onlyFav = false },
                "Done" to { filterStatus = ReadingStatus.COMPLETED; onlyFav = false },
                "Favorites" to { filterStatus = null; onlyFav = true }
            )
            specs.forEach { (label, onClick) ->
                val tv = TextView(this).apply {
                    text = label
                    textSize = 12f
                    setPadding(32, 14, 32, 14)
                    val isSelected = (label == "All" && filterStatus == null && !onlyFav) ||
                        (label == "Favorites" && onlyFav) ||
                        (label == "Reading" && filterStatus == ReadingStatus.READING) ||
                        (label == "Plan" && filterStatus == ReadingStatus.PLAN_TO_READ) ||
                        (label == "Done" && filterStatus == ReadingStatus.COMPLETED)
                    setBackgroundResource(if (isSelected) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
                    setTextColor(if (isSelected) Color.WHITE else getColor(R.color.text_secondary))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 14 }
                    setOnClickListener {
                        onClick()
                        if (!label.startsWith("Local")) {
                            buildChips()
                            refresh()
                        }
                    }
                }
                chipRow.addView(tv)
            }
        }

        fun openInBrowser(url: String) {
            val tab = tabManager.createTab(url, isPrivate = false, switchTo = true)
            tab.isMangaTab = true
            displayTab(tab)
        }

        adapter = MangaLibraryAdapter(
            onClick = { item ->
                dialog.dismiss()
                val url = item.lastReadUrl.ifBlank { item.sourceUrl }
                if (store.settings.openWebtoonInApp && WebtoonAppHelper.isWebtoonUrl(url)) {
                    WebtoonAppHelper.openInWebtoonApp(this, url) { openInBrowser(it) }
                } else {
                    openInBrowser(url)
                }
            },
            onFavToggle = { item ->
                item.isFavorite = !item.isFavorite
                store.saveLibrary()
                refresh()
            },
            onDelete = { item ->
                store.library.remove(item)
                store.saveLibrary()
                refresh()
                refreshHomeDashboard()
            },
            onLongClick = { item ->
                val url = item.lastReadUrl.ifBlank { item.sourceUrl }
                val isWt = WebtoonAppHelper.isWebtoonUrl(url)
                val opts = mutableListOf<String>()
                if (isWt) opts.add("Open in WEBTOON App")
                opts.add("Open in KuroShield Browser")
                opts.add("Change Reading Status")
                opts.add("Remove from Library")
                AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(opts.toTypedArray()) { _, idx ->
                        when (opts[idx]) {
                            "Open in WEBTOON App" -> {
                                dialog.dismiss()
                                WebtoonAppHelper.openInWebtoonApp(this, url) { openInBrowser(it) }
                            }
                            "Open in KuroShield Browser" -> {
                                dialog.dismiss()
                                openInBrowser(url)
                            }
                            "Change Reading Status" -> {
                                val statuses = ReadingStatus.values()
                                AlertDialog.Builder(this)
                                    .setTitle("${item.title} — Status")
                                    .setItems(statuses.map { it.label }.toTypedArray()) { _, i ->
                                        item.status = statuses[i]
                                        store.saveLibrary()
                                        refresh()
                                    }.show()
                            }
                            "Remove from Library" -> {
                                store.library.remove(item)
                                store.saveLibrary()
                                refresh()
                                refreshHomeDashboard()
                            }
                        }
                    }.show()
            }
        )
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        buildChips()
        refresh()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString().orEmpty()
                refresh()
            }
        })

        btnAction.setOnClickListener {
            val cur = tabManager.currentTab
            if (cur != null && !cur.isHome) {
                store.upsertMangaProgress(cur.url, cur.title, cur.lastChapterLabel.ifBlank { cur.title })
                refresh()
                val note = if (WebtoonAppHelper.isWebtoonUrl(cur.url) && store.settings.openWebtoonInApp) {
                    "Added! Tapping it opens in WEBTOON app."
                } else {
                    "Added current page to Library!"
                }
                Toast.makeText(this, note, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Open a manga website first to track it", Toast.LENGTH_SHORT).show()
            }
        }

        dialog.show()
    }

    // ---- Kuro Reader-Style Local Comic Shelf (Android) ----
    private fun showMappedFoldersDialog(onChanged: () -> Unit) {
        val roots = store.localLibraryRoots.toList()
        if (roots.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Mapped Library Folders")
                .setMessage("No library folder mapped yet. Tap 'Add Folder' to map your Manga / Manhwa folder once — all series and chapters will show up automatically!")
                .setPositiveButton("Add Folder") { _, _ -> pickLibraryRootFolder.launch(null) }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val names = roots.map { "📁 ${it.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Mapped Folders (Tap to Unmap)")
            .setItems(names) { _, idx ->
                val r = roots[idx]
                AlertDialog.Builder(this)
                    .setTitle("Unmap '${r.name}'?")
                    .setMessage("This removes the mapped folder from KuroShield's shelf. Your original files will NOT be deleted.")
                    .setPositiveButton("Unmap") { _, _ ->
                        app.localComicEngine.unmapLibraryFolder(r.uriString)
                        onChanged()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setPositiveButton("Add Folder") { _, _ -> pickLibraryRootFolder.launch(null) }
            .setNeutralButton("Rescan All") { _, _ ->
                Toast.makeText(this, "Rescanning mapped folders...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val res = app.localComicEngine.rescanAllLibraryFolders()
                    app.syncEngine.reconcileRemoteLocalSeries()
                    onChanged()
                    Toast.makeText(
                        this@MainActivity,
                        res.error ?: "Rescanned! Added ${res.addedCount} new • ${res.totalSeries} series",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun handleLocalLibGistSync(isPush: Boolean, onChanged: () -> Unit) {
        if (!app.syncEngine.isConfigured()) {
            Toast.makeText(this, "Set your GitHub Token & Gist ID in Sync first!", Toast.LENGTH_LONG).show()
            showSyncDialog()
            return
        }
        Toast.makeText(
            this,
            if (isPush) "Pushing Local Library to Gist..." else "Pulling Local Library from Gist...",
            Toast.LENGTH_SHORT
        ).show()
        lifecycleScope.launch {
            val res = if (isPush) app.syncEngine.pushLocalLibrary(silent = false)
            else app.syncEngine.pullLocalLibrary(silent = false)
            res.onSuccess { msg ->
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                refreshHomeDashboard()
                onChanged()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, err.message ?: "Sync failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showRemoteLocalSeriesDialog(rs: com.kuroshield.browser.data.RemoteLocalSeries, onChanged: () -> Unit) {
        val resumeLine = if (rs.lastChapterTitle.isNotBlank()) {
            val pgInfo = if (rs.totalPages > 0) " (page ${rs.lastPageIndex + 1}/${rs.totalPages})" else " (page ${rs.lastPageIndex + 1})"
            "Last read on ${rs.fromDevice}: ${rs.lastChapterTitle}$pgInfo\n\n"
        } else {
            "Synced from ${rs.fromDevice}\n\n"
        }
        val chPreview = if (rs.chapters.isNotEmpty()) {
            val lines = rs.chapters.take(15).mapIndexed { i, ch -> "${i + 1}. ${ch.title}" }.joinToString("\n")
            val more = if (rs.chapters.size > 15) "\n…and ${rs.chapters.size - 15} more" else ""
            "\nChapters (${rs.chapterCount}):\n$lines$more"
        } else ""
        AlertDialog.Builder(this)
            .setTitle("☁ ${rs.title}")
            .setMessage(
                "${resumeLine}Files aren't on this phone yet. GitHub Gist syncs your library index, chapter list, and exact page progress (encrypted) — it cannot store large CBZ/image archives.\n\nCopy the same series folder or CBZ files into your mapped folder once (USB, Quick Share, Syncthing, or Drive) and tap Rescan to match automatically.$chPreview"
            )
            .setPositiveButton("↻ Rescan Folders") { _, _ ->
                if (store.localLibraryRoots.isEmpty()) {
                    pickLibraryRootFolder.launch(null)
                } else {
                    lifecycleScope.launch {
                        val res = app.localComicEngine.rescanAllLibraryFolders()
                        app.syncEngine.reconcileRemoteLocalSeries()
                        onChanged()
                        Toast.makeText(
                            this@MainActivity,
                            res.error ?: "Added ${res.addedCount} new • ${res.totalSeries} series",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNeutralButton("Dismiss") { _, _ ->
                store.remoteLocalSeries.removeAll { it.normKey == rs.normKey }
                store.saveRemoteLocalSeries()
                onChanged()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun promptImportLocalComic(onChanged: () -> Unit = { localShelfRefreshCallback?.invoke() }) {
        val options = mutableListOf(
            "Map Whole Library Folder (Auto-Scan Series)",
            "Open Comic File (CBZ / ZIP / CBR / CBT / EPUB / PDF)",
            "Open Single Image Folder (Natural-Sorted)",
            "Select Multiple Images",
            "↑ Push Local Library to Gist",
            "↓ Pull Local Library from Gist"
        )
        if (store.localLibraryRoots.isNotEmpty()) {
            options.add("Rescan Mapped Library Folders")
            options.add("Manage Mapped Folders (${store.localLibraryRoots.size})")
        }
        AlertDialog.Builder(this)
            .setTitle("Local Library & Import")
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> pickLibraryRootFolder.launch(null)
                    1 -> pickLocalComicFile.launch(arrayOf("*/*"))
                    2 -> pickLocalComicFolder.launch(null)
                    3 -> pickLocalComicImages.launch(arrayOf("image/*"))
                    4 -> handleLocalLibGistSync(isPush = true, onChanged = onChanged)
                    5 -> handleLocalLibGistSync(isPush = false, onChanged = onChanged)
                    6 -> {
                        Toast.makeText(this, "Rescanning library...", Toast.LENGTH_SHORT).show()
                        lifecycleScope.launch {
                            val res = app.localComicEngine.rescanAllLibraryFolders()
                            app.syncEngine.reconcileRemoteLocalSeries()
                            onChanged()
                            Toast.makeText(
                                this@MainActivity,
                                res.error ?: "Added ${res.addedCount} new • ${res.totalSeries} series",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    7 -> showMappedFoldersDialog(onChanged)
                }
            }
            .show()
    }

    private fun showLocalReaderSheet() {
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_list_modal, null)
        dialog.setContentView(v)

        val tvTitle = v.findViewById<TextView>(R.id.tvModalTitle)
        val btnImport = v.findViewById<TextView>(R.id.btnModalAction)
        btnImport.visibility = View.VISIBLE
        btnImport.text = "+ Folder / File"
        val etSearch = v.findViewById<EditText>(R.id.etModalSearch)
        etSearch.visibility = View.VISIBLE
        etSearch.hint = "Search series, CBZ, CBR, EPUB, PDF, folders..."
        val chipScroll = v.findViewById<View>(R.id.chipScroll)
        chipScroll.visibility = View.VISIBLE
        val chipRow = v.findViewById<LinearLayout>(R.id.chipRow)
        val rv = v.findViewById<RecyclerView>(R.id.rvModalList)
        val tvEmpty = v.findViewById<TextView>(R.id.tvModalEmpty)

        var q = ""
        lateinit var adapter: LocalComicAdapter
        val cloudByKey = linkedMapOf<String, com.kuroshield.browser.data.RemoteLocalSeries>()

        fun openEntry(comic: LocalComic, fromStart: Boolean) {
            dialog.dismiss()
            Toast.makeText(this, "Loading ${comic.title}...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val res = app.localComicEngine.openComic(comic, startFromBeginning = fromStart)
                if (res.chapter != null) {
                    ReaderSession.currentChapter = res.chapter
                    startActivity(Intent(this@MainActivity, MangaReaderActivity::class.java))
                } else {
                    Toast.makeText(this@MainActivity, res.error ?: "Could not open comic", Toast.LENGTH_LONG).show()
                }
            }
        }

        fun openSeriesPicker(seriesRep: LocalComic) {
            val chapters = app.localComicEngine.chaptersForSeries(seriesRep)
            if (chapters.size <= 1) {
                openEntry(seriesRep, fromStart = false)
                return
            }
            val defaultCh = chapters.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0L } ?: chapters.first()
            val labels = chapters.mapIndexed { idx, ch ->
                val tag = if (ch.id == defaultCh.id && ch.lastReadAt > 0L) "  ★ Resume" else ""
                "${idx + 1}. ${ch.title} (${ch.format})$tag"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("${seriesRep.seriesTitle.ifBlank { seriesRep.title }} (${chapters.size} ch)")
                .setItems(labels) { _, which ->
                    openEntry(chapters[which], fromStart = false)
                }
                .setPositiveButton("Resume: ${defaultCh.title.take(18)}") { _, _ ->
                    openEntry(defaultCh, fromStart = false)
                }
                .setNegativeButton("Close", null)
                .show()
        }

        lateinit var refreshFn: () -> Unit
        fun rebuildActionChips() {
            chipRow.removeAllViews()
            val specs = mutableListOf<Pair<String, () -> Unit>>(
                "↑ Push Gist" to { handleLocalLibGistSync(isPush = true) { refreshFn() } },
                "↓ Pull Gist" to { handleLocalLibGistSync(isPush = false) { refreshFn() } }
            )
            if (store.localLibraryRoots.isNotEmpty()) {
                specs.add("↻ Rescan" to {
                    Toast.makeText(this, "Rescanning library...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = app.localComicEngine.rescanAllLibraryFolders()
                        app.syncEngine.reconcileRemoteLocalSeries()
                        refreshFn()
                        Toast.makeText(
                            this@MainActivity,
                            res.error ?: "Added ${res.addedCount} new • ${res.totalSeries} series",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                })
                specs.add("Folders (${store.localLibraryRoots.size})" to { showMappedFoldersDialog { refreshFn() } })
            }
            specs.forEach { (label, onClick) ->
                val isGist = label.contains("Gist")
                val tv = TextView(this).apply {
                    text = label
                    textSize = 12f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(getColor(if (isGist) R.color.accent_green else R.color.text_primary))
                    setBackgroundResource(if (isGist) R.drawable.bg_chip_active else R.drawable.bg_chip_inactive)
                    setTextColor(if (isGist) Color.WHITE else getColor(R.color.text_primary))
                    setPadding(32, 14, 32, 14)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = 14 }
                    setOnClickListener { onClick() }
                }
                chipRow.addView(tv)
            }
        }

        refreshFn = {
            rebuildActionChips()
            val rootCount = store.localLibraryRoots.size
            val cloudCount = store.remoteLocalSeries.size
            val suffix = if (cloudCount > 0) " • $cloudCount cloud" else ""
            tvTitle.text = if (rootCount > 0) "Local Library ($rootCount folder${if (rootCount > 1) "s" else ""}$suffix)" else "Local Reader"
            val filtered = store.localComics.filter {
                q.isBlank() || it.title.contains(q, true) || it.seriesTitle.contains(q, true) || it.format.contains(q, true)
            }
            // Group mapped multi-chapter series cleanly into one shelf row (just like YACReader / Koodo Reader!)
            val grouped = linkedMapOf<String, MutableList<LocalComic>>()
            for (c in filtered) {
                val key = if (c.seriesTitle.isNotBlank() && c.rootFolderUri.isNotBlank()) {
                    "SERIES:${c.rootFolderUri}|${c.seriesTitle.lowercase(Locale.US)}"
                } else {
                    "SINGLE:${c.id}"
                }
                grouped.getOrPut(key) { mutableListOf() }.add(c)
            }
            val displayList = grouped.values.map { group ->
                if (group.size == 1) {
                    group.first()
                } else {
                    val sorted = group.sortedWith { a, b -> com.kuroshield.browser.reader.LocalComicEngine.NaturalOrder.compare(a.title, b.title) }
                    sorted.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0L } ?: sorted.first()
                }
            }.sortedByDescending { it.lastReadAt }.toMutableList()

            cloudByKey.clear()
            store.remoteLocalSeries.filter {
                q.isBlank() || it.title.contains(q, true) || it.lastChapterTitle.contains(q, true)
            }.forEach { rs ->
                val uri = "cloud://${rs.normKey}"
                cloudByKey[uri] = rs
                displayList.add(
                    LocalComic(
                        id = "cloud_${rs.normKey}",
                        title = rs.lastChapterTitle.ifBlank { rs.title },
                        uriString = uri,
                        format = "CLOUD",
                        pageCount = rs.chapterCount,
                        lastPageIndex = rs.lastPageIndex,
                        seriesTitle = rs.title,
                        rootFolderUri = rs.fromDevice,
                        lastReadAt = rs.lastReadAt
                    )
                )
            }

            adapter.submit(displayList)
            tvEmpty.visibility = if (displayList.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (displayList.isEmpty()) View.GONE else View.VISIBLE
            tvEmpty.text = "No local comics yet.\nTap '+ Folder / File' → 'Map Whole Library Folder' or tap '↓ Pull Gist' to sync your library index & reading progress from PC!\n\nSupports CBZ, ZIP, CBR (RAR4), CBT/TAR, EPUB, PDF & image folders."
        }
        localShelfRefreshCallback = { runOnUiThread { refreshFn() } }
        dialog.setOnDismissListener { localShelfRefreshCallback = null }

        adapter = LocalComicAdapter(
            onClick = { comic ->
                if (comic.format == "CLOUD") {
                    cloudByKey[comic.uriString]?.let { showRemoteLocalSeriesDialog(it) { refreshFn() } }
                    return@LocalComicAdapter
                }
                val chs = app.localComicEngine.chaptersForSeries(comic)
                if (chs.size > 1) openSeriesPicker(comic) else openEntry(comic, fromStart = false)
            },
            onDelete = { comic ->
                if (comic.format == "CLOUD") {
                    val rs = cloudByKey[comic.uriString]
                    if (rs != null) {
                        store.remoteLocalSeries.removeAll { it.normKey == rs.normKey }
                        store.saveRemoteLocalSeries()
                        refreshFn()
                    }
                    return@LocalComicAdapter
                }
                AlertDialog.Builder(this)
                    .setTitle("Remove from Shelf?")
                    .setMessage("Remove \"${comic.title}\" from KuroShield Local Reader? (Your original file won't be deleted unless it was imported from a temporary Open-With link.)")
                    .setPositiveButton("Remove") { _, _ ->
                        app.localComicEngine.deleteComic(comic)
                        refreshFn()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            },
            onLongClick = { comic ->
                if (comic.format == "CLOUD") {
                    cloudByKey[comic.uriString]?.let { showRemoteLocalSeriesDialog(it) { refreshFn() } }
                    return@LocalComicAdapter
                }
                val chs = app.localComicEngine.chaptersForSeries(comic)
                val opts = mutableListOf("Resume Reading", "Start from Page 1", "Reset Progress", "Remove from Shelf")
                if (chs.size > 1) opts.add(0, "Pick Chapter (${chs.size})")
                AlertDialog.Builder(this)
                    .setTitle("${comic.seriesTitle.ifBlank { comic.title }} (${comic.format})")
                    .setItems(opts.toTypedArray()) { _, which ->
                        val offset = if (chs.size > 1) 1 else 0
                        when {
                            chs.size > 1 && which == 0 -> openSeriesPicker(comic)
                            which == offset -> openEntry(comic, fromStart = false)
                            which == offset + 1 -> openEntry(comic, fromStart = true)
                            which == offset + 2 -> {
                                comic.lastPageIndex = 0
                                store.saveLocalComics()
                                refreshFn()
                            }
                            which == offset + 3 -> {
                                app.localComicEngine.deleteComic(comic)
                                refreshFn()
                            }
                        }
                    }.show()
            }
        )
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        refreshFn()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                q = s?.toString().orEmpty()
                refreshFn()
            }
        })
        btnImport.setOnClickListener { promptImportLocalComic { refreshFn() } }
        dialog.show()
    }

    // ---- History Sheet ----
    private fun showHistorySheet() {
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_list_modal, null)
        dialog.setContentView(v)
        v.findViewById<TextView>(R.id.tvModalTitle).text = "History"
        val btnClear = v.findViewById<TextView>(R.id.btnModalAction)
        btnClear.visibility = View.VISIBLE
        btnClear.text = "Clear All"
        val rv = v.findViewById<RecyclerView>(R.id.rvModalList)
        val tvEmpty = v.findViewById<TextView>(R.id.tvModalEmpty)
        val etSearch = v.findViewById<EditText>(R.id.etModalSearch)
        etSearch.visibility = View.VISIBLE
        etSearch.hint = "Search history..."

        var q = ""
        lateinit var adapter: SimpleRowAdapter
        fun refresh() {
            val list = store.history.filter {
                q.isBlank() || it.title.contains(q, true) || it.url.contains(q, true)
            }
            adapter.submit(list.map { Triple(it.title, it.url, if (it.isManga) R.drawable.ic_book else R.drawable.ic_history) })
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            tvEmpty.text = "No browsing history yet."
        }
        adapter = SimpleRowAdapter(
            showDelete = true,
            onClick = { item -> dialog.dismiss(); loadUrlInCurrentTab(item.second) },
            onDelete = { item ->
                store.history.removeAll { it.url == item.second }
                store.saveHistory()
                refresh()
            }
        )
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        refresh()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                q = s?.toString().orEmpty()
                refresh()
            }
        })
        btnClear.setOnClickListener {
            store.clearAllHistory()
            refresh()
        }
        dialog.show()
    }

    // ---- Bookmarks Sheet ----
    private fun showBookmarksSheet() {
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_list_modal, null)
        dialog.setContentView(v)
        v.findViewById<TextView>(R.id.tvModalTitle).text = "Bookmarks"
        val btnAdd = v.findViewById<TextView>(R.id.btnModalAction)
        btnAdd.visibility = View.VISIBLE
        btnAdd.text = "+ Add"
        val rv = v.findViewById<RecyclerView>(R.id.rvModalList)
        val tvEmpty = v.findViewById<TextView>(R.id.tvModalEmpty)

        lateinit var adapter: SimpleRowAdapter
        fun refresh() {
            val list = store.bookmarks
            adapter.submit(list.map { Triple(it.title, it.url, R.drawable.ic_bookmark) })
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        }
        adapter = SimpleRowAdapter(
            showDelete = true,
            onClick = { item -> dialog.dismiss(); loadUrlInCurrentTab(item.second) },
            onDelete = { item ->
                store.bookmarks.removeAll { it.url == item.second }
                store.saveBookmarks()
                refresh()
                refreshHomeDashboard()
            }
        )
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        refresh()

        btnAdd.setOnClickListener {
            dialog.dismiss()
            showAddBookmarkDialog()
        }
        dialog.show()
    }

    // ---- Offline Downloads Sheet ----
    private fun showOfflineDownloadsSheet() {
        val dialog = BottomSheetDialog(this)
        val v = layoutInflater.inflate(R.layout.sheet_list_modal, null)
        dialog.setContentView(v)
        v.findViewById<TextView>(R.id.tvModalTitle).text = "Offline Chapters"
        val rv = v.findViewById<RecyclerView>(R.id.rvModalList)
        val tvEmpty = v.findViewById<TextView>(R.id.tvModalEmpty)

        lateinit var adapter: SimpleRowAdapter
        fun refresh() {
            val list = store.offlineChapters
            adapter.submit(list.map { ch ->
                val mb = String.format(Locale.US, "%.1f MB", ch.downloadedBytes / (1024.0 * 1024.0))
                val status = if (ch.isComplete) "${ch.imagePaths.size} pages • $mb" else "Downloading..."
                Triple("${ch.mangaTitle} — ${ch.chapterTitle}", status, R.drawable.ic_download)
            })
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            tvEmpty.text = "No offline chapters saved yet.\nOpen any manga chapter & tap Save Ch.!"
        }
        adapter = SimpleRowAdapter(
            showDelete = true,
            onClick = { item ->
                val ch = store.offlineChapters.firstOrNull { "${it.mangaTitle} — ${it.chapterTitle}" == item.first }
                if (ch != null && ch.imagePaths.isNotEmpty()) {
                    dialog.dismiss()
                    ReaderSession.currentChapter = ExtractedChapter(
                        sourceUrl = ch.sourceUrl,
                        chapterTitle = ch.chapterTitle,
                        mangaTitle = ch.mangaTitle,
                        coverUrl = ch.coverUrl,
                        imageUrls = ch.imagePaths,
                        prevChapterUrl = ch.prevChapterUrl,
                        nextChapterUrl = ch.nextChapterUrl,
                        isOffline = true,
                        offlineChapterId = ch.id
                    )
                    startActivity(Intent(this, MangaReaderActivity::class.java))
                }
            },
            onDelete = { item ->
                val ch = store.offlineChapters.firstOrNull { "${it.mangaTitle} — ${it.chapterTitle}" == item.first }
                if (ch != null) {
                    store.deleteOfflineChapter(ch)
                    refresh()
                }
            }
        )
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        refresh()
        dialog.show()
    }

    private fun showAddBookmarkDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 20, 50, 10)
        }
        val etTitle = EditText(this).apply { hint = "Shortcut Name" }
        val etUrl = EditText(this).apply { hint = "https://..." }
        val cur = tabManager.currentTab
        if (cur != null && !cur.isHome) {
            etTitle.setText(cur.title)
            etUrl.setText(cur.url)
        }
        box.addView(etTitle)
        box.addView(etUrl)
        AlertDialog.Builder(this)
            .setTitle("Add Quick Access / Bookmark")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val t = etTitle.text.toString().trim()
                val u = toNavigableUrl(etUrl.text.toString().trim())
                if (u.isNotBlank()) {
                    store.bookmarks.add(0, Bookmark(title = t.ifBlank { store.domainOf(u) }, url = u))
                    store.saveBookmarks()
                    refreshHomeDashboard()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDimmerDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(54, 24, 54, 16)
        }
        val tvDim = TextView(this).apply {
            text = "Extra Dark Dimmer: ${(store.settings.dimmerAlpha * 100).toInt()}%"
            setTextColor(getColor(R.color.text_primary))
        }
        val sbDim = SeekBar(this).apply {
            max = 75
            progress = (store.settings.dimmerAlpha * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    store.settings.dimmerAlpha = p / 100f
                    tvDim.text = "Extra Dark Dimmer: $p%"
                    applyGlobalVisualOverlays()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { store.saveSettings() }
            })
        }
        val tvWarm = TextView(this).apply {
            text = "Blue-Light Warmth: ${(store.settings.warmthAlpha * 100).toInt()}%"
            setTextColor(getColor(R.color.text_primary))
            setPadding(0, 24, 0, 0)
        }
        val sbWarm = SeekBar(this).apply {
            max = 45
            progress = (store.settings.warmthAlpha * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    store.settings.warmthAlpha = p / 100f
                    tvWarm.text = "Blue-Light Warmth: $p%"
                    applyGlobalVisualOverlays()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { store.saveSettings() }
            })
        }
        box.addView(tvDim); box.addView(sbDim); box.addView(tvWarm); box.addView(sbWarm)
        AlertDialog.Builder(this)
            .setTitle("Night Reading Filter")
            .setView(box)
            .setPositiveButton("Done", null)
            .setNeutralButton("Reset") { _, _ ->
                store.settings.dimmerAlpha = 0f
                store.settings.warmthAlpha = 0f
                store.saveSettings()
                applyGlobalVisualOverlays()
            }
            .show()
    }

    private fun showSettingsDialog() {
        val engines = SearchEngine.values()
        val items = arrayOf(
            "Search Engine: ${store.settings.searchEngine.label}",
            "True Fullscreen (Hide Status/Nav Bars): ${if (store.settings.fullscreenEnabled) "ON" else "OFF"}",
            "Auto-Hide Bars on Scroll: ${if (store.settings.autoHideBarsOnScroll) "ON" else "OFF"}",
            "3-Finger Tap Auto-Scroll: ${if (store.settings.tripleFingerAutoScroll) "ON" else "OFF"}",
            "Volume Keys Scroll Web Page: ${if (store.settings.browserVolumeKeysScroll) "ON" else "OFF"}",
            "Seamless Webtoon Fit (Collapse Gaps): ${if (store.settings.webtoonSeamlessFit) "ON" else "OFF"}",
            "Bottom Chapter Progress Bar: ${if (store.settings.showChapterProgressBar) "ON" else "OFF"}",
            "Hide ALL Buttons in Fullscreen: ${if (store.settings.hideButtonsCompletelyInFullscreen) "ON" else "OFF"}",
            "Eager Panel Preload (Fewer Gaps): ${if (store.settings.eagerPreloadImages) "ON" else "OFF"}",
            "Open WEBTOON Library Items in App: ${if (store.settings.openWebtoonInApp) "ON" else "OFF"}",
            "Restore Open Tabs on Restart: ${if (store.settings.restoreTabsOnStart) "ON" else "OFF"}",
            "Clear Browsing History & Cookies",
            "Clear Manga Image Cache",
            "About KuroShield v1.8 (Local Reader + WEBTOON App)"
        )
        val sessionMins = ((System.currentTimeMillis() - sessionStartMs) / 60_000L).toInt()
        AlertDialog.Builder(this)
            .setTitle("Settings • Session: ${sessionMins}m")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("Default Search Engine")
                        .setItems(engines.map { it.label }.toTypedArray()) { _, i ->
                            store.settings.searchEngine = engines[i]
                            store.saveSettings()
                        }.show()
                    1 -> { store.settings.fullscreenEnabled = !store.settings.fullscreenEnabled; store.saveSettings() }
                    2 -> { store.settings.autoHideBarsOnScroll = !store.settings.autoHideBarsOnScroll; store.saveSettings() }
                    3 -> { store.settings.tripleFingerAutoScroll = !store.settings.tripleFingerAutoScroll; store.saveSettings() }
                    4 -> { store.settings.browserVolumeKeysScroll = !store.settings.browserVolumeKeysScroll; store.saveSettings() }
                    5 -> {
                        store.settings.webtoonSeamlessFit = !store.settings.webtoonSeamlessFit
                        store.saveSettings()
                        activeWebView?.evaluateJavascript(
                            WebScripts.webtoonSeamlessFitJs(store.settings.webtoonSeamlessFit, store.settings.eagerPreloadImages),
                            null
                        )
                    }
                    6 -> {
                        store.settings.showChapterProgressBar = !store.settings.showChapterProgressBar
                        store.saveSettings()
                        binding.readingProgressBar.visibility = if (store.settings.showChapterProgressBar && tabManager.currentTab?.isHome == false) View.VISIBLE else View.GONE
                    }
                    7 -> {
                        store.settings.hideButtonsCompletelyInFullscreen = !store.settings.hideButtonsCompletelyInFullscreen
                        store.saveSettings()
                        Toast.makeText(
                            this,
                            if (store.settings.hideButtonsCompletelyInFullscreen) "Pure Fullscreen ON — tap right corner for buttons" else "Show scroll buttons in fullscreen",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    8 -> {
                        store.settings.eagerPreloadImages = !store.settings.eagerPreloadImages
                        store.saveSettings()
                        Toast.makeText(this, "Eager Panel Preload: ${if (store.settings.eagerPreloadImages) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
                    }
                    9 -> {
                        store.settings.openWebtoonInApp = !store.settings.openWebtoonInApp
                        store.saveSettings()
                        Toast.makeText(
                            this,
                            if (store.settings.openWebtoonInApp) "WEBTOON library items open in WEBTOON app" else "WEBTOON library items open in KuroShield browser",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    10 -> {
                        store.settings.restoreTabsOnStart = !store.settings.restoreTabsOnStart
                        store.saveSettings()
                    }
                    11 -> {
                        store.clearAllHistory()
                        store.clearAllScrollPositions()
                        CookieManager.getInstance().removeAllCookies(null)
                        WebStorage.getInstance().deleteAllData()
                        Toast.makeText(this, "Cleared local browsing data", Toast.LENGTH_SHORT).show()
                    }
                    12 -> {
                        app.imageLoader.clearDiskCache()
                        Toast.makeText(this, "Image cache cleared", Toast.LENGTH_SHORT).show()
                    }
                    13 -> AlertDialog.Builder(this)
                        .setTitle("KuroShield v1.8.7")
                        .setMessage("Zero-UI fullscreen manga browser with Brave/uBlock ad blocking, Kuro Reader-style Local Comic Reader, WEBTOON App handoff, and optional encrypted Phone ↔ PC Sync.\n\n• Cloud Sync: Private GitHub Gist + AES-256-GCM (default every 10 mins, configurable; works on 4G/5G & hotspot)\n• Local formats: CBZ, ZIP, CBR (RAR4), CBT/TAR, EPUB, PDF, Image Folders & loose images\n• Tap WEBTOON items in your Library to launch the official WEBTOON app\n• Reading session: ${sessionMins}m\n• ${adBlock.ruleCount} active blocking rules • ${store.settings.totalBlockedAllTime} total blocked")
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Sync Settings") { _, _ -> showSyncDialog() }
                        .show()
                }
            }.show()
    }

    // ---- Encrypted Phone <-> PC Sync Dialog (Private GitHub Gist) ----
    private fun showSyncDialog() {
        val cfg = app.syncEngine.config
        val scroll = android.widget.ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(52, 24, 52, 16)
        }
        scroll.addView(box)

        val tvStatus = TextView(this).apply {
            text = "Status: ${app.syncEngine.statusMessage}\nMode: Works on 4G/5G mobile data, hotspot & Wi-Fi (no home Wi-Fi needed)"
            textSize = 12.5f
            setTextColor(getColor(if (cfg.enabled && app.syncEngine.isConfigured()) R.color.accent_green else R.color.text_secondary))
            setPadding(0, 0, 0, 18)
        }
        val etToken = EditText(this).apply {
            hint = "GitHub Token (needs 'gist' permission)"
            setText(cfg.token)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val etGistId = EditText(this).apply {
            hint = "Secret Gist ID (leave blank to auto-create)"
            setText(cfg.gistId)
        }
        val etPass = EditText(this).apply {
            hint = "Encryption Passphrase (optional, AES-256)"
            setText(cfg.passphrase)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val intervalOptions = listOf(1, 5, 10, 15, 30, 60)
        var selectedIntervalMin = if (cfg.syncIntervalMinutes in intervalOptions) cfg.syncIntervalMinutes else 10
        val btnInterval = MaterialButton(this).apply {
            text = "Sync Interval: Every $selectedIntervalMin min"
            textSize = 12f
        }
        val swEnabled = MaterialSwitch(this).apply {
            text = "Enable Auto-Sync (every $selectedIntervalMin min while open)"
            isChecked = cfg.enabled
            setPadding(0, 14, 0, 6)
        }
        btnInterval.setOnClickListener {
            val labels = intervalOptions.map { if (it == 1) "Every 1 minute" else "Every $it minutes" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Choose Sync Interval")
                .setItems(labels) { _, idx ->
                    selectedIntervalMin = intervalOptions[idx]
                    btnInterval.text = "Sync Interval: Every $selectedIntervalMin min"
                    swEnabled.text = "Enable Auto-Sync (every $selectedIntervalMin min while open)"
                }.show()
        }
        val swMirror = MaterialSwitch(this).apply {
            text = "Live Mirror Open Tabs & Active Page"
            isChecked = cfg.liveMirrorTabs
            setPadding(0, 6, 0, 6)
        }
        val swLib = MaterialSwitch(this).apply {
            text = "Sync Manga Library & Reading Progress"
            isChecked = cfg.syncLibrary
            setPadding(0, 6, 0, 6)
        }
        val swBm = MaterialSwitch(this).apply {
            text = "Sync Bookmarks & Scroll Positions"
            isChecked = cfg.syncBookmarks
            setPadding(0, 6, 0, 12)
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCreate = MaterialButton(this).apply {
            text = "Create Gist"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
        }
        val btnCopy = MaterialButton(this).apply {
            text = "Copy ID"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
        }
        btnRow.addView(btnCreate)
        btnRow.addView(btnCopy)

        val btnRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPush = MaterialButton(this).apply {
            text = "Push Now"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8 }
        }
        val btnPull = MaterialButton(this).apply {
            text = "Pull Now"
            textSize = 11.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = 8 }
        }
        btnRow2.addView(btnPush)
        btnRow2.addView(btnPull)

        val tvHint = TextView(this).apply {
            text = "Tip: Private tabs & local comic files (CBZ/CBR/PDF) NEVER leave your phone. Your token is stored only on this device."
            textSize = 11.5f
            setTextColor(getColor(R.color.text_muted))
            setPadding(0, 14, 0, 0)
        }

        box.addView(tvStatus)
        box.addView(etToken)
        box.addView(etGistId)
        box.addView(etPass)
        box.addView(btnInterval)
        box.addView(swEnabled)
        box.addView(swMirror)
        box.addView(swLib)
        box.addView(swBm)
        box.addView(btnRow)
        box.addView(btnRow2)
        box.addView(tvHint)

        fun applyFormToConfig(enableOverride: Boolean? = null) {
            app.syncEngine.updateConfig(
                cfg.copy(
                    enabled = enableOverride ?: swEnabled.isChecked,
                    token = etToken.text.toString().trim(),
                    gistId = etGistId.text.toString().trim(),
                    passphrase = etPass.text.toString(),
                    liveMirrorTabs = swMirror.isChecked,
                    syncLibrary = swLib.isChecked,
                    syncBookmarks = swBm.isChecked,
                    syncScroll = swBm.isChecked,
                    syncIntervalMinutes = selectedIntervalMin
                )
            )
        }

        btnCreate.setOnClickListener {
            val tok = etToken.text.toString().trim()
            val pass = etPass.text.toString()
            if (tok.isBlank()) {
                Toast.makeText(this, "Paste your GitHub token first (tap 'How It Works')", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnCreate.isEnabled = false
            tvStatus.text = "Creating secret GitHub Gist..."
            lifecycleScope.launch {
                val res = app.syncEngine.createSecretGist(tok, pass)
                btnCreate.isEnabled = true
                res.onSuccess { id ->
                    etGistId.setText(id)
                    swEnabled.isChecked = true
                    app.syncEngine.startPolling()
                    tvStatus.text = "Created & synced! Gist ID: $id"
                    Toast.makeText(this@MainActivity, "Secret Gist created! Copy ID to Windows.", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    tvStatus.text = "Error: ${err.message}"
                    Toast.makeText(this@MainActivity, err.message ?: "Failed", Toast.LENGTH_LONG).show()
                }
            }
        }

        btnCopy.setOnClickListener {
            val id = etGistId.text.toString().trim()
            if (id.isBlank()) {
                Toast.makeText(this, "No Gist ID yet", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("KuroShield Gist ID", id))
            Toast.makeText(this, "Copied Gist ID!", Toast.LENGTH_SHORT).show()
        }

        btnPush.setOnClickListener {
            applyFormToConfig()
            tvStatus.text = "Pushing..."
            lifecycleScope.launch {
                val res = app.syncEngine.pushNow(silent = false)
                res.onSuccess {
                    tvStatus.text = "Status: $it"
                    Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    tvStatus.text = "Error: ${it.message}"
                    Toast.makeText(this@MainActivity, it.message ?: "Push failed", Toast.LENGTH_LONG).show()
                }
            }
        }

        btnPull.setOnClickListener {
            applyFormToConfig()
            tvStatus.text = "Pulling..."
            lifecycleScope.launch {
                val res = app.syncEngine.pullNow(silent = false, force = true)
                res.onSuccess {
                    tvStatus.text = "Status: $it"
                    Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    tvStatus.text = "Error: ${it.message}"
                    Toast.makeText(this@MainActivity, it.message ?: "Pull failed", Toast.LENGTH_LONG).show()
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Cloud Sync (Phone ↔ PC)")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                applyFormToConfig()
                if (app.syncEngine.config.enabled && app.syncEngine.isConfigured()) {
                    app.syncEngine.startPolling()
                    Toast.makeText(this, "Sync enabled (every $selectedIntervalMin min)!", Toast.LENGTH_SHORT).show()
                } else {
                    app.syncEngine.stopPolling()
                }
            }
            .setNeutralButton("How It Works") { _, _ -> showSyncHelpDialog() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSyncHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle("How Phone ↔ PC Sync Works")
            .setMessage(
                "KuroShield syncs using ONE private (secret) GitHub Gist file (~5–20 KB).\n" +
                    "It works over 4G/5G mobile data, hotspot, and Wi-Fi — no home Wi-Fi or servers needed!\n\n" +
                    "Setup (once, ~1 minute):\n" +
                    "1. Open github.com/settings/tokens?type=beta (or Classic tokens) and create a token with ONLY the 'gist' permission.\n" +
                    "2. Paste that token in Android KuroShield → tap 'Create Gist'.\n" +
                    "3. Optionally enter a secret Encryption Passphrase (AES-256-GCM so even GitHub only sees scrambled data).\n" +
                    "4. On Windows KuroShield → click the Sync (⇄) button, paste the SAME token, Gist ID, and passphrase, then click Save!\n\n" +
                    "What syncs: open public tabs, active page, manga library progress, bookmarks & scroll positions.\n" +
                    "Never synced: Private tabs, cookies/logins, or local CBZ/CBR/PDF files."
            )
            .setPositiveButton("Got It") { _, _ -> showSyncDialog() }
            .show()
    }

    // ---- Helpers ----
    private fun toNavigableUrl(input: String): String {
        val raw = input.trim()
        if (raw.isEmpty()) return BrowserTab.HOME_URL
        if (raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("about:")) return raw
        if (Patterns.WEB_URL.matcher(raw).matches() && !raw.contains(" ")) {
            return "https://$raw"
        }
        return store.settings.searchEngine.searchUrl + Uri.encode(raw)
    }

    private fun extractUrlOrQuery(text: String): String {
        val matcher = Patterns.WEB_URL.matcher(text)
        return if (matcher.find()) {
            val u = matcher.group()
            if (u.startsWith("http")) u else "https://$u"
        } else {
            toNavigableUrl(text)
        }
    }

    private fun formatCompact(n: Long): String = when {
        n < 1000 -> n.toString()
        n < 1_000_000 -> String.format(Locale.US, "%.1fk", n / 1000.0)
        else -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    }

    private fun showKeyboard(v: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard(v: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    override fun onResume() {
        super.onResume()
        app.syncEngine.startPolling()
        refreshHomeDashboard()
    }

    override fun onPause() {
        super.onPause()
        app.syncEngine.stopPolling()
        stopBrowserAutoScroll()
        tabManager.saveAllScrollPositions()
        store.saveSettings()
    }

    override fun onDestroy() {
        app.syncEngine.stopPolling()
        stopBrowserAutoScroll()
        tabManager.destroyAll()
        super.onDestroy()
    }

    private data class ManhwaHub(
        val title: String,
        val subtitle: String,
        val url: String,
        val badge: String,
        val color: Int
    )

    private inner class ManhwaHubAdapter(
        private val items: List<ManhwaHub>,
        private val onClick: (ManhwaHub) -> Unit
    ) : RecyclerView.Adapter<ManhwaHubAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val initial: TextView = v.findViewById(R.id.tvHubInitial)
            val badge: TextView = v.findViewById(R.id.tvHubBadge)
            val title: TextView = v.findViewById(R.id.tvHubTitle)
            val sub: TextView = v.findViewById(R.id.tvHubSubtitle)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_manhwa_hub, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val h = items[position]
            holder.title.text = h.title
            holder.sub.text = h.subtitle
            holder.badge.text = h.badge
            holder.initial.text = h.title.take(1).uppercase()
            holder.initial.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f
                setColor(h.color)
            }
            holder.itemView.setOnClickListener { onClick(h) }
        }
    }

    // ---- RecyclerView Adapters ----
    private inner class SpeedDialAdapter(
        private val onClick: (Bookmark) -> Unit,
        private val onLongClick: (Bookmark) -> Unit
    ) : RecyclerView.Adapter<SpeedDialAdapter.VH>() {
        private var items: List<Bookmark> = emptyList()
        fun submit(list: List<Bookmark>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val badge: TextView = v.findViewById(R.id.tvDialBadge)
            val title: TextView = v.findViewById(R.id.tvDialTitle)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_speed_dial, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val bm = items[position]
            holder.title.text = bm.title
            holder.badge.text = bm.title.take(1).uppercase()
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 32f
                setColor(bm.accentColor)
            }
            holder.badge.background = bg
            holder.itemView.setOnClickListener { onClick(bm) }
            holder.itemView.setOnLongClickListener { onLongClick(bm); true }
        }
    }

    private inner class ContinueAdapter(
        private val onClick: (MangaItem) -> Unit
    ) : RecyclerView.Adapter<ContinueAdapter.VH>() {
        private var items: List<MangaItem> = emptyList()
        fun submit(list: List<MangaItem>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.ivContinueCover)
            val progress: TextView = v.findViewById(R.id.tvContinueProgress)
            val title: TextView = v.findViewById(R.id.tvContinueTitle)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_continue_card, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val m = items[position]
            holder.title.text = m.title
            holder.progress.text = if (m.totalPages > 0) "p.${m.lastPageIndex + 1}/${m.totalPages}" else "Ch.${m.chaptersRead}"
            holder.cover.setImageDrawable(null)
            holder.cover.tag = m.coverUrl
            if (m.coverUrl.isNotBlank()) {
                lifecycleScope.launch {
                    val bmp = app.imageLoader.loadBitmap(m.coverUrl, m.sourceUrl, maxWidth = 360, maxHeight = 480)
                    if (holder.cover.tag == m.coverUrl && bmp != null) holder.cover.setImageBitmap(bmp)
                }
            }
            holder.itemView.setOnClickListener { onClick(m) }
        }
    }

    private inner class TabGridAdapter(
        private val onSelect: (BrowserTab) -> Unit,
        private val onClose: (BrowserTab) -> Unit
    ) : RecyclerView.Adapter<TabGridAdapter.VH>() {
        private var items: List<BrowserTab> = emptyList()
        private var activeId: String = ""
        fun submit(list: List<BrowserTab>, selectedId: String) {
            items = list; activeId = selectedId; notifyDataSetChanged()
        }
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val root: View = v.findViewById(R.id.tabCardRoot)
            val icon: ImageView = v.findViewById(R.id.ivTabIcon)
            val title: TextView = v.findViewById(R.id.tvTabTitle)
            val close: ImageButton = v.findViewById(R.id.btnCloseTab)
            val thumb: ImageView = v.findViewById(R.id.ivTabThumb)
            val badge: TextView = v.findViewById(R.id.tvTabBadge)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_tab_card, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = items[position]
            holder.root.setBackgroundResource(if (tab.id == activeId) R.drawable.bg_card_selected else R.drawable.bg_card)
            holder.title.text = tab.title.ifBlank { store.domainOf(tab.url).ifBlank { "New Tab" } }
            holder.icon.setImageResource(if (tab.isPrivate) R.drawable.ic_incognito else R.drawable.ic_shield_full)
            holder.icon.setColorFilter(getColor(if (tab.isPrivate) R.color.accent_private else R.color.accent_shield))
            val bmp = tabManager.getThumbnail(tab.id)
            if (bmp != null && !bmp.isRecycled) {
                holder.thumb.setImageBitmap(bmp)
            } else {
                holder.thumb.setImageDrawable(null)
            }
            when {
                tab.isPrivate -> {
                    holder.badge.visibility = View.VISIBLE
                    holder.badge.text = "PRIVATE"
                    holder.badge.setTextColor(getColor(R.color.accent_private))
                }
                tab.isMangaTab -> {
                    holder.badge.visibility = View.VISIBLE
                    holder.badge.text = "MANGA"
                    holder.badge.setTextColor(getColor(R.color.accent_manga))
                }
                else -> holder.badge.visibility = View.GONE
            }
            holder.itemView.setOnClickListener { onSelect(tab) }
            holder.close.setOnClickListener { onClose(tab) }
        }
    }

    private inner class MangaLibraryAdapter(
        private val onClick: (MangaItem) -> Unit,
        private val onFavToggle: (MangaItem) -> Unit,
        private val onDelete: (MangaItem) -> Unit,
        private val onLongClick: (MangaItem) -> Unit
    ) : RecyclerView.Adapter<MangaLibraryAdapter.VH>() {
        private var items: List<MangaItem> = emptyList()
        fun submit(list: List<MangaItem>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.ivMangaCover)
            val title: TextView = v.findViewById(R.id.tvMangaTitle)
            val chapter: TextView = v.findViewById(R.id.tvMangaChapter)
            val meta: TextView = v.findViewById(R.id.tvMangaMeta)
            val fav: ImageButton = v.findViewById(R.id.btnMangaFav)
            val del: ImageButton = v.findViewById(R.id.btnMangaDelete)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_manga_row, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val m = items[position]
            val url = m.lastReadUrl.ifBlank { m.sourceUrl }
            val isWebtoon = WebtoonAppHelper.isWebtoonUrl(url)
            holder.title.text = m.title
            val pg = if (m.totalPages > 0) " • Page ${m.lastPageIndex + 1}/${m.totalPages}" else ""
            holder.chapter.text = (m.lastChapterTitle.ifBlank { "Last read" }) + pg
            holder.chapter.setTextColor(getColor(if (isWebtoon && store.settings.openWebtoonInApp) R.color.accent_green else R.color.accent_manga))
            val date = SimpleDateFormat("MMM d", Locale.US).format(Date(m.lastReadTime))
            val sourceLabel = if (isWebtoon && store.settings.openWebtoonInApp) "WEBTOON APP" else store.domainOf(m.sourceUrl)
            holder.meta.text = "${m.status.label} • $sourceLabel • $date"
            holder.fav.setColorFilter(getColor(if (m.isFavorite) R.color.accent_danger else R.color.text_muted))
            holder.cover.setImageDrawable(null)
            holder.cover.tag = m.coverUrl
            if (m.coverUrl.isNotBlank()) {
                lifecycleScope.launch {
                    val bmp = app.imageLoader.loadBitmap(m.coverUrl, m.sourceUrl, maxWidth = 220, maxHeight = 320)
                    if (holder.cover.tag == m.coverUrl && bmp != null) holder.cover.setImageBitmap(bmp)
                }
            }
            holder.itemView.setOnClickListener { onClick(m) }
            holder.itemView.setOnLongClickListener { onLongClick(m); true }
            holder.fav.setOnClickListener { onFavToggle(m) }
            holder.del.setOnClickListener { onDelete(m) }
        }
    }

    private inner class LocalComicAdapter(
        private val onClick: (LocalComic) -> Unit,
        private val onDelete: (LocalComic) -> Unit,
        private val onLongClick: (LocalComic) -> Unit
    ) : RecyclerView.Adapter<LocalComicAdapter.VH>() {
        private var items: List<LocalComic> = emptyList()
        fun submit(list: List<LocalComic>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cover: ImageView = v.findViewById(R.id.ivMangaCover)
            val title: TextView = v.findViewById(R.id.tvMangaTitle)
            val chapter: TextView = v.findViewById(R.id.tvMangaChapter)
            val meta: TextView = v.findViewById(R.id.tvMangaMeta)
            val fav: ImageButton = v.findViewById(R.id.btnMangaFav)
            val del: ImageButton = v.findViewById(R.id.btnMangaDelete)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_manga_row, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = items[position]
            if (c.format == "CLOUD") {
                holder.title.text = "☁ ${c.seriesTitle} (${c.pageCount} ch)"
                holder.chapter.setTextColor(getColor(R.color.accent_green))
                holder.chapter.text = if (c.title.isNotBlank() && c.title != c.seriesTitle) {
                    "Synced: ${c.title} • p.${c.lastPageIndex + 1} (copy file)"
                } else {
                    "Synced from ${c.rootFolderUri.ifBlank { "other device" }} (copy file)"
                }
                holder.meta.text = "Gist Sync • Tap for chapters & instructions"
                holder.fav.visibility = View.GONE
                holder.cover.setImageDrawable(null)
                holder.cover.tag = ""
                holder.itemView.setOnClickListener { onClick(c) }
                holder.itemView.setOnLongClickListener { onLongClick(c); true }
                holder.del.setOnClickListener { onDelete(c) }
                return
            }
            val seriesChs = app.localComicEngine.chaptersForSeries(c)
            if (seriesChs.size > 1 && c.seriesTitle.isNotBlank()) {
                holder.title.text = "${c.seriesTitle} (${seriesChs.size} ch)"
                holder.chapter.setTextColor(getColor(R.color.accent_manga))
                holder.chapter.text = if (c.lastReadAt > 0L) "Resume: ${c.title}" else "Start: ${seriesChs.first().title}"
                holder.meta.text = "Mapped Library • ${c.format}"
            } else {
                holder.title.text = c.title
                holder.chapter.setTextColor(getColor(R.color.accent_manga))
                holder.chapter.text = if (c.pageCount > 0) {
                    "${c.format} • Page ${c.lastPageIndex + 1}/${c.pageCount}"
                } else {
                    "${c.format} • Ready to read"
                }
                val mb = if (c.sizeBytes > 0L) String.format(Locale.US, " • %.1f MB", c.sizeBytes / (1024.0 * 1024.0)) else ""
                val date = SimpleDateFormat("MMM d", Locale.US).format(Date(c.lastReadAt))
                holder.meta.text = "Local$mb • $date"
            }
            holder.fav.visibility = View.GONE
            holder.cover.setImageDrawable(null)
            holder.cover.tag = c.coverPath
            if (c.coverPath.isNotBlank()) {
                lifecycleScope.launch {
                    val bmp = app.imageLoader.loadBitmap(c.coverPath, maxWidth = 220, maxHeight = 320)
                    if (holder.cover.tag == c.coverPath && bmp != null) holder.cover.setImageBitmap(bmp)
                }
            }
            holder.itemView.setOnClickListener { onClick(c) }
            holder.itemView.setOnLongClickListener { onLongClick(c); true }
            holder.del.setOnClickListener { onDelete(c) }
        }
    }

    private inner class SimpleRowAdapter(
        private val showDelete: Boolean,
        private val onClick: (Triple<String, String, Int>) -> Unit,
        private val onDelete: ((Triple<String, String, Int>) -> Unit)? = null
    ) : RecyclerView.Adapter<SimpleRowAdapter.VH>() {
        private var items: List<Triple<String, String, Int>> = emptyList()
        fun submit(list: List<Triple<String, String, Int>>) { items = list; notifyDataSetChanged() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.ivRowIcon)
            val title: TextView = v.findViewById(R.id.tvRowTitle)
            val sub: TextView = v.findViewById(R.id.tvRowSubtitle)
            val del: ImageButton = v.findViewById(R.id.btnRowDelete)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_simple_row, parent, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.first
            holder.sub.text = item.second
            holder.icon.setImageResource(item.third)
            holder.del.visibility = if (showDelete) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { onClick(item) }
            holder.del.setOnClickListener { onDelete?.invoke(item) }
        }
    }
}
