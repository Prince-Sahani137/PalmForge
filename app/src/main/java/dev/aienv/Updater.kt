package dev.aienv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object UpdateState { var text by mutableStateOf("") }

/** Android's answer about an install. It asks the user to confirm before anything is replaced. */
class UpdateResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { UpdateState.text = "Could not open the install screen." }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            UpdateState.text = when (status) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled."
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    "Android refused the update. This copy was signed with a different key."
                else -> "Update failed: " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            }
        }
    }
}

/** Reads releases from GitHub and hands a downloaded APK to Android. Network calls block. */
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

    /** Where the user lets this app install APKs, or null if it already may. */
    fun permissionScreen(context: Context): Intent? =
        if (context.packageManager.canRequestPackageInstalls()) null
        else Intent(ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun downloadAndInstall(context: Context, update: UpdateInfo, progress: (Int) -> Unit) {
        val expected = checkNotNull(open(update.sumUrl).inputStream.bufferedReader().use { expectedSum(it.readText()) }) {
            "The release has no readable checksum."
        }
        val file = File(context.cacheDir, "update.apk")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var shown = -1
            open(update.apkUrl).inputStream.use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        check(done <= 200L * 1024 * 1024) { "The download is too large." }
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        val percent = if (update.size > 0) (done * 100 / update.size).toInt().coerceAtMost(100) else 0
                        if (percent != shown) { shown = percent; progress(percent) }
                    }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "The download was damaged. Try again." }
            @Suppress("DEPRECATION")
            val found = context.packageManager.getPackageArchiveInfo(file.path, 0)
            check(found?.packageName == context.packageName) { "The file is not a PalmForge app." }
            install(context, file)
        } finally {
            file.delete()
        }
    }

    // Android itself rejects an APK signed with another key or with a lower version code.
    private fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("palmforge", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(context, id, Intent(context, UpdateResult::class.java), flags).intentSender)
        }
    }
}
