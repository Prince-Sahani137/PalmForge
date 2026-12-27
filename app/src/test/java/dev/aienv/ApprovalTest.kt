package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ApprovalTest {
    private var now = 10_000L
    private val ids = AtomicInteger(0)
    private fun queue(ttl: Long = 60_000L) = ApprovalQueue(clock = { now }, ttlMs = ttl, idFactory = { "a${ids.incrementAndGet()}" })
    private fun req(command: String, cwd: String = "~/projects/demo", app: String = AppId.CHAT, project: String = "p1") =
        PermissionRequest(app = app, projectId = project, category = "shell", tool = "run", target = command, risk = RiskLevel.HIGH, cwd = cwd)

    @Test fun approvalsAreIndependentAndConsumedOnce() {
        val q = queue()
        val a = q.add(req("rm -rf build"), "run A", "chat")!!
        val b = q.add(req("git status"), "run B", "chat")!!
        assertTrue(a.id != b.id)
        assertTrue(a.operationKey != b.operationKey)
        val execA = AtomicInteger()
        val execB = AtomicInteger()

        // Approve A while B is still pending: B stays queued and untouched.
        val da = q.decide(a.id, true)
        assertEquals(ApprovalOutcome.APPROVED, da.outcome)
        if (da.outcome == ApprovalOutcome.APPROVED) execA.incrementAndGet()
        assertEquals(listOf(b.id), q.list().map { it.id })

        // Replaying A (double tap / stale dialog) cannot execute it again.
        val replay = q.decide(a.id, true)
        assertEquals(ApprovalOutcome.DUPLICATE, replay.outcome)
        assertEquals(1, execA.get())

        // Approving B works; A's replay never touches B.
        val db = q.decide(b.id, true)
        assertEquals(ApprovalOutcome.APPROVED, db.outcome)
        if (db.outcome == ApprovalOutcome.APPROVED) execB.incrementAndGet()
        assertEquals(0, q.pendingCount())
        assertEquals(1, execA.get())
        assertEquals(1, execB.get())
    }

    @Test fun rejectingOneLeavesOtherPending() {
        val q = queue()
        val a = q.add(req("ls"), "A", "chat")!!
        val b = q.add(req("pwd"), "B", "chat")!!
        assertEquals(ApprovalOutcome.DENIED, q.decide(a.id, false).outcome)
        assertEquals(b.id, q.list().single().id)
        assertEquals(ApprovalOutcome.APPROVED, q.decide(b.id, true).outcome)
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(a.id, true).outcome)
    }

    @Test fun expiredApprovalCannotBeApprovedAndIsCleanedUp() {
        val q = queue(ttl = 100)
        val a = q.add(req("rm -rf /"), "danger", "chat")!!
        now += 101
        val d = q.decide(a.id, true)
        assertEquals(ApprovalOutcome.EXPIRED, d.outcome)
        assertEquals(0, q.pendingCount())
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(a.id, true).outcome)
        assertNull(q.peek(a.id))
    }

    @Test fun changingQueueTtlAppliesToNewApprovals() {
        val q = queue(ttl = 60_000L)
        val old = q.add(req("ls"), "old", "chat")!!
        assertEquals(old.createdAt + 60_000L, old.expiresAt)
        q.ttlMs = 10 * 60_000L
        val fresh = q.add(req("pwd"), "fresh", "chat")!!
        assertEquals(fresh.createdAt + 10 * 60_000L, fresh.expiresAt)
        now += 60_001L
        assertEquals(listOf(old.id), q.expireDue().map { it.id })
        assertNotNull(q.peek(fresh.id))
    }

    @Test fun cancellationAndSessionCleanupStopWaiters() {
        val q = queue()
        val a = q.add(req("ls"), "A", "chat:1:p1")!!
        val b = q.add(req("pwd"), "B", "telegram:2:p1")!!
        assertEquals(ApprovalOutcome.CANCELLED, q.cancel(a.id).outcome)
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(a.id, true).outcome)
        val cancelled = q.cancelSession("telegram:2:p1")
        assertEquals(listOf(b.id), cancelled.map { it.id })
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(b.id, true).outcome)
        assertEquals(ApprovalOutcome.UNKNOWN, q.decide("does-not-exist", true).outcome)

        val c = q.add(req("ls"), "C", "chat")!!
        assertEquals(listOf(c.id), q.cancelAll().map { it.id })
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(c.id, true).outcome)
    }

    @Test fun approvalBindsToExactCommandCwdTargetAndSession() {
        val q = queue()
        val original = req("rm -rf build")
        val p = q.add(original, "run", "chat")!!
        assertTrue(p.binds(original))
        // Any material change invalidates the approval.
        assertFalse(p.binds(original.copy(target = "rm -rf src")))
        assertFalse(p.binds(original.copy(cwd = "~/projects/other")))
        assertFalse(p.binds(original.copy(tool = "different")))
        assertFalse(p.binds(original.copy(risk = RiskLevel.MEDIUM)))
        assertFalse(p.binds(original.copy(projectId = "p2")))
    }

    @Test fun concurrentDoubleApprovalExecutesExactlyOnce() {
        val q = queue()
        val entry = q.add(req("rm -rf build"), "run", "chat")!!
        val exec = AtomicInteger()
        val threads = 8
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        repeat(threads) {
            pool.submit {
                ready.countDown()
                go.await()
                val d = q.decide(entry.id, true)
                if (d.outcome == ApprovalOutcome.APPROVED) exec.incrementAndGet()
            }
        }
        ready.await(5, TimeUnit.SECONDS)
        go.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, exec.get())
        assertEquals(0, q.pendingCount())
    }

    @Test fun recreatedActivityKeepsQueuedApprovalWhileProcessRestartDropsIt() {
        val q = queue()
        val entry = q.add(req("ls"), "list", "chat")!!
        // Configuration change: same queue, UI re-reads by immutable ID.
        assertNotNull(q.peek(entry.id))
        assertEquals(entry.id, q.list().single().id)
        // Process death: a fresh queue has no old pending actions and rejects old IDs.
        val fresh = queue()
        assertTrue(fresh.list().isEmpty())
        assertEquals(ApprovalOutcome.UNKNOWN, fresh.decide(entry.id, true).outcome)
        // The old in-memory queue still cannot execute twice.
        assertEquals(ApprovalOutcome.APPROVED, q.decide(entry.id, true).outcome)
        assertEquals(ApprovalOutcome.DUPLICATE, q.decide(entry.id, true).outcome)
    }

    @Test fun queueHasBoundedPendingCapacity() {
        val q = queue()
        repeat(32) { assertNotNull(q.add(req("ls $it"), "op $it", "chat")) }
        assertNull(q.add(req("ls overflow"), "overflow", "chat"))
        assertEquals(32, q.pendingCount())
    }

    @Test fun riskExplanationsAreSpecificAndKeepFullTarget() {
        val shell = PermissionRequest(app = AppId.CHAT, category = "shell", target = "rm -rf build && echo done", risk = RiskLevel.HIGH, cwd = "~/projects/demo")
        assertTrue(shell.riskExplanation().contains("Termux"))
        assertTrue(shell.riskExplanation().contains("not a security sandbox"))
        assertTrue(shell.bindingKey().contains("rm -rf build && echo done"))
        val mcp = PermissionRequest(app = AppId.CHAT, category = "mcp", tool = "delete_repo", target = "gh/delete_repo\n{\"repo\":\"a/b\"}", risk = RiskLevel.HIGH)
        assertTrue(mcp.riskExplanation().contains("untrusted"))
        val apk = PermissionRequest(app = AppId.DEVICE, category = "device.apk.install", target = "app.apk", risk = RiskLevel.HIGH)
        assertTrue(apk.riskExplanation().contains("APK installer"))
        val imported = PermissionRequest(app = AppId.CHAT, category = "workspace.import", target = "import into ~/projects/demo", risk = RiskLevel.HIGH, cwd = "~/projects/demo")
        assertTrue(imported.riskExplanation().contains("overwrite"))
        val exported = PermissionRequest(app = AppId.CHAT, category = "project.export", target = "export demo to Downloads", risk = RiskLevel.MEDIUM, cwd = "~/projects/demo")
        assertTrue(exported.riskExplanation().contains("Downloads"))
        assertTrue(exported.riskExplanation().contains("secrets"))
    }
}
