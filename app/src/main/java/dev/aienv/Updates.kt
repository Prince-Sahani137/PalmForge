package dev.aienv

import org.json.JSONObject

const val UPDATE_REPO = "Prince-Sahani137/PalmForge"

data class UpdateInfo(val version: String, val apkUrl: String, val sumUrl: String, val size: Long, val notes: String)

/** "v0.23" or "0.23.1" as numbers, or null for anything else. */
fun versionParts(tag: String): List<Int>? {
    val parts = tag.trim().removePrefix("v").split('.')
    if (parts.size !in 2..3) return null
    val numbers = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..99 } ?: return null }
    return numbers + List(3 - numbers.size) { 0 }
}

fun isNewer(tag: String, installed: String): Boolean {
    val a = versionParts(tag) ?: return false
    val b = versionParts(installed) ?: return false
    for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
    return false
}

/** Downloads are accepted only from this repository's releases. */
private fun fromReleases(url: String) = url.startsWith("https://github.com/$UPDATE_REPO/releases/download/", ignoreCase = true)

/** The update in GitHub's "latest release" answer, or null if there is none newer than [installed]. */
fun parseRelease(json: String, installed: String): UpdateInfo? {
    val release = JSONObject(json)
    val tag = release.optString("tag_name")
    if (release.optBoolean("draft") || release.optBoolean("prerelease") || !isNewer(tag, installed)) return null
    val assets = release.optJSONArray("assets") ?: return null
    val files = (0 until assets.length()).map { assets.getJSONObject(it) }
    val apk = files.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
    val sum = files.firstOrNull { it.optString("name") == apk.optString("name") + ".sha256" } ?: return null
    val apkUrl = apk.optString("browser_download_url")
    val sumUrl = sum.optString("browser_download_url")
    if (!fromReleases(apkUrl) || !fromReleases(sumUrl)) return null
    val notes = if (release.isNull("body")) "" else release.optString("body").trim().take(1500)
    return UpdateInfo(tag.removePrefix("v"), apkUrl, sumUrl, apk.optLong("size"), notes)
}

/** The checksum in a sha256sum file, or null. */
fun expectedSum(file: String): String? =
    file.trim().substringBefore(' ').lowercase().takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } }
