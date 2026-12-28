package dev.aienv

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.HttpURLConnection
import java.net.URL

object UpdateState { var text by mutableStateOf("") }

/** Reads releases from GitHub. Installing is left to the person. Network calls block. */
object Updater {
    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private fun open(url: String): HttpURLConnection {
        require(url.startsWith("https://")) { "Updates are downloaded over HTTPS only." }
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "PalmForge")
        return c
    }

    /** The newer release, or null when up to date or nothing is published yet. */
    fun latest(context: Context): UpdateInfo? {
        val c = open("https://api.github.com/repos/$UPDATE_REPO/releases/latest")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (c.responseCode == 404) return null
        check(c.responseCode == 200) { "GitHub answered ${c.responseCode}." }
        return parseRelease(c.inputStream.bufferedReader().use { it.readText() }, installedVersion(context))
    }

    /** The release page, where the person downloads and installs the update themselves. */
    fun releasePage(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$UPDATE_REPO/releases/latest"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
