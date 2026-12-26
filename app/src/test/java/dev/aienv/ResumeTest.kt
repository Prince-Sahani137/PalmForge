package dev.aienv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeTest {
    private fun project(id: String = "p1", archived: Boolean = false) =
        Project(id = id, name = "Demo", slug = "demo-$id", archived = archived)

    private fun chat(id: String, updated: Long, project: String = "p1", archived: Boolean = false) =
        Conversation(id = id, title = "Chat $id", archived = archived, updated = updated, project = project)

    private fun job(
        id: String,
        status: String,
        detail: String = "",
        created: Long = 100,
        kind: String = "project.run",
        projectId: String = "p1",
    ) = RuntimeJob(id, kind, "Demo: run", projectId, status, 0, detail, created, created)

    @Test fun brandNewProjectHasEmptyStateAndResumesToNewChat() {
        val resume = buildProjectResume(project(), emptyList(), emptyList(), emptyList(), null)
        assertFalse(resume.hasHistory)
        assertNull(resume.latestConversation)
        assertNull(resume.lastActivity)
        assertNull(resume.latestBuildTestJob)
        assertTrue(resume.recentOperations.isEmpty())
        assertTrue(resume.unresolvedJobs.isEmpty())
        assertTrue(resume.termuxAvailable)
        assertFalse(resume.workspaceLinked)
        assertEquals(ResumeAction.NewChat("p1"), projectResumeAction(resume, "p1"))
        assertTrue(resume.suggestedNextStep.contains("No project history yet"))
    }

    @Test fun existingConversationRestoresLatestActiveProjectChat() {
        val conversations = listOf(
            chat("old", 100),
            chat("archived-newest", 500, archived = true),
            chat("latest", 300),
            chat("other-project", 900, project = "p2"),
            chat("general", 800, project = ""),
        )
        val audit = listOf(5000L to "run: npm test", 1000L to "create: project")
        val resume = buildProjectResume(project(), conversations, audit, emptyList(), null)
        assertTrue(resume.hasHistory)
        assertEquals("latest", resume.latestConversation?.id)
        assertEquals(5000L to "run: npm test", resume.lastActivity)
        assertEquals(ResumeAction.OpenConversation("latest"), projectResumeAction(resume, "p1"))
        assertTrue(resume.suggestedNextStep.contains("Chat latest"))
    }

    @Test fun archivedConversationsAreNeverOfferedForResume() {
        val conversations = listOf(chat("archived", 500, archived = true), chat("other", 900, project = "p2"))
        val resume = buildProjectResume(project(), conversations, listOf(100L to "create: project"), emptyList(), null)
        assertNull(resume.latestConversation)
        assertEquals(ResumeAction.NewChat("p1"), projectResumeAction(resume, "p1"))
        // The recorded activity still counts as history, without inventing a conversation.
        assertTrue(resume.hasHistory)
        assertEquals(100L to "create: project", resume.lastActivity)
    }

    @Test fun completedBuildAndFailedTestAreShownFromRecordsWithoutGuessing() {
        val recent = listOf(
            job("failed-test", "failed", "cmd: npm test\n1 test failed", created = 300),
            job("passed-build", "completed", "cmd: npm run build\nBuild ok", created = 200),
            job("other-run", "completed", "ls -la\nsrc", created = 100),
        )
        val resume = buildProjectResume(project(), emptyList(), emptyList(), recent, null)
        assertEquals("failed-test", resume.latestBuildTestJob?.id)
        assertEquals("Failed", jobStatusLabel(resume.latestBuildTestJob?.status.orEmpty()))
        assertTrue(jobOutcomeNote(resume.latestBuildTestJob!!).contains("failed"))
        assertEquals(listOf("failed-test"), resume.unresolvedJobs.map { it.id })
        assertTrue(resume.suggestedNextStep.contains("failed run operation"))

        val passed = buildProjectResume(project(), emptyList(), emptyList(), listOf(recent[1]), null)
        assertEquals("passed-build", passed.latestBuildTestJob?.id)
        assertTrue(jobOutcomeNote(passed.latestBuildTestJob!!).contains("exit code 0"))
        assertTrue(passed.unresolvedJobs.isEmpty())
        assertEquals("npm run build", jobCommand(passed.latestBuildTestJob!!))
    }

    @Test fun startedBuildIsNotReportedAsPassed() {
        val running = job("started-build", "running", "npm run build", created = 400)
        val resume = buildProjectResume(project(), emptyList(), emptyList(), listOf(running), null)
        assertEquals("started-build", resume.latestBuildTestJob?.id)
        assertEquals("Running", jobStatusLabel(running.status))
        val note = jobOutcomeNote(running)
        assertFalse(note.contains("passed", ignoreCase = true))
        assertFalse(note.contains("exit code 0"))
        assertTrue(note.contains("no verified result"))
        assertEquals(listOf("started-build"), resume.unresolvedJobs.map { it.id })
        assertTrue(resume.suggestedNextStep.contains("Wait for the running"))
    }

    @Test fun buildAndTestDetectionUsesRecordedCommandOnly() {
        assertTrue(isBuildOrTestCommand("npm test"))
        assertTrue(isBuildOrTestCommand("python -m unittest discover -v"))
        assertTrue(isBuildOrTestCommand("gradle assembleDebug"))
        assertFalse(isBuildOrTestCommand("ls -la"))
        assertFalse(isBuildOrTestCommand("git status"))
        // Output words alone are not treated as a build/test command.
        val outputOnly = job("legacy", "completed", "all tests passed", created = 100)
        assertFalse(isBuildOrTestCommand(jobCommand(outputOnly)))
        val resume = buildProjectResume(project(), emptyList(), emptyList(), listOf(outputOnly), null)
        assertNull(resume.latestBuildTestJob)
    }

    @Test fun detachedChatsFromDeletedProjectsAreNotSelected() {
        // Store.removeProject clears project_id on its chats, so a deleted project's chats become general chats.
        val detached = listOf(chat("detached", 500, project = ""), chat("other", 900, project = "p2"))
        val resume = buildProjectResume(project("p9"), detached, emptyList(), emptyList(), null)
        assertNull(resume.latestConversation)
        assertEquals(ResumeAction.NewChat("p9"), projectResumeAction(resume, "p9"))
    }

    @Test fun archivedProjectExplainsStateAndDoesNotInventWork() {
        val archived = project(archived = true)
        val empty = buildProjectResume(archived, emptyList(), emptyList(), emptyList(), null)
        assertTrue(empty.suggestedNextStep.contains("archived"))
        assertEquals(ResumeAction.NewChat("p1"), projectResumeAction(empty, "p1"))

        val withChat = buildProjectResume(archived, listOf(chat("saved", 200)), emptyList(), emptyList(), null)
        assertEquals("saved", withChat.latestConversation?.id)
        assertEquals(ResumeAction.OpenConversation("saved"), projectResumeAction(withChat, "p1"))
        assertTrue(withChat.suggestedNextStep.contains("Unarchive"))
    }

    @Test fun missingTermuxAndWorkspaceAreReportedWithoutBlockingSavedHistory() {
        val noTermux = buildProjectResume(project(), emptyList(), emptyList(), emptyList(), null, termuxAvailable = false)
        assertFalse(noTermux.termuxAvailable)
        assertFalse(noTermux.workspaceLinked)
        assertTrue(noTermux.suggestedNextStep.contains("Termux is not installed"))

        val savedNoTermux = buildProjectResume(project(), listOf(chat("saved", 200)),
            emptyList(), emptyList(), null, termuxAvailable = false)
        assertTrue(savedNoTermux.suggestedNextStep.contains("Resume \"Chat saved\""))
        assertTrue(savedNoTermux.suggestedNextStep.contains("Termux is not installed"))
        assertEquals("saved", savedNoTermux.latestConversation?.id)

        val emptyLink = ProjectWorkspace("ws-p1", "p1", "saf")
        assertFalse(buildProjectResume(project(), emptyList(), emptyList(), emptyList(), emptyLink).workspaceLinked)
        val linked = ProjectWorkspace("ws-p1", "p1", "saf", sourceUri = "content://tree/demo")
        assertTrue(buildProjectResume(project(), emptyList(), emptyList(), emptyList(), linked).workspaceLinked)
    }

    @Test fun labelsAreTruthfulAndTimestampsRender() {
        assertEquals("run", jobOperationLabel(job("j", "completed")))
        assertEquals("Completed", jobStatusLabel("completed"))
        assertEquals("Failed", jobStatusLabel("failed"))
        assertEquals("Cancelled", jobStatusLabel("cancelled"))
        assertTrue(jobOutcomeNote(job("j", "cancelled")).contains("no pass or fail"))
        assertTrue(resumeTimeLabel(0).isEmpty())
        assertNotNull(resumeTimeLabel(1_700_000_000_000L).takeIf { it.isNotEmpty() })
    }

    @Test fun resumeSectionLivesOnlyInProjectDetailsAndUsesExistingOpenChat() {
        fun source(path: String) = listOf(File(path), File("app/$path"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $path")
        val projectUi = source("src/main/java/dev/aienv/ProjectUi.kt")
        val ui = source("src/main/java/dev/aienv/Ui.kt")
        assertTrue(projectUi.contains("Project Resume"))
        assertTrue(projectUi.contains("vm.projectResume(project)"))
        assertTrue(projectUi.contains("ResumeAction.OpenConversation"))
        assertTrue(projectUi.contains("vm.openChat(action.conversationId)"))
        assertTrue(projectUi.contains("ResumeAction.NewChat"))
        assertTrue(projectUi.contains("vm.openChat(null, action.projectId)"))
        assertTrue(projectUi.contains("enabled = !vm.busy"))
        // Project Details only renders Resume after the project lookup found an existing record.
        val lookup = projectUi.indexOf("val project = vm.projects.firstOrNull { it.id == selected }")
        val card = projectUi.indexOf("ProjectResumeCard(project, resume")
        assertTrue(lookup > 0 && card > lookup)
        // The homepage/chat screen must not gain the Project Resume section.
        assertFalse(ui.contains("ProjectResumeCard"))
        assertFalse(ui.contains("Project Resume"))
    }
}
