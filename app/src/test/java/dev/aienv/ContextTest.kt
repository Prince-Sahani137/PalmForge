package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTest {
    private fun user(t: String) = Message("user", t)
    private fun reply(t: String, model: String) = Message("assistant", t, model)

    @Test fun firstMessageIsSentAsIs() =
        assertEquals("build it", agentPrompt(listOf(user("build it")), 0))

    @Test fun newSessionGetsEarlierChat() {
        val p = agentPrompt(listOf(user("plan a bot"), reply("use Node.js", "m"), user("build it")), 0)
        assertTrue("plan a bot" in p && "use Node.js" in p && p.endsWith("Request:\nbuild it"))
    }

    @Test fun existingSessionGetsOnlyChatItMissed() {
        val history = listOf(
            user("build it"), // the session saw this one
            reply("built", "OpenCode"),
            user("add a ping command?"), reply("yes, like this", "m"),
            user("do that"),
        )
        val p = agentPrompt(history, 1)
        assertTrue("add a ping command?" in p && "yes, like this" in p)
        assertFalse("build it" in p)
        assertFalse("built" in p)
    }

    @Test fun nothingMissedSendsOnlyTheRequest() =
        assertEquals("next", agentPrompt(listOf(user("a"), reply("done", "OpenCode"), user("next")), 1))
}
