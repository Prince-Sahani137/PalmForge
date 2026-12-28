package dev.aienv

import org.junit.Assert.*
import org.junit.Test

class RunsTest {
    @Test fun subagentsBelongToTheSessionThatStartedThem() {
        val tree = SessionTree()
        tree.link("child", "a")
        tree.link("grandchild", "child")
        tree.link("other", "b")
        assertEquals("a", tree.root("grandchild"))
        assertEquals("b", tree.root("other"))
        assertEquals(setOf("a", "child", "grandchild"), tree.members("a"))
        assertEquals("unknown", tree.root("unknown"))
    }

    @Test fun rootSessionsAndLoopsDoNotHang() {
        val tree = SessionTree()
        tree.link("a", "")
        tree.link("x", "x")
        tree.link("p", "q"); tree.link("q", "p")
        assertEquals("a", tree.root("a"))
        assertTrue(tree.knows("a"))
        assertFalse(tree.knows("x"))
        tree.root("p")
    }

    @Test fun startingAnotherTask() {
        assertNull(agentBlocker(0, serverReady = false, keysChanged = true))
        assertNull(agentBlocker(2, serverReady = true, keysChanged = false))
        assertNotNull(agentBlocker(MAX_AGENT_RUNS, serverReady = true, keysChanged = false))
        assertNotNull(agentBlocker(1, serverReady = false, keysChanged = false))
        assertNotNull(agentBlocker(1, serverReady = true, keysChanged = true))
    }

    @Test fun otherProjectFolderSitsBesideTheServerFolder() {
        assertEquals("/root/projects/site", siblingFolder("/root/projects/default", "site"))
        assertEquals("/root/projects/site", siblingFolder("/root/projects/default/", "site"))
    }

    @Test fun repeatedErrorsShowOnceAndCreditErrorsSayWhatToDo() {
        val credit = "Error: would exceed your available credits given your current in-flight requests."
        val shown = taskErrors(listOf(credit, credit))
        assertEquals(2, shown.size)
        assertEquals(credit, shown[0])
        assertTrue("free model" in shown[1])
        assertEquals(listOf("Error: a", "Error: b"), taskErrors(listOf("Error: a", "Error: b", "Error: a")))
        assertTrue(taskErrors(emptyList()).isEmpty())
    }
}
