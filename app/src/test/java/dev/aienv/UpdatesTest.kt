package dev.aienv

import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    private val base = "https://github.com/$UPDATE_REPO/releases/download/v0.23"

    private fun release(tag: String = "v0.23", url: String = "$base/PalmForge-v0.23.apk", extra: String = "") = """
        {"tag_name":"$tag",$extra"body":"Fixes","assets":[
          {"name":"PalmForge-v0.23.apk","size":10,"browser_download_url":"$url"},
          {"name":"PalmForge-v0.23.apk.sha256","size":1,"browser_download_url":"$base/PalmForge-v0.23.apk.sha256"}]}"""

    @Test fun versionsCompareAsNumbers() {
        assertTrue(isNewer("v0.23", "0.22"))
        assertTrue(isNewer("v0.99", "0.9"))
        assertTrue(isNewer("v0.22.1", "0.22"))
        assertFalse(isNewer("v0.22", "0.22"))
        assertFalse(isNewer("v0.21", "0.22"))
        assertFalse(isNewer("nightly", "0.22"))
        assertFalse(isNewer("v1", "0.22"))
    }

    @Test fun newerReleaseWithChecksumIsOffered() {
        val update = parseRelease(release(), "0.22")!!
        assertEquals("0.23", update.version)
        assertEquals("Fixes", update.notes)
        assertNull(parseRelease(release(), "0.23"))
    }

    @Test fun otherReleasesAreIgnored() {
        assertNull(parseRelease(release(url = "https://example.com/PalmForge-v0.23.apk"), "0.22"))
        assertNull(parseRelease(release(extra = "\"prerelease\":true,"), "0.22"))
        assertNull(parseRelease("""{"tag_name":"v0.23","assets":[]}""", "0.22"))
    }

    @Test fun checksumFile() {
        val sum = "a".repeat(64)
        assertEquals(sum, expectedSum("${sum.uppercase()}  dist/PalmForge-v0.23.apk\n"))
        assertNull(expectedSum("<html>Not found</html>"))
        assertNull(expectedSum(""))
    }
}
