package com.kuroshield.browser.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Integrates KuroShield's unified Manga Library with the official WEBTOON Android app
 * via Android Intents / deep links (no login scraping or bypassing).
 */
object WebtoonAppHelper {
    const val WEBTOON_PACKAGE = "com.naver.linewebtoon"

    fun isWebtoonUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            val host = Uri.parse(url).host?.lowercase()?.trim() ?: return false
            host == "webtoons.com" || host.endsWith(".webtoons.com") || host == "webtoon.com" || host.endsWith(".webtoon.com")
        } catch (_: Exception) {
            false
        }
    }

    fun isWebtoonInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(WEBTOON_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun openInWebtoonApp(
        context: Context,
        url: String,
        fallbackToBrowser: (String) -> Unit
    ) {
        val pm = context.packageManager
        val installed = isWebtoonInstalled(context)
        if (!installed) {
            AlertDialog.Builder(context)
                .setTitle("WEBTOON App Not Installed")
                .setMessage("Install the official WEBTOON app from Google Play to open this series directly in WEBTOON, or open it in KuroShield's ad-free browser.")
                .setPositiveButton("Install WEBTOON") { _, _ ->
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$WEBTOON_PACKAGE"))
                        )
                    } catch (_: Exception) {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$WEBTOON_PACKAGE"))
                        )
                    }
                }
                .setNegativeButton("Open in Browser") { _, _ -> fallbackToBrowser(url) }
                .show()
            return
        }

        // 1) Try deep-linking directly to the exact series/episode in the WEBTOON app
        try {
            val deepLink = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage(WEBTOON_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (deepLink.resolveActivity(pm) != null) {
                context.startActivity(deepLink)
                Toast.makeText(context, "Opening in WEBTOON app...", Toast.LENGTH_SHORT).show()
                return
            }
        } catch (_: Exception) {}

        // 2) Fallback: launch the WEBTOON app home screen
        try {
            val launch = pm.getLaunchIntentForPackage(WEBTOON_PACKAGE)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                Toast.makeText(context, "Opened WEBTOON app", Toast.LENGTH_SHORT).show()
                return
            }
        } catch (_: Exception) {}

        // 3) Final fallback: open inside KuroShield browser
        fallbackToBrowser(url)
    }
}
