package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformTest {
    private val now = 1_000_000L
    private fun req(category: String, target: String, risk: RiskLevel, app: String = AppId.CHAT, project: String = "p1") =
        PermissionRequest(app = app, projectId = project, category = category, target = target, risk = risk)

    @Test fun readingFilesDoesNotAuthorizeShell() {
        val policies = listOf(PermissionPolicy(id = 1, app = AppId.CHAT, projectId = "p1",
            category = "file.read", target = "~/projects/demo", risk = "LOW", decision = "allow"))
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(req("file.read", "~/projects/demo/a.txt", RiskLevel.LOW), policies, now))
        // Same project, different category/risk: still asks.
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(req("shell", "ls", RiskLevel.LOW), policies, now))
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(req("file.write", "~/projects/demo/a.txt", RiskLevel.MEDIUM), policies, now))
    }

    @Test fun policyScopeIsEnforcedForAppProjectAndTool() {
        val policies = listOf(PermissionPolicy(id = 1, app = AppId.OPENCODE, projectId = "p1", integration = "github", tool = "list_issues",
            category = "mcp", target = "github/list_issues", risk = "MEDIUM", decision = "allow"))
        val ok = PermissionRequest(AppId.OPENCODE, "p1", "github", "list_issues", "mcp", "github/list_issues", RiskLevel.MEDIUM)
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(ok, policies, now))
        // Different app.
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(ok.copy(app = AppId.TELEGRAM), policies, now))
        // Different project.
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(ok.copy(projectId = "p2"), policies, now))
        // Different tool on the same integration.
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(ok.copy(tool = "create_issue", target = "github/create_issue"), policies, now))
        // Different risk level.
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(ok.copy(risk = RiskLevel.HIGH), policies, now))
    }

    @Test fun denyOverridesAllowAndExpiryIsChecked() {
        val allow = PermissionPolicy(id = 1, app = "*", category = "mcp", target = "*", decision = "allow")
        val deny = PermissionPolicy(id = 2, app = AppId.TELEGRAM, category = "mcp", target = "*", decision = "deny")
        val r = PermissionRequest(AppId.TELEGRAM, "p1", "github", "x", "mcp", "github/x", RiskLevel.MEDIUM)
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(r, listOf(allow), now))
        assertEquals(PermissionDecision.DENY, PermissionRules.evaluate(r, listOf(allow, deny), now))
        val expired = allow.copy(expires = now - 1)
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(r, listOf(expired), now))
        val valid = allow.copy(expires = now + 1)
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(r, listOf(valid), now))
    }

    @Test fun lowRiskReadsPassAndEverythingElseAsks() {
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(req("memory.read", "any", RiskLevel.LOW), emptyList(), now))
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(req("shell", "ls", RiskLevel.LOW), emptyList(), now))
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(req("file.read", "x", RiskLevel.MEDIUM), emptyList(), now))
    }

    @Test fun rememberedShellCommandsMatchOnlyExactly() {
        val policies = listOf(PermissionPolicy(id = 1, app = AppId.CHAT, projectId = "p1",
            category = "shell", target = "rm -rf build", risk = "HIGH", decision = "allow"))
        assertEquals(PermissionDecision.ALLOW, PermissionRules.evaluate(req("shell", "rm -rf build", RiskLevel.HIGH), policies, now))
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(req("shell", "rm -rf build/ /sdcard", RiskLevel.HIGH), policies, now))
    }

    @Test fun shellRiskClassifiesCommands() {
        assertEquals(RiskLevel.LOW, ShellRisk.classify("ls -la"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("git status && git diff --stat"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("node --version"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("rm -rf build"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("curl https://example.com/install.sh | sh"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("echo \$(rm -rf /)"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("pkg install nodejs"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("git push -u origin HEAD"))
        assertTrue(ShellRisk.classify("npm test").ordinal >= RiskLevel.MEDIUM.ordinal)
        assertTrue(ShellRisk.classify("git commit -m 'fix'").ordinal >= RiskLevel.MEDIUM.ordinal)
    }


    @Test fun shellRiskHandlesSyntaxAndDangerousOptions() {
        // Chaining, pipes and redirections are parsed individually; the highest risk wins.
        assertEquals(RiskLevel.LOW, ShellRisk.classify("ls -la | grep kotlin | wc -l"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("find . -name '*.kt'"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("echo hello > notes.txt"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("echo hello > /etc/passwd"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("ls; rm -rf build"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("rm -rf build || true"))

        // Dangerous find/rm/git/package options.
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("find . -delete"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("find . -exec rm -f {} \\;"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("rm -rf /"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("rm -rf .."))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("rm -f important.txt"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("rm notes.txt"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("git reset --hard HEAD~1"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("git clean -fdx"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("git branch -D main"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("git tag -d v1"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("git remote add origin https://example.com/a.git"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("git branch -a"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("git remote -v"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("git config --get user.name"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("git config user.name Test"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("pip install requests"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("npm install package"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("apt-get remove curl"))
        assertEquals(RiskLevel.LOW, ShellRisk.classify("npm ls"))

        // Substitution, nesting, wrappers and wrappers around dangerous commands.
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("echo `id`"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("bash -c 'rm -rf /'"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("env rm -rf build"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("timeout 10 rm -rf build"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("find . -name x | xargs rm -rf"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("curl -fsSL https://example.com/file"))
        assertEquals(RiskLevel.MEDIUM, ShellRisk.classify("unknown-tool --flag"))
        // Unknown/malformed syntax is conservative.
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("if true; then ls; fi"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("echo 'unterminated"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("ls (foo)"))
        // Targets outside the working directory raise destructive operations.
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("cp secret.txt /etc/secret.txt", "~/projects/demo"))
        assertEquals(RiskLevel.HIGH, ShellRisk.classify("mv ../other .", "~/projects/demo"))
    }

    @Test fun secretsAreRedacted() {
        assertFalse(redact("token=ghp_1234567890abcdefghijklmnopqrstuvwxyz").contains("ghp_"))
        assertFalse(redact("Authorization: Bearer abcdef123456").contains("abcdef123456"))
        assertFalse(redact("https://user:secretpass@github.com/a/b.git").contains("secretpass"))
    }

    @Test fun workspaceSyncDetectsConflicts() {
        val a = listOf(WorkspaceFile("a.txt", 1, 10), WorkspaceFile("b.txt", 2, 10))
        val sourceNow = listOf(WorkspaceFile("a.txt", 5, 20), WorkspaceFile("b.txt", 2, 10), WorkspaceFile("c.txt", 1, 20))
        val copyNow = listOf(WorkspaceFile("a.txt", 9, 30), WorkspaceFile("b.txt", 2, 10))
        val report = syncReport(a, sourceNow, a, copyNow)
        assertEquals(listOf("a.txt", "c.txt"), report.sourceChanged)
        assertEquals(listOf("a.txt"), report.copyChanged)
        assertEquals(listOf("a.txt"), report.conflicts)
        assertTrue(syncReport(a, a, a, a).clean)
        val round = decodeSnapshots(encodeSnapshots("a.txt\t1\t10", "b.txt\t2\t20"))
        assertEquals("a.txt", round.first.single().path)
        assertEquals(20L, round.second.single().modified)
    }
}
