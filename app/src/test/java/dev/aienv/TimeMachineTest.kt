package dev.aienv

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class TimeMachineTest {
    private data class Run(val code: Int, val text: String)

    private lateinit var home: File
    private val script: File = listOf(File("src/main/assets/project.sh"), File("app/src/main/assets/project.sh"))
        .first { it.isFile }

    private val project = Project(id = "p1", name = "Demo", slug = "demo")

    @Before
    fun setUp() {
        home = Files.createTempDirectory("palmforge-tm-test").toFile()
        File(home, "projects").mkdirs()
    }

    @After
    fun tearDown() {
        home.deleteRecursively()
    }

    // ---- Pure JVM tests ----

    @Test
    fun snapshotIdsAndPathsAreStrictlyValidated() {
        assertTrue(validSnapshotId("s-20260101-120000-0123abcd"))
        assertFalse(validSnapshotId("s-20260101-120000-0123ABCD"))
        assertFalse(validSnapshotId("../../etc/passwd"))
        assertFalse(validSnapshotId("s-20260101-120000-0123abcd/.."))
        assertFalse(validSnapshotId("s-20260101-120000-0123abcd\n"))
        assertFalse(validSnapshotId(""))
        assertFalse(validSnapshotId("s-20260101-120000-0123abc"))
    }

    @Test
    fun descriptionIsSingleLineAndControlFree() {
        assertEquals("hello world", sanitizeSnapshotDescription("  hello\tworld\n "))
        assertEquals("ab", sanitizeSnapshotDescription("a\u0000b"))
        assertEquals(TimeMachineLimits.MAX_DESCRIPTION_LENGTH, sanitizeSnapshotDescription("x".repeat(500)).length)
        assertEquals("", sanitizeSnapshotDescription("\n\t"))
    }

    @Test
    fun parsesSnapshotListAndIgnoresMalformedOrUnsafeLines() {
        val sha = "a".repeat(64)
        val sha2 = "b".repeat(64)
        val text = listOf(
            "TM_LIST",
            "SNAP\ts-20260101-120000-11111111\t1000\t2\t10\t120\tOlder\tfirst\t$sha\t$sha2",
            "SNAP\ts-20260101-120000-11111111\t9999\t9\t9\t999\tDuplicate\t\t$sha\t$sha2",
            "SNAP\ts-20260102-120000-22222222\t2000\t0\t0\t22\tNewer\t\t$sha\t$sha2\t150",
            "SNAP\t../../bad\t3000\t1\t1\t50\tBad\t\t$sha\t$sha2",
            "SNAP\ts-20260103-120000-33333333\t3000\t1\t1\t50\tBad hash\t\tnothex\t$sha2",
            "SNAP\ts-20260103-120000-33333333\t3000\t1",
            "garbage",
            "TM_LIST_END",
        ).joinToString("\n")
        val list = parseSnapshotList(text)
        assertEquals(listOf("s-20260102-120000-22222222", "s-20260101-120000-11111111"), list.map { it.id })
        assertEquals(2000_000L, list[0].created)
        assertEquals(2, list[1].fileCount)
        assertEquals("Older", list[1].name)
        assertEquals("first", list[1].description)
        assertEquals(sha, list[1].archiveSha256)
        assertEquals(150L, list[0].storedBytes)
        assertEquals(120L, list[1].storedBytes)
        assertEquals(150L, snapshotStoredBytes(list[0]))
    }

    @Test
    fun parsesCommandOutputsAndRejectsInvalidIds() {
        val a = "s-20260101-120000-11111111"
        val b = "s-20260101-120000-22222222"
        assertEquals(a, parseSnapshotCreateOutput("noise\nCREATED\t$a\n"))
        assertNull(parseSnapshotCreateOutput("CREATED\t../bad"))
        assertEquals(a, parseSnapshotDeleteOutput("DELETED\t$a"))
        assertEquals(a to b, parseSnapshotRestoreOutput("RESTORED\t$a\t$b"))
        assertNull(parseSnapshotRestoreOutput("RESTORED\t$a\t../bad"))
    }

    @Test
    fun parsesCompareDiffWithShaContentRules() {
        val before = mapOf("a.txt" to "1", "sub/b.txt" to "2", "gone.txt" to "3")
        val after = mapOf("a.txt" to "1", "sub/b.txt" to "X", "new.txt" to "4")
        val diff = compareSnapshotHashes(before, after)
        assertEquals(listOf("new.txt"), diff.added)
        assertEquals(listOf("sub/b.txt"), diff.modified)
        assertEquals(listOf("gone.txt"), diff.removed)
        assertEquals(3, diff.totalChanges)

        val parsed = parseSnapshotDiff(
            listOf(
                "TM_DIFF",
                "ADD\tsub/new.txt",
                "MOD\t.hidden file",
                "REM\told/name.txt",
                "ADD\t../escape.txt",
                "MOD\t/absolute.txt",
                "REM\t.git/HEAD",
                "ADD\tbad\\path",
                "ADD\tbad:path",
                "ADD\tbad\u0001path",
                "TM_DIFF_END",
            ).joinToString("\n")
        )
        assertEquals(listOf("sub/new.txt"), parsed.added)
        assertEquals(listOf(".hidden file"), parsed.modified)
        assertEquals(listOf("old/name.txt"), parsed.removed)
    }

    @Test
    fun storageUsageAndLimitsAreReported() {
        fun snap(id: String, bytes: Long) = ProjectSnapshot(id, "n", 1000, "", 1, bytes, bytes,
            "a".repeat(64), "b".repeat(64))
        val small = listOf(snap("s-20260101-120000-11111111", 1000))
        assertFalse(snapshotStorageNearLimit(small))
        assertEquals(1000L, snapshotStorageUsed(small))
        val heavy = listOf(snap("s-20260101-120000-11111111", TimeMachineLimits.STORAGE_LIMIT_BYTES * 80 / 100))
        assertTrue(snapshotStorageNearLimit(heavy))
        val many = (1..TimeMachineLimits.MAX_SNAPSHOTS).map { snap("s-20260101-120000-${it.toString(16).padStart(8, '0')}", 1) }
        assertTrue(snapshotStorageNearLimit(many))
        // Real on-disk bytes (archive + manifest + metadata) drive the usage total when reported.
        val withMeta = snap("s-20260101-120000-11111111", 100).copy(storedBytes = 180)
        assertEquals(180L, snapshotStoredBytes(withMeta))
        assertEquals(180L, snapshotStorageUsed(listOf(withMeta)))
        assertTrue(snapshotTitle(withMeta.copy(description = "")).startsWith("Snapshot from "))
        assertEquals("Snapshot", snapshotTitle(withMeta.copy(description = "", created = 0L)))
        assertEquals("first edit", snapshotTitle(withMeta.copy(description = "first edit")))
        val safety = withMeta.copy(description = "Safety checkpoint before restoring s-20260101-120000-22222222")
        assertEquals("Safety checkpoint", snapshotTitle(safety))
        assertEquals("Before restoring s-20260101-120000-22222222", snapshotDetail(safety))
    }

    @Test
    fun supportDistinguishesTermuxManagedAndSafOnlyProjects() {
        assertEquals(TimeMachineSupport.Supported, timeMachineSupport(project, null))
        val managed = project.copy(workspaceKind = "managed")
        assertEquals(TimeMachineSupport.Supported, timeMachineSupport(managed, ProjectWorkspace("w", "p1", "managed")))
        val saf = project.copy(workspaceKind = "saf")
        val linked = ProjectWorkspace("w", "p1", "saf", sourceUri = "content://tree/x")
        assertEquals(TimeMachineSupport.SafOnly("content://tree/x"), timeMachineSupport(saf, linked))
        assertEquals(TimeMachineSupport.MissingWorkspace, timeMachineSupport(saf, null))
        assertEquals(TimeMachineSupport.MissingWorkspace, timeMachineSupport(saf, ProjectWorkspace("w", "p1", "saf")))
    }

    @Test
    fun restoreAndDeleteAlwaysRequireHighRiskApproval() {
        val id = "s-20260101-120000-11111111"
        val restore = snapshotRestoreRequest(AppId.CHAT, project, id)
        assertEquals(RiskLevel.HIGH, restore.risk)
        assertEquals("project.restore", restore.category)
        assertTrue(restore.target.contains(project.termuxPath))
        assertTrue(restore.target.contains(id))
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(restore, emptyList()))
        assertFalse(restore.risk == RiskLevel.LOW && restore.category in setOf("project.read"))

        val delete = snapshotDeleteRequest(AppId.CHAT, project, id)
        assertEquals(RiskLevel.HIGH, delete.risk)
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(delete, emptyList()))

        // A saved allow for another snapshot or another project must never authorize this restore.
        val allowOther = PermissionPolicy(id = 1, app = AppId.CHAT, category = "project.restore",
            target = "${project.termuxPath}\ns-20260101-120000-22222222", risk = "HIGH", decision = "allow")
        assertEquals(PermissionDecision.ASK, PermissionRules.evaluate(restore, listOf(allowOther)))
        val deny = PermissionPolicy(id = 2, app = AppId.CHAT, projectId = "p1", category = "project.restore",
            decision = "deny")
        assertEquals(PermissionDecision.DENY, PermissionRules.evaluate(restore, listOf(deny)))
        assertTrue(restore.bindingKey() != delete.bindingKey())
        assertFalse(canRememberApproval(restore))
        assertFalse(canRememberApproval(delete))
        assertTrue(canRememberApproval(snapshotCreateRequest(AppId.CHAT, project)))
    }

    @Test
    fun workspaceSyncBehaviorIsUnchanged() {
        val a = listOf(WorkspaceFile("a.txt", 1, 10), WorkspaceFile("b.txt", 2, 10))
        val src = listOf(WorkspaceFile("a.txt", 5, 20), WorkspaceFile("b.txt", 2, 10), WorkspaceFile("c.txt", 1, 20))
        val report = syncReport(a, src, a, listOf(WorkspaceFile("a.txt", 9, 30), WorkspaceFile("b.txt", 2, 10)))
        assertEquals(listOf("a.txt", "c.txt"), report.sourceChanged)
        assertEquals(listOf("a.txt"), report.copyChanged)
        assertEquals(listOf("a.txt"), report.conflicts)
        assertFalse(report.clean)
        assertTrue(syncReport(a, a, a, a).clean)
    }

    // ---- Integration tests against assets/project.sh in a temp HOME ----

    private fun run(op: String, slug: String, arg: String = "", env: Map<String, String> = emptyMap()): Run {
        val pb = ProcessBuilder("bash", "-c", script.readText(), "palmforge", op, slug, arg)
        pb.redirectErrorStream(true)
        pb.environment()["HOME"] = home.absolutePath
        pb.environment().putAll(env)
        val p = pb.start()
        p.outputStream.close()
        val text = p.inputStream.bufferedReader().readText()
        assertTrue("project.sh $op timed out", p.waitFor(120, TimeUnit.SECONDS))
        return Run(p.exitValue(), text)
    }

    private fun projectDir(slug: String = "demo"): File = File(home, "projects/$slug")
    private fun snapRoot(slug: String = "demo"): File = File(home, ".palmforge/snapshots/$slug")

    private fun write(path: String, content: String) {
        val f = File(projectDir(), path)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun seedProject() {
        projectDir().mkdirs()
    }

    private fun createSnapshot(slug: String = "demo", description: String = ""): String {
        val r = run("tm-create", slug, description)
        assertEquals(r.text, 0, r.code)
        return parseSnapshotCreateOutput(r.text) ?: error("no snapshot id in: ${r.text}")
    }

    private fun snapshots(slug: String = "demo"): List<ProjectSnapshot> {
        val r = run("tm-list", slug)
        assertEquals(r.text, 0, r.code)
        return parseSnapshotList(r.text)
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun createsListsAndVerifiesSnapshotWithHiddenNestedFilesAndExclusions() {
        seedProject()
        write("a.txt", "hello\n")
        write(".env", "SECRET=local\n")
        write("sub/dir/file name.txt", "spaced\n")
        write(".hidden/nested.txt", "hidden\n")
        write(".git/HEAD", "ref: refs/heads/main\n")
        write("node_modules/pkg/index.js", "dep\n")
        write("build/out.txt", "generated\n")
        write("dist/bundle.js", "generated\n")
        write("__pycache__/x.pyc", "cache\n")
        write("venv/bin/python", "venv\n")

        val first = createSnapshot(description = "  first\nline\twith control  ")
        val second = createSnapshot(description = "second")
        assertTrue(validSnapshotId(first))
        assertTrue(validSnapshotId(second))
        assertTrue(first != second)

        val list = snapshots()
        assertEquals(2, list.size)
        val s = list.first { it.id == first }
        assertEquals(4, s.fileCount)
        assertEquals(6L + 13L + 7L + 7L, s.totalBytes)
        assertEquals("first line with control", s.description)
        assertTrue(s.archiveBytes > 0)
        assertEquals(64, s.archiveSha256.length)
        assertEquals(64, s.manifestSha256.length)
        assertFalse(list[0].created < list[1].created)

        val dir = File(snapRoot(), first)
        assertTrue(File(dir, "complete").isFile)
        assertTrue(File(dir, "meta").isFile)
        assertTrue(File(dir, "files.tsv").isFile)
        assertEquals(s.archiveSha256, sha256(File(dir, "snapshot.zip")))
        assertEquals(s.manifestSha256, sha256(File(dir, "files.tsv")))
        val onDisk = dir.listFiles()!!.filter { it.isFile }.sumOf { it.length() }
        assertEquals(onDisk, s.storedBytes)
        assertTrue(s.storedBytes > s.archiveBytes)
        val manifest = File(dir, "files.tsv").readText()
        assertTrue(manifest.contains(".env"))
        assertTrue(manifest.contains(".hidden/nested.txt"))
        assertTrue(manifest.contains("sub/dir/file name.txt"))
        assertFalse(manifest.contains(".git"))
        assertFalse(manifest.contains("node_modules"))
        assertFalse(manifest.contains("build/"))
        assertFalse(manifest.contains("dist/"))
        assertFalse(manifest.contains("__pycache__"))
        assertFalse(manifest.contains("venv/"))
        // Restrictive permissions on the metadata and archive.
        val perms = Files.getPosixFilePermissions(File(dir, "snapshot.zip").toPath())
        assertTrue(perms.none { it.name.startsWith("GROUP") || it.name.startsWith("OTHERS") })
    }

    @Test
    fun supportsEmptyProjectsAndRestoresThem() {
        seedProject()
        val id = createSnapshot()
        val s = snapshots().single()
        assertEquals(0, s.fileCount)
        assertEquals(0L, s.totalBytes)
        assertEquals(22L, s.archiveBytes)
        val r = run("tm-restore", "demo", id)
        assertEquals(r.text, 0, r.code)
        val restored = parseSnapshotRestoreOutput(r.text)
        assertNotNull(restored)
        assertEquals(id, restored!!.first)
        assertTrue(validSnapshotId(restored.second))
        assertEquals(2, snapshots().size)
        assertTrue(projectDir().isDirectory)
        assertTrue(projectDir().listFiles()!!.isEmpty())
    }

    @Test
    fun rejectsSymlinksSpecialFilesUnreadableAndUnsafeNames() {
        seedProject()
        write("ok.txt", "ok")
        Files.createSymbolicLink(File(projectDir(), "link").toPath(), java.nio.file.Paths.get("ok.txt"))
        val symlink = run("tm-create", "demo", "")
        assertTrue(symlink.text, symlink.code != 0)
        assertTrue(symlink.text, symlink.text.contains("symlink or special file", ignoreCase = true))
        assertTrue(snapshots().isEmpty())
        File(projectDir(), "link").delete()

        val mkfifo = ProcessBuilder("mkfifo", File(projectDir(), "pipe").absolutePath).start().waitFor()
        if (mkfifo == 0) {
            val special = run("tm-create", "demo", "")
            assertTrue(special.code != 0)
            assertTrue(special.text.contains("symlink or special file", ignoreCase = true))
            File(projectDir(), "pipe").delete()
        }

        write("bad:name.txt", "colon")
        val colon = run("tm-create", "demo", "")
        assertTrue(colon.code != 0)
        assertTrue(colon.text.contains("unsafe or unsupported file name", ignoreCase = true))
        File(projectDir(), "bad:name.txt").delete()

        val unreadable = File(projectDir(), "secret.txt")
        unreadable.writeText("hidden")
        unreadable.setReadable(false)
        assumeFalse("unreadable test cannot run as root", unreadable.canRead())
        val r = run("tm-create", "demo", "")
        unreadable.setReadable(true)
        assertTrue(r.code != 0)
        assertTrue(r.text.contains("could not read file", ignoreCase = true))
        assertTrue(snapshots().isEmpty())
    }

    @Test
    fun enforcesFileCountPerFileTotalAndDepthLimits() {
        seedProject()
        for (i in 1..1001) File(projectDir(), "f$i.txt").writeText("")
        val many = run("tm-create", "demo", "")
        assertTrue(many.code != 0)
        assertTrue(many.text.contains("more than 1000 files"))
        assertTrue(snapshots().isEmpty())
        projectDir().deleteRecursively()
        projectDir().mkdirs()

        RandomAccessFile(File(projectDir(), "big.bin"), "rw").use { it.setLength(20_000_001) }
        val big = run("tm-create", "demo", "")
        assertTrue(big.code != 0)
        assertTrue(big.text.contains("20 MB per-file limit"))
        File(projectDir(), "big.bin").delete()

        var nested = projectDir()
        for (i in 1..21) {
            nested = File(nested, "d$i")
            nested.mkdirs()
        }
        File(nested, "deep.txt").writeText("deep")
        val tooDeep = run("tm-create", "demo", "")
        assertTrue(tooDeep.code != 0)
        assertTrue(tooDeep.text.contains("20-level limit"))
        nested.deleteRecursively()
        projectDir().deleteRecursively()
        projectDir().mkdirs()

        for (i in 1..6) RandomAccessFile(File(projectDir(), "part$i.bin"), "rw").use { it.setLength(17_000_000) }
        val total = run("tm-create", "demo", "")
        assertTrue(total.code != 0)
        assertTrue(total.text.contains("100 MB snapshot limit"))
        assertTrue(snapshots().isEmpty())
    }

    @Test
    fun comparesAdditionsModificationsAndRemovalsUsingContentHashes() {
        seedProject()
        write("same.txt", "same\n")
        write("change.txt", "before\n")
        write("remove.txt", "gone\n")
        write(".env", "one\n")
        val first = createSnapshot(description = "before")
        write("change.txt", "after\n")
        File(projectDir(), "remove.txt").delete()
        write("added/extra.txt", "new\n")
        write(".env", "two\n")
        val second = createSnapshot(description = "after")

        val cmp = run("tm-compare", "demo", "$first $second")
        assertEquals(cmp.text, 0, cmp.code)
        val diff = parseSnapshotDiff(cmp.text)
        assertEquals(listOf("added/extra.txt"), diff.added)
        assertEquals(listOf(".env", "change.txt"), diff.modified)
        assertEquals(listOf("remove.txt"), diff.removed)
        assertEquals(4, diff.totalChanges)

        val same = run("tm-compare", "demo", "$first $first")
        assertTrue(same.code != 0)
        val traversal = run("tm-compare", "demo", "../x $second")
        assertTrue(traversal.code != 0)
    }

    @Test
    fun restoresSnapshotPreservesGitAndGeneratedFoldersAndCreatesSafetyCheckpoint() {
        seedProject()
        write("a.txt", "hello\n")
        write("sub/b.txt", "world\n")
        write(".hidden", "dot\n")
        val target = createSnapshot(description = "good")
        write("a.txt", "changed\n")
        File(projectDir(), "sub/b.txt").delete()
        write("new.txt", "new\n")
        write(".git/HEAD", "ref: refs/heads/main\n")
        write("node_modules/pkg/index.js", "dep\n")
        write("build/out.txt", "generated\n")
        val r = run("tm-restore", "demo", target)
        assertEquals(r.text, 0, r.code)
        val restored = parseSnapshotRestoreOutput(r.text)
        assertNotNull(restored)
        assertEquals(target, restored!!.first)
        val safetyId = restored.second
        assertTrue(validSnapshotId(safetyId))

        assertEquals("hello\n", File(projectDir(), "a.txt").readText())
        assertEquals("world\n", File(projectDir(), "sub/b.txt").readText())
        assertEquals("dot\n", File(projectDir(), ".hidden").readText())
        assertFalse(File(projectDir(), "new.txt").exists())
        assertEquals("ref: refs/heads/main\n", File(projectDir(), ".git/HEAD").readText())
        assertEquals("dep\n", File(projectDir(), "node_modules/pkg/index.js").readText())
        assertEquals("generated\n", File(projectDir(), "build/out.txt").readText())

        val list = snapshots()
        assertEquals(2, list.size)
        assertTrue(list.any { it.id == target })
        val safety = list.first { it.id == safetyId }
        assertEquals(3, safety.fileCount) // a.txt, .hidden, new.txt; .git/node_modules/build are excluded
        val safetyDir = File(snapRoot(), safetyId)
        assertTrue(File(safetyDir, "complete").isFile)
    }

    @Test
    fun failedRestoreRollsBackAndKeepsProjectUsable() {
        seedProject()
        write("build", "snapshot file\n")
        write("keep.txt", "old\n")
        val target = createSnapshot(description = "has file named build")
        // Replace the regular file "build" with a generated directory named "build" so preserving
        // it collides with the restored file and forces rollback.
        File(projectDir(), "build").delete()
        write("build/current.txt", "current dir\n")
        write("keep.txt", "current content\n")

        val r = run("tm-restore", "demo", target)
        assertTrue(r.text, r.code != 0)
        assertTrue(r.text.contains("preserving", ignoreCase = true) || r.text.contains("Restore failed", ignoreCase = true))
        assertTrue(File(projectDir(), "build").isDirectory)
        assertEquals("current dir\n", File(projectDir(), "build/current.txt").readText())
        assertEquals("current content\n", File(projectDir(), "keep.txt").readText())
        assertFalse(File(projectDir(), "build").isFile)
        // The project remains usable: a new snapshot succeeds after rollback.
        assertTrue(snapshots().any { it.id == target })
        assertTrue(createSnapshot().isNotEmpty())
        // No staging/old temp folders were left behind.
        val state = File(home, ".palmforge")
        assertTrue(state.listFiles()!!.none { it.name.startsWith(".tm-") })
    }

    @Test
    fun duplicateProjectNamesAreRejectedAndSnapshotLimitKeepsExistingBackups() {
        seedProject()
        write("A.txt", "upper\n")
        write("a.txt", "lower\n")
        val dup = run("tm-create", "demo", "")
        assertTrue(dup.code != 0)
        assertTrue(dup.text.contains("unsafe or unsupported file name", ignoreCase = true))
        File(projectDir(), "A.txt").delete()
        val ids = mutableListOf<String>()
        repeat(TimeMachineLimits.MAX_SNAPSHOTS) {
            ids += createSnapshot(description = "same description")
        }
        assertEquals(TimeMachineLimits.MAX_SNAPSHOTS, ids.toSet().size)
        val over = run("tm-create", "demo", "")
        assertTrue(over.code != 0)
        assertTrue(over.text.contains("Snapshot limit reached (20 snapshots", ignoreCase = true))
        val remaining = snapshots()
        assertEquals(TimeMachineLimits.MAX_SNAPSHOTS, remaining.size)
        assertTrue(remaining.map { it.id }.containsAll(ids))
    }

    @Test
    fun rejectsCorruptedMaliciousAndRatioBombSnapshots() {
        seedProject()
        write("a.txt", "safe\n")
        val id = createSnapshot()
        val dir = File(snapRoot(), id)
        // Corrupted archive: same size, wrong SHA-256.
        val zip = File(dir, "snapshot.zip")
        val bytes = zip.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xff).toByte()
        zip.writeBytes(bytes)
        val corrupt = run("tm-restore", "demo", id)
        assertTrue(corrupt.code != 0)
        assertTrue(corrupt.text.contains("integrity", ignoreCase = true) || corrupt.text.contains("corrupt", ignoreCase = true))
        assertEquals("safe\n", File(projectDir(), "a.txt").readText())
        assertEquals(listOf(id), snapshots().map { it.id })
        // Manifest with traversal path and matching metadata hash is rejected too.
        val manifestId = createSnapshot()
        val manifestDir = File(snapRoot(), manifestId)
        val badManifest = "d".repeat(64) + "\t../evil.txt\n"
        File(manifestDir, "files.tsv").writeText(badManifest)
        val metaFile = File(manifestDir, "meta")
        metaFile.writeText(metaFile.readText().replace(Regex("(?m)^manifest_sha256=.*$"), "manifest_sha256=${sha256(badManifest)}"))
        val badManifestRun = run("tm-restore", "demo", manifestId)
        assertTrue(badManifestRun.code != 0)
        assertTrue(badManifestRun.text.contains("manifest is invalid", ignoreCase = true))
        assertEquals("safe\n", File(projectDir(), "a.txt").readText())
        // Delete refuses incomplete snapshots and traversal IDs.
        val badId = run("tm-delete", "demo", "../../etc")
        assertTrue(badId.code != 0)
        val missing = run("tm-delete", "demo", "s-20990101-000000-deadbeef")
        assertTrue(missing.code != 0)

        // Malicious archive entry with valid metadata hash/size but unsafe path.
        val badId2 = "s-20990101-000001-aaaaaaaa"
        val badDir = File(snapRoot(), badId2)
        badDir.mkdirs()
        val crafted = File(badDir, "snapshot.zip")
        ZipOutputStream(FileOutputStream(crafted)).use { z ->
            z.putNextEntry(ZipEntry("../escape.txt"))
            z.write("bad".toByteArray())
            z.closeEntry()
        }
        val manifest = "b".repeat(64) + "\tsome.txt\n"
        File(badDir, "files.tsv").writeText(manifest)
        val meta = listOf(
            "id=$badId2", "created=4102444800", "name=Bad", "description=", "files=1",
            "total_bytes=3", "archive_bytes=${crafted.length()}",
            "archive_sha256=${sha256(crafted)}", "manifest_sha256=${sha256(manifest)}",
        ).joinToString("\n") + "\n"
        File(badDir, "meta").writeText(meta)
        File(badDir, "complete").writeText("1\n")
        val malicious = run("tm-compare", "demo", "$badId2 $id")
        assertTrue(malicious.code != 0)
        val malRestore = run("tm-restore", "demo", badId2)
        assertTrue(malRestore.code != 0)
        assertTrue(malRestore.text.contains("unsafe", ignoreCase = true))

        // Compression-ratio bomb with metadata matching the archive.
        val bombId = "s-20990101-000002-bbbbbbbb"
        val bombDir = File(snapRoot(), bombId)
        bombDir.mkdirs()
        val bombZip = File(bombDir, "snapshot.zip")
        ZipOutputStream(FileOutputStream(bombZip)).use { z ->
            z.putNextEntry(ZipEntry("bomb.bin"))
            z.write(ByteArray(400_000))
            z.closeEntry()
        }
        val bombManifest = "c".repeat(64) + "\tbomb.bin\n"
        File(bombDir, "files.tsv").writeText(bombManifest)
        val bombMeta = listOf(
            "id=$bombId", "created=4102444800", "name=Bomb", "description=", "files=1",
            "total_bytes=400000", "archive_bytes=${bombZip.length()}",
            "archive_sha256=${sha256(bombZip)}", "manifest_sha256=${sha256(bombManifest)}",
        ).joinToString("\n") + "\n"
        File(bombDir, "meta").writeText(bombMeta)
        File(bombDir, "complete").writeText("1\n")
        val bomb = run("tm-restore", "demo", bombId)
        assertTrue(bomb.code != 0)
        assertTrue(bomb.text.contains("compression-ratio", ignoreCase = true))
        assertEquals("safe\n", File(projectDir(), "a.txt").readText())
    }

    @Test
    fun deletesSnapshotsExplicitlyAndCleansUpOnProjectDelete() {
        seedProject()
        write("a.txt", "v1\n")
        val first = createSnapshot()
        write("a.txt", "v2\n")
        val second = createSnapshot()
        assertEquals(2, snapshots().size)

        val d = run("tm-delete", "demo", first)
        assertEquals(d.text, 0, d.code)
        assertEquals(first, parseSnapshotDeleteOutput(d.text))
        assertEquals(listOf(second), snapshots().map { it.id })
        assertFalse(File(snapRoot(), first).exists())
        assertTrue(File(snapRoot(), second).isDirectory)

        val del = run("delete", "demo")
        assertEquals(del.text, 0, del.code)
        assertFalse(projectDir().exists())
        assertFalse(snapRoot().exists())
        assertTrue(snapshots().isEmpty())
    }

    @Test
    fun interruptedOrIncompleteOperationsNeverAppearAsValidSnapshots() {
        seedProject()
        write("a.txt", "ok\n")
        val good = createSnapshot()
        // Incomplete snapshot folder without complete marker must be ignored and refused.
        val incomplete = File(snapRoot(), "s-20990101-000003-cccccccc")
        incomplete.mkdirs()
        File(incomplete, "snapshot.zip").writeBytes(File(File(snapRoot(), good), "snapshot.zip").readBytes())
        File(incomplete, "files.tsv").writeBytes(File(File(snapRoot(), good), "files.tsv").readBytes())
        File(incomplete, "meta").writeBytes(File(File(snapRoot(), good), "meta").readBytes())
        assertEquals(listOf(good), snapshots().map { it.id })
        assertTrue(run("tm-restore", "demo", incomplete.name).code != 0)
        assertTrue(run("tm-delete", "demo", incomplete.name).code != 0)

        // Stale temporary creation directory is ignored too.
        val tmp = File(snapRoot(), ".tmp-s-20990101-000004-dddddddd")
        tmp.mkdirs()
        File(tmp, "snapshot.zip").writeBytes(ByteArray(10))
        assertEquals(listOf(good), snapshots().map { it.id })

        // A failing zip command interrupts creation: no partial snapshot remains and temp is cleaned.
        val fakeBin = File(home, "fakebin")
        fakeBin.mkdirs()
        val fakeZip = File(fakeBin, "zip")
        fakeZip.writeText("#!/bin/sh\necho partial > \"\$3\" 2>/dev/null\nexit 1\n")
        fakeZip.setExecutable(true)
        val failed = run("tm-create", "demo", "broken", mapOf("PATH" to "${fakeBin.absolutePath}:${System.getenv("PATH")}"))
        assertTrue(failed.code != 0)
        assertEquals(listOf(good), snapshots().map { it.id })
        val leftovers = snapRoot().listFiles()!!.filter { it.name.startsWith(".tmp-") && it.name != tmp.name }
        assertTrue(leftovers.toString(), leftovers.isEmpty())
        // The original snapshot is still valid and restorable.
        val restore = run("tm-restore", "demo", good)
        assertEquals(restore.text, 0, restore.code)
    }

    @Test
    fun createsAndRestoresUsingPythonFallbackWhenZipIsMissing() {
        val usrBin = File("/usr/bin")
        assumeTrue("requires python3 in /usr/bin", File(usrBin, "python3").canExecute())
        val bin = File(home, "bin-no-zip")
        bin.mkdirs()
        usrBin.listFiles()?.forEach { f ->
            if (f.name == "zip") return@forEach
            runCatching { Files.createSymbolicLink(File(bin, f.name).toPath(), f.toPath()) }
        }
        seedProject()
        write("a.txt", "hello from fallback\n")
        val created = run("tm-create", "demo", "fallback", mapOf("PATH" to bin.absolutePath))
        assertEquals(created.text, 0, created.code)
        val id = parseSnapshotCreateOutput(created.text) ?: error("no id")
        val list = run("tm-list", "demo", env = mapOf("PATH" to bin.absolutePath))
        assertEquals(1, parseSnapshotList(list.text).size)
        write("a.txt", "changed\n")
        val restored = run("tm-restore", "demo", id, mapOf("PATH" to bin.absolutePath))
        assertEquals(restored.text, 0, restored.code)
        assertEquals("hello from fallback\n", File(projectDir(), "a.txt").readText())
    }

    @Test
    fun parsesFilePreviewStatesAndRejectsMalformedPayloads() {
        val enc = { bytes: ByteArray -> Base64.getEncoder().encodeToString(bytes) }
        val encText = { text: String -> enc(text.toByteArray()) }
        val old = "hello\nworld\n"
        val new = "hello\nthere\n"
        val parsed = parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tok\t${encText(old)}\nNEW\tok\t${encText(new)}\nTM_PREVIEW_END\n",
            "src/a.txt",
        ) ?: error("preview not parsed")
        assertEquals(SnapshotPreviewSideState.TEXT, parsed.old.state)
        assertEquals(old, parsed.old.text)
        assertEquals(new, parsed.new.text)

        val added = parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tmissing\t\nNEW\tok\t${encText("new")}\nTM_PREVIEW_END\n", "new.txt",
        )!!
        assertEquals(SnapshotPreviewSideState.MISSING, added.old.state)
        assertEquals("new", added.new.text)

        val large = parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tlarge\t\nNEW\tlarge\t\nTM_PREVIEW_END\n", "big.txt",
        )!!
        assertEquals(SnapshotPreviewSideState.LARGE, large.old.state)
        assertEquals(SnapshotPreviewSideState.LARGE, large.new.state)

        val binary = parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tmissing\t\nNEW\tok\t${enc(byteArrayOf(0, 1, 2, 10))}\nTM_PREVIEW_END\n",
            "image.png",
        )!!
        assertEquals(SnapshotPreviewSideState.BINARY, binary.new.state)
        val badUtf8 = parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tmissing\t\nNEW\tok\t${enc(byteArrayOf(0xC3.toByte(), 0x28))}\nTM_PREVIEW_END\n",
            "latin.txt",
        )!!
        assertEquals(SnapshotPreviewSideState.BINARY, badUtf8.new.state)

        assertNull(parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tok\tnotbase64!\nNEW\tok\t\nTM_PREVIEW_END\n", "a.txt",
        ))
        assertNull(parseSnapshotFilePreview("TM_PREVIEW\nOLD\tok\t\nNEW\tok\t\n", "a.txt"))
        assertNull(parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tok\t${encText(old)}\nNEW\tok\t${encText(new)}\nTM_PREVIEW_END\n",
            "../escape.txt",
        ))
        assertNull(parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tok\t${encText(old)}\nNEW\tok\t${encText(new)}\nTM_PREVIEW_END\n",
            ".git/config",
        ))
        assertNull(parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tmissing\tAAAA\nNEW\tmissing\t\nTM_PREVIEW_END\n", "a.txt",
        ))
        val oversized = enc(ByteArray(TimeMachineLimits.MAX_PREVIEW_BYTES + 1) { 'a'.code.toByte() })
        assertNull(parseSnapshotFilePreview(
            "TM_PREVIEW\nOLD\tok\t$oversized\nNEW\tmissing\t\nTM_PREVIEW_END\n", "a.txt",
        ))
    }

    @Test
    fun sideBySideDiffShowsRemovedLinesLeftAndAddedLinesRight() {
        val before = "line one\nline two\nline three\n"
        val after = "line one\nline TWO\nline three\nline four\n"
        val diff = sideBySideDiff(before, after)
        assertEquals(2, diff.addedLines)
        assertEquals(1, diff.removedLines)
        val changed = diff.rows.filter { it.leftKind != DiffSideKind.SAME || it.rightKind != DiffSideKind.SAME }
        assertTrue(changed.any {
            it.leftKind == DiffSideKind.REMOVED && it.left?.text == "line two" &&
                it.rightKind == DiffSideKind.ADDED && it.right?.text == "line TWO"
        })
        assertTrue(changed.any {
            it.leftKind == DiffSideKind.EMPTY && it.left == null &&
                it.rightKind == DiffSideKind.ADDED && it.right?.text == "line four"
        })
        val unchanged = diff.rows.first { it.leftKind == DiffSideKind.SAME }
        assertEquals("line one", unchanged.left?.text)
        assertEquals("line one", unchanged.right?.text)
        assertEquals(unchanged.left?.number, unchanged.right?.number)

        val added = sideBySideDiff("", "a\nb\n")
        assertEquals(2, added.addedLines)
        assertEquals(0, added.removedLines)
        assertTrue(added.rows.all { it.leftKind == DiffSideKind.EMPTY && it.rightKind == DiffSideKind.ADDED })

        val removed = sideBySideDiff("a\nb\n", "")
        assertEquals(0, removed.addedLines)
        assertEquals(2, removed.removedLines)
        assertTrue(removed.rows.all { it.leftKind == DiffSideKind.REMOVED && it.rightKind == DiffSideKind.EMPTY })

        val crlf = sideBySideDiff("one\r\ntwo\r\n", "one\nTWO\n")
        assertEquals(1, crlf.removedLines)
        assertEquals(1, crlf.addedLines)
    }

    @Test
    fun sideBySideDiffCollapsesContextAndBoundsLongFiles() {
        val old = (1..30).joinToString("\n") { if (it == 15) "old fifteen" else "line $it" } + "\n"
        val new = (1..30).joinToString("\n") { if (it == 15) "new fifteen" else "line $it" } + "\n"
        val diff = sideBySideDiff(old, new)
        val changed = diff.rows.filter { it.leftKind == DiffSideKind.REMOVED || it.rightKind == DiffSideKind.ADDED }
        assertEquals(1, changed.size)
        assertEquals("old fifteen", changed.single().left?.text)
        assertEquals("new fifteen", changed.single().right?.text)
        assertEquals(15, changed.single().left?.number)
        assertTrue(diff.rows.any { it.collapsedCount > 0 })
        assertEquals(30 - 7, diff.rows.sumOf { it.collapsedCount })
        assertTrue(diff.rows.size <= 9)

        val longOld = (1..450).joinToString("\n") { "line $it" } + "\n"
        val longNew = (1..450).joinToString("\n") { if (it == 50) "changed" else "line $it" } + "\n"
        val longDiff = sideBySideDiff(longOld, longNew, maxLines = 100)
        assertTrue(longDiff.truncatedOld)
        assertTrue(longDiff.truncatedNew)
        assertTrue(longDiff.addedLines > 0 && longDiff.removedLines > 0)
        assertTrue(longDiff.rows.none { (it.left?.number ?: 0) > 100 || (it.right?.number ?: 0) > 100 })
    }

    @Test
    fun previewsChangedFilesWithBoundedContentAndSafeValidation() {
        seedProject()
        write("a.txt", "line one\nline two\n")
        write("same.txt", "same\n")
        write("gone.txt", "bye\n")
        write("large.txt", String(CharArray(TimeMachineLimits.MAX_PREVIEW_BYTES + 1024) { 'a' + Random(it.toLong()).nextInt(26) }))
        File(projectDir(), "blob.bin").writeBytes(byteArrayOf(0, 1, 2, 10, 255.toByte()))
        val first = createSnapshot()
        write("a.txt", "line one\nline TWO\n")
        File(projectDir(), "same.txt").writeText("same\n")
        File(projectDir(), "gone.txt").delete()
        write("new.txt", "added\n")
        write("large.txt", String(CharArray(TimeMachineLimits.MAX_PREVIEW_BYTES + 1024) { 'a' + Random(it + 99999L).nextInt(26) }))
        File(projectDir(), "blob.bin").writeBytes(byteArrayOf(0, 9, 8, 7, 10, 255.toByte()))
        val second = createSnapshot()

        val changed = run("tm-preview", "demo", "$first $second a.txt")
        assertEquals(changed.text, 0, changed.code)
        val preview = parseSnapshotFilePreview(changed.text, "a.txt") ?: error("no preview: ${changed.text}")
        assertEquals("line one\nline two\n", preview.old.text)
        assertEquals("line one\nline TWO\n", preview.new.text)
        val diff = sideBySideDiff(preview.old.text, preview.new.text)
        assertTrue(diff.rows.any {
            it.leftKind == DiffSideKind.REMOVED && it.left?.text == "line two" &&
                it.rightKind == DiffSideKind.ADDED && it.right?.text == "line TWO"
        })

        val addedRun = run("tm-preview", "demo", "$first $second new.txt")
        assertEquals(addedRun.text, 0, addedRun.code)
        val added = parseSnapshotFilePreview(addedRun.text, "new.txt")!!
        assertEquals(SnapshotPreviewSideState.MISSING, added.old.state)
        assertEquals("added\n", added.new.text)

        val removedRun = run("tm-preview", "demo", "$first $second gone.txt")
        assertEquals(removedRun.text, 0, removedRun.code)
        val removed = parseSnapshotFilePreview(removedRun.text, "gone.txt")!!
        assertEquals("bye\n", removed.old.text)
        assertEquals(SnapshotPreviewSideState.MISSING, removed.new.state)

        val largeRun = run("tm-preview", "demo", "$first $second large.txt")
        assertEquals(largeRun.text, 0, largeRun.code)
        val large = parseSnapshotFilePreview(largeRun.text, "large.txt")!!
        assertEquals(SnapshotPreviewSideState.LARGE, large.new.state)

        val binaryRun = run("tm-preview", "demo", "$first $second blob.bin")
        assertEquals(binaryRun.text, 0, binaryRun.code)
        val binary = parseSnapshotFilePreview(binaryRun.text, "blob.bin")!!
        assertEquals(SnapshotPreviewSideState.BINARY, binary.new.state)

        val unchanged = run("tm-preview", "demo", "$first $second same.txt")
        assertTrue(unchanged.code != 0)
        assertTrue(unchanged.text.contains("unchanged", ignoreCase = true))
        val absent = run("tm-preview", "demo", "$first $second nope.txt")
        assertTrue(absent.code != 0)
        val traversal = run("tm-preview", "demo", "$first $second ../escape.txt")
        assertTrue(traversal.code != 0)
        val badId = run("tm-preview", "demo", "s-20990101-000000-deadbeef $second a.txt")
        assertTrue(badId.code != 0)
        val sameSnapshot = run("tm-preview", "demo", "$first $first a.txt")
        assertTrue(sameSnapshot.code != 0)

        val dir = File(snapRoot(), first)
        val zip = File(dir, "snapshot.zip")
        val bytes = zip.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xff).toByte()
        zip.writeBytes(bytes)
        val corrupt = run("tm-preview", "demo", "$first $second a.txt")
        assertTrue(corrupt.code != 0)
        assertTrue(corrupt.text.contains("integrity", ignoreCase = true) || corrupt.text.contains("failed validation", ignoreCase = true))
    }

    @Test
    fun timeMachineUiRefinementsAndWrapPreventClippedCode() {
        fun source(path: String) = listOf(File(path), File("app/$path"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $path")
        val ui = source("src/main/java/dev/aienv/ProjectUi.kt")
        assertTrue(ui.contains("Workspace below"))
        assertFalse(ui.contains("Workspace above"))
        assertTrue(ui.contains("Undo restore"))
        assertTrue(ui.contains("Snapshot rules"))
        assertFalse(ui.contains("Pill(\"Refresh\""))
        assertTrue(ui.contains("Hide history"))
        assertTrue(ui.contains("softWrap = true"))
        val dialog = ui.substring(ui.indexOf("private fun SnapshotFilePreviewDialog"))
        val cell = ui.substring(ui.indexOf("private fun DiffCell"), ui.indexOf("private fun SnapshotFilePreviewDialog"))
        assertTrue(cell.contains("softWrap = true"))
        assertFalse(cell.contains("maxLines = 1"))
        assertTrue(dialog.contains("LazyColumn"))
    }

    @Test
    fun restoreRefusesMissingWorkspaceAndKeepsSnapshots() {
        seedProject()
        write("a.txt", "ok\n")
        val id = createSnapshot()
        projectDir().deleteRecursively()
        val r = run("tm-restore", "demo", id)
        assertTrue(r.code != 0)
        assertTrue(r.text.contains("project folder is missing", ignoreCase = true))
        assertEquals(listOf(id), snapshots().map { it.id })
        assertFalse(projectDir().exists())
    }
}
