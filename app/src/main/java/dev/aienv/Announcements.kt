package dev.aienv

import org.json.JSONObject

data class Announcement(val id: Long, val title: String, val body: String, val url: String)

/**
 * The messages in announcements.json newer than [lastSeen], oldest first.
 * A new install gets only the latest one, and nobody gets more than three at once.
 */
fun parseAnnouncements(json: String, lastSeen: Long): List<Announcement> {
    val list = JSONObject(json).optJSONArray("notifications") ?: return emptyList()
    return (0 until list.length()).mapNotNull { i ->
        val o = list.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optLong("id")
        val title = o.optString("title").trim()
        if (id <= lastSeen || title.isEmpty()) return@mapNotNull null
        // Only web links over HTTPS may be opened.
        val url = o.optString("url").takeIf { it.startsWith("https://") }.orEmpty()
        Announcement(id, title.take(80), o.optString("body").trim().take(500), url)
    }.sortedBy { it.id }.takeLast(if (lastSeen == 0L) 1 else 3)
}
