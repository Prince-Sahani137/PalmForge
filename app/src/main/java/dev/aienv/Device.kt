package dev.aienv

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import java.io.File

/** A device capability shown in Device Mode. [status] is a short honest state such as "Ready" or "Needs setup". */
data class Capability(val id: String, val title: String, val status: String, val detail: String)

data class InstalledApp(val packageName: String, val label: String)

/** Pure helpers for Device Mode so formatting and validation can be unit tested. */
object DeviceFormat {
    fun bytes(n: Long): String = when {
        n < 0 -> "unknown"
        n >= 1_000_000_000L -> "%.1f GB".format(n / 1e9)
        n >= 1_000_000L -> "%.1f MB".format(n / 1e6)
        n >= 1_000L -> "%.1f KB".format(n / 1e3)
        else -> "$n B"
    }

    /** A package name is safe to hand to an Intent when it is a normal dotted Android id. */
    fun validPackage(pkg: String): Boolean = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$").matches(pkg)

    fun apkSummary(name: String, size: Long): String = "$name (${bytes(size)})"

    /** Short label for the Android version, including the API level. */
    fun androidLabel(release: String, sdk: Int): String = "Android $release (API $sdk)"
}

/** Read-only device probes and the small intents Device Mode needs. Nothing here runs shell or root. */
object Device {
    fun termuxInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("com.termux", 0)
    }.isSuccess

    fun termuxPermission(context: Context): Boolean =
        context.checkSelfPermission("com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED

    fun batteryOptimized(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return !pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun accessibilityEnabled(context: Context): Boolean = runCatching {
        Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
    }.getOrDefault(false)

    fun adbEnabled(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    }.getOrDefault(false)

    /** Root binaries visible on common paths. Detection only — PalmForge never runs them. */
    fun rootBinaryPresent(): Boolean =
        listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/magisk/.core/bin/su").any { File(it).exists() }

    fun networkSummary(context: Context): String = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        if (caps == null) return "Offline"
        val parts = mutableListOf<String>()
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) parts += "Wi-Fi"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) parts += "Mobile data"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) parts += "Ethernet"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) parts += "VPN"
        parts.joinToString(" + ").ifEmpty { "Connected" }
    }.getOrDefault("Unknown")

    /** Snapshot for the Diagnostics card. Cheap enough to refresh on demand. */
    fun diagnostics(context: Context): List<Pair<String, String>> {
        val mem = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mem)
        val disk = StatFs(context.filesDir.path)
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val percent = if (level < 0) "Unknown" else "${level * 100 / scale}%"
        return listOf(
            "Device" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "Android" to DeviceFormat.androidLabel(Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
            "Memory" to "${DeviceFormat.bytes(mem.availMem)} free of ${DeviceFormat.bytes(mem.totalMem)}",
            "App storage" to "${DeviceFormat.bytes(disk.availableBytes)} free of ${DeviceFormat.bytes(disk.totalBytes)}",
            "Battery" to (percent + if (charging) ", charging" else "") + ", %.1f °C".format(temp / 10f),
            "Network" to networkSummary(context),
            "CPU cores" to Runtime.getRuntime().availableProcessors().toString(),
            "Termux" to (if (termuxInstalled(context)) "Installed" else "Not installed") +
                (if (termuxPermission(context)) ", RUN_COMMAND allowed" else ", RUN_COMMAND not granted"),
            "Battery optimization" to (if (batteryOptimized(context)) "PalmForge is optimized (may be killed)" else "PalmForge is exempt"),
            "ADB debugging" to (if (adbEnabled(context)) "Enabled" else "Off"),
            "Root binary (su)" to (if (rootBinaryPresent()) "Present (not used)" else "Not found"),
        )
    }

    /** Launchable apps the system exposes to the launcher query. Bounded to keep the picker fast. */
    fun launchableApps(context: Context): List<InstalledApp> = runCatching {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = pm.queryIntentActivities(intent, 0)
        found.map { ri ->
            val pkg = ri.activityInfo.packageName
            InstalledApp(pkg, ri.loadLabel(pm).toString().ifBlank { pkg })
        }.filter { DeviceFormat.validPackage(it.packageName) && it.packageName != context.packageName }
            .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }.take(300)
    }.getOrDefault(emptyList())

    /** Opens an installed app's launcher activity. */
    fun launchApp(context: Context, pkg: String): Boolean {
        if (!DeviceFormat.validPackage(pkg)) return false
        return runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun apkSize(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    fun apkName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "package.apk"

    /**
     * Hands an APK to Android's package installer. The system installer always shows its own
     * confirmation; PalmForge never installs silently.
     */
    fun installApkIntent(uri: Uri): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
