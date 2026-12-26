package dev.aienv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueTest {
    private fun project(id: String, name: String) = Project(id = id, name = name, slug = "slug-$id")

    private fun chat(id: String, updated: Long, project: String = "", archived: Boolean = false) =
        Conversation(id = id, title = "Chat $id", archived = archived, updated = updated, project = project)

    @Test fun freshInstallationHasNoContinueTarget() {
        assertNull(selectContinueTarget(emptyList(), emptyList()))
        assertFalse(shouldShowContinue(null, hasMessages = false, generating = false, draft = ""))
    }

    @Test fun latestActiveSavedChatIsSelected() {
        val chats = listOf(chat("older", 100), chat("newest", 300), chat("middle", 200))
        val target = selectContinueTarget(chats, emptyList())
        assertEquals("newest", target?.conversation?.id)
    }

    @Test fun archivedChatsAreNeverSelected() {
        val chats = listOf(
            chat("archived-newest", 400, archived = true),
            chat("active", 200),
            chat("older-active", 100),
        )
        assertEquals("active", selectContinueTarget(chats, emptyList())?.conversation?.id)
        assertNull(selectContinueTarget(listOf(chat("archived", 400, archived = true)), emptyList()))
    }

    @Test fun projectConversationCarriesRealProjectName() {
        val project = project("p1", "PalmForge")
        val chats = listOf(chat("c1", 200, project = "p1"))
        val target = selectContinueTarget(chats, listOf(project))
        assertEquals("c1", target?.conversation?.id)
        assertEquals("p1", target?.conversation?.project)
        assertEquals("PalmForge", target?.projectName)
    }

    @Test fun missingProjectNeverShowsPlaceholderName() {
        val target = selectContinueTarget(listOf(chat("c1", 200, project = "gone")), emptyList())
        assertEquals("c1", target?.conversation?.id)
        assertEquals("", target?.projectName)
    }

    @Test fun generalConversationHasNoProjectName() {
        val target = selectContinueTarget(listOf(chat("general", 200)), listOf(project("p1", "PalmForge")))
        assertEquals("general", target?.conversation?.id)
        assertEquals("", target?.projectName)
    }

    @Test fun newChatInProjectPrioritizesThatProjectsLatestChat() {
        val projects = listOf(project("p1", "PalmForge"), project("p2", "Other"))
        val chats = listOf(
            chat("general-newest", 500),
            chat("p1-older", 100, project = "p1"),
            chat("p1-newer", 150, project = "p1"),
            chat("p2", 400, project = "p2"),
        )
        val target = selectContinueTarget(chats, projects, currentProjectId = "p1")
        assertEquals("p1-newer", target?.conversation?.id)
        assertEquals("PalmForge", target?.projectName)
        // No prior chat in the current project falls back to the latest eligible saved chat.
        val fallback = selectContinueTarget(chats, projects, currentProjectId = "p3")
        assertEquals("general-newest", fallback?.conversation?.id)
    }

    @Test fun visibilityHidesOnMessagesGenerationTypingOrNoTarget() {
        val target = ContinueTarget(chat("c1", 200))
        assertTrue(shouldShowContinue(target, hasMessages = false, generating = false, draft = ""))
        assertFalse(shouldShowContinue(target, hasMessages = true, generating = false, draft = ""))
        assertFalse(shouldShowContinue(target, hasMessages = false, generating = true, draft = ""))
        val draft = "half-written draft"
        assertFalse(shouldShowContinue(target, hasMessages = false, generating = false, draft = draft))
        assertEquals("half-written draft", draft)
        assertFalse(shouldShowContinue(null, hasMessages = false, generating = false, draft = ""))
    }

    @Test fun returningToEmptyChatRefreshesSelectedChat() {
        val before = listOf(chat("old", 100))
        val afterSending = listOf(chat("new", 200), chat("old", 100))
        assertEquals("old", selectContinueTarget(before, emptyList())?.conversation?.id)
        assertEquals("new", selectContinueTarget(afterSending, emptyList())?.conversation?.id)
    }

    @Test fun timeLabelIsCompactAndHandlesOldChats() {
        val now = 1_000_000_000L
        assertEquals("just now", continueTimeLabel(now - 20_000, now))
        assertEquals("5m ago", continueTimeLabel(now - 5 * 60_000, now))
        assertEquals("2h ago", continueTimeLabel(now - 2 * 3_600_000, now))
        assertEquals("3d ago", continueTimeLabel(now - 3 * 86_400_000, now))
        assertTrue(continueTimeLabel(0, now).isEmpty())
    }

    @Test fun continueRowSitsAboveComposerAndKeepsStartersAndComposer() {
        val ui = listOf(File("src/main/java/dev/aienv/Ui.kt"), File("app/src/main/java/dev/aienv/Ui.kt"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing Ui.kt")
        for (starter in listOf("Inspect a project", "Refactor Compose UI", "Run the tests")) {
            assertTrue("Missing starter: $starter", ui.contains(starter))
        }
        assertTrue(ui.contains("Message PalmForge…"))
        assertTrue(ui.contains("vm.send(draft)"))
        assertTrue(ui.contains("vm.openChat(target.conversation.id)"))
        val call = ui.indexOf("ContinueRow(target, enabled =")
        val composer = ui.indexOf("val box = RoundedCornerShape(24.dp)")
        assertTrue("Continue row call missing", call > 0)
        assertTrue("Continue row must sit directly above the existing composer", call < composer)
    }
}
