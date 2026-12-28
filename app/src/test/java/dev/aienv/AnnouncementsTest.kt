package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Test

class AnnouncementsTest {
    private val json = """{"notifications":[
        {"id":2,"title":"B","body":"two","url":"http://unsafe"},
        {"id":1,"title":"A","body":"one","url":"https://ok"},
        {"id":3,"title":"","body":"no title"}]}"""

    @Test fun onlyNewMessagesWithSafeLinks() {
        assertEquals(listOf(Announcement(2, "B", "two", "")), parseAnnouncements(json, 1))
        assertEquals(listOf(2L), parseAnnouncements(json, 0).map { it.id })
        assertEquals(emptyList<Announcement>(), parseAnnouncements(json, 2))
    }
}
