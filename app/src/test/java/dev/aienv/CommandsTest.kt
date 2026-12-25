package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandsTest {
    @Test fun commandsAreParsed() {
        assertEquals("/model" to "llama 3", parseCommand(" /Model llama 3 "))
        assertNull(parseCommand("/etc/hosts is wrong"))
        assertNull(parseCommand("hello /new"))
    }

    @Test fun contextStartsAtTheLastSummary() {
        val out = chatContext(listOf(Message("user", "old"), Message("assistant", "short", COMPACT), Message("user", "new")))
        assertEquals(listOf("system", "user"), out.map { it.role })
        assertEquals("new", out.last().text)
    }

    @Test fun onlySpecificRequestsCanBeRemembered() {
        org.junit.Assert.assertTrue(canRemember("shell\ngit status"))
        org.junit.Assert.assertFalse(canRemember("shell\n*"))
        org.junit.Assert.assertFalse(canRemember("shell\n"))
    }
}
