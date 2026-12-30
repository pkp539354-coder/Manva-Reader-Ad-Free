package com.kuroshield.browser

import android.app.Application
import com.kuroshield.browser.adblock.AdBlockEngine
import com.kuroshield.browser.data.LocalStore
import com.kuroshield.browser.reader.ImageLoader
import com.kuroshield.browser.reader.OfflineDownloader

class KuroApplication : Application() {

    lateinit var store: LocalStore
        private set
    lateinit var adBlockEngine: AdBlockEngine
        private set
    lateinit var imageLoader: ImageLoader
        private set
    lateinit var offlineDownloader: OfflineDownloader
        private set
    lateinit var localComicEngine: com.kuroshield.browser.reader.LocalComicEngine
        private set
    lateinit var syncEngine: com.kuroshield.browser.sync.GistSyncEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = LocalStore(this)
        adBlockEngine = AdBlockEngine(this, store)
        adBlockEngine.loadSync()
        imageLoader = ImageLoader(this)
        offlineDownloader = OfflineDownloader(this, store)
        localComicEngine = com.kuroshield.browser.reader.LocalComicEngine(this, store)
        syncEngine = com.kuroshield.browser.sync.GistSyncEngine(this, store)
    }

    companion object {
        lateinit var instance: KuroApplication
            private set
    }
}
