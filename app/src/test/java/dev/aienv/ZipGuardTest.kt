package dev.aienv

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ZipGuardTest {
    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun eocdOffset(bytes: ByteArray): Int {
        for (i in bytes.size - 22 downTo 0) {
            val v = ByteBuffer.wrap(bytes, i, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (v == 0x06054b50) return i
        }
        return -1
    }

    /** Rewrites the name of one entry in both central and local headers; names must be the same length. */
    private fun patchEntryName(bytes: ByteArray, entryIndex: Int, newName: String): ByteArray {
        val copy = bytes.copyOf()
        val eocd = eocdOffset(copy)
        val cd = ByteBuffer.wrap(copy, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        var pos = cd
        repeat(entryIndex) {
            val nameLen = ByteBuffer.wrap(copy, pos + 28, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
            val extraLen = ByteBuffer.wrap(copy, pos + 30, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
            val commentLen = ByteBuffer.wrap(copy, pos + 32, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
            pos += 46 + nameLen + extraLen + commentLen
        }
        val nameLen = ByteBuffer.wrap(copy, pos + 28, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
        val local = ByteBuffer.wrap(copy, pos + 42, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val newBytes = newName.toByteArray(Charsets.UTF_8)
        require(newBytes.size == nameLen)
        newBytes.copyInto(copy, pos + 46)
        newBytes.copyInto(copy, local + 30)
        return copy
    }

    private fun patchUnixEntry(bytes: ByteArray, unixMode: Int): ByteArray {
        val copy = bytes.copyOf()
        val eocd = eocdOffset(copy)
        val cd = ByteBuffer.wrap(copy, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val buf = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
        // version made by: high byte = 3 (Unix)
        copy[cd + 5] = 3
        // external attributes: Unix mode in the upper 16 bits
        buf.putInt(cd + 38, unixMode shl 16)
        return copy
    }

    @Test fun validArchivePasses() {
        val bytes = zipOf("a.txt" to "hello".toByteArray(), "dir/" to ByteArray(0), "dir/b.txt" to "world".toByteArray())
        assertNull(ZipGuard.inspect(bytes))
        assertTrue(ZipGuard.unsafeName("dir/file.txt") == null)
        assertTrue(ZipGuard.unsafeName("dir/") == null)
    }

    @Test fun traversalAbsoluteAndInvalidNamesAreRejected() {
        assertNotNull(ZipGuard.inspect(zipOf("../evil.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a/../../evil.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("/etc/passwd" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a\\b.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("./a.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a//b.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a/./b.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("C:/evil.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("line\nbreak.txt" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf(".git/config" to "x".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a/" + "b".repeat(300) to "x".toByteArray())))
    }

    @Test fun duplicatesAndFileDirectoryConflictsAreRejected() {
        assertNotNull(ZipGuard.inspect(patchEntryName(zipOf("a.txt" to "1".toByteArray(), "b.txt" to "2".toByteArray()), 1, "a.txt")))
        assertNotNull(ZipGuard.inspect(zipOf("A.txt" to "1".toByteArray(), "a.txt" to "2".toByteArray())))
        assertNotNull(ZipGuard.inspect(patchEntryName(zipOf("dir/a.txt" to "1".toByteArray(), "dir/" to ByteArray(0), "dir/b.txt" to "2".toByteArray()), 2, "dir/a.txt")))
        // File "a" then "a/b" must not pass.
        assertNotNull(ZipGuard.inspect(zipOf("a" to "x".toByteArray(), "a/b" to "y".toByteArray())))
        assertNotNull(ZipGuard.inspect(zipOf("a/b" to "y".toByteArray(), "a" to "x".toByteArray())))
    }

    @Test fun symlinksAndSpecialFilesAreRejected() {
        val link = patchUnixEntry(zipOf("link" to "/etc/passwd".toByteArray()), 0xA1FF)
        val msg = ZipGuard.inspect(link)
        assertNotNull(msg)
        assertTrue(msg!!.contains("symbolic link"))
        val device = patchUnixEntry(zipOf("dev" to ByteArray(0)), 0x21B6)
        assertNotNull(ZipGuard.inspect(device))
        // A regular Unix file passes.
        assertNull(ZipGuard.inspect(patchUnixEntry(zipOf("ok.txt" to "x".toByteArray()), 0x81A4)))
    }

    @Test fun sizeCountDepthAndBombLimitsAreEnforced() {
        val small = ZipGuardTest::class.java
        assertNull(ZipGuard.inspect(zipOf("a" to ByteArray(10)), ZipLimits(maxEntryBytes = 10, maxTotalBytes = 10)))
        assertNotNull(ZipGuard.inspect(zipOf("a" to ByteArray(11)), ZipLimits(maxEntryBytes = 10, maxTotalBytes = 100)))
        assertNotNull(ZipGuard.inspect(zipOf("a" to ByteArray(10), "b" to ByteArray(10)), ZipLimits(maxTotalBytes = 15)))
        assertNotNull(ZipGuard.inspect(zipOf("a" to ByteArray(1), "b" to ByteArray(1), "c" to ByteArray(1)), ZipLimits(maxEntries = 2)))
        assertNotNull(ZipGuard.inspect(zipOf("a/b/c/d.txt" to "x".toByteArray()), ZipLimits(maxDepth = 3)))
        assertNull(ZipGuard.inspect(zipOf("a/b/c.txt" to "x".toByteArray()), ZipLimits(maxDepth = 3)))
        // Zeros compress extremely well: > 64 KiB with ratio > 100 is rejected.
        val bomb = zipOf("zeros" to ByteArray(200_000))
        val msg = ZipGuard.inspect(bomb)
        assertNotNull(msg)
        assertTrue(msg!!.contains("compression ratio"))
        // Empty/truncated/not-a-zip input fails closed.
        assertNotNull(ZipGuard.inspect(ByteArray(0)))
        assertNotNull(ZipGuard.inspect("not a zip".toByteArray()))
        assertNotNull(ZipGuard.inspect(zipOf("empty/" to ByteArray(0))))
    }

    private fun scriptFile(): File? = listOf(
        File("src/main/assets/project.sh"), File("app/src/main/assets/project.sh"),
    ).firstOrNull { it.isFile }

    private fun unzipAvailable(): Boolean = listOf("/usr/bin/unzip", "/bin/unzip", "/usr/local/bin/unzip").any { File(it).canExecute() } ||
        (System.getenv("PATH")?.split(':')?.any { File(it, "unzip").canExecute() } == true)

    private fun runImport(home: File, slug: String, arg: String, bytes: ByteArray): Pair<Int, String> {
        val script = scriptFile()!!
        val pb = ProcessBuilder("bash", script.absolutePath, "importzip", slug, arg)
        pb.directory(script.absoluteFile.parentFile?.parentFile?.parentFile?.parentFile)
        pb.environment()["HOME"] = home.absolutePath
        pb.environment()["PALMFORGE_INPUT"] = Base64.getEncoder().encodeToString(bytes)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return code to out
    }

    @Test fun projectScriptHardensZipImportEndToEnd() {
        assumeTrue("bash, unzip and base64 are required for the shell script test", unzipAvailable() && File("/bin/bash").canExecute())
        val script = scriptFile()
        assumeTrue("project.sh not found from test working directory", script != null && script.isFile)
        val home = Files.createTempDirectory("palmforge-zip-test").toFile()
        try {
            // Valid import into a fresh folder.
            val ok = runImport(home, "imported", "", zipOf("a.txt" to "hello".toByteArray()))
            assertEquals(ok.second, 0, ok.first)
            assertEquals("hello", File(home, "projects/imported/a.txt").readText())

            // Existing folder is not overwritten without explicit authorization.
            val existing = File(home, "projects/imported/old.txt").apply { writeText("old") }
            File(home, "projects/imported/.git").mkdirs()
            File(home, "projects/imported/.git/config").writeText("git-config")
            val refused = runImport(home, "imported", "", zipOf("new.txt" to "new".toByteArray()))
            assertTrue(refused.first != 0)
            assertTrue(refused.second.contains("overwrite", ignoreCase = true))
            assertTrue(existing.exists())

            // Explicit replace is authorized, swaps atomically and preserves .git.
            val replaced = runImport(home, "imported", "replace", zipOf("new.txt" to "new".toByteArray()))
            assertEquals(replaced.second, 0, replaced.first)
            assertFalse(existing.exists())
            assertEquals("new", File(home, "projects/imported/new.txt").readText())
            assertEquals("git-config", File(home, "projects/imported/.git/config").readText())

            // Traversal and symlink archives are rejected and leave no escaped or partial files.
            val evil = runImport(home, "evil", "", zipOf("../escape.txt" to "bad".toByteArray()))
            assertTrue(evil.first != 0)
            assertFalse(File(home, "projects/escape.txt").exists())
            assertFalse(File(home, "projects/evil").exists())
            val link = runImport(home, "link", "", patchUnixEntry(zipOf("link" to "/etc/passwd".toByteArray()), 0xA1FF))
            assertTrue(link.first != 0)
            assertFalse(File(home, "projects/link").exists())
            // Archive and staging files are cleaned up on failure.
            val state = File(home, ".palmforge")
            assertTrue(state.listFiles().orEmpty().none { it.name.contains("stage") || it.name.endsWith("-import.zip") })
        } finally {
            home.deleteRecursively()
        }
    }
}
