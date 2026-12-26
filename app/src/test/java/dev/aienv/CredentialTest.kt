package dev.aienv

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class CredentialTest {
    @Test fun redactsQueryParametersHeadersJsonAndCredentialShapes() {
        val query = redact("GET https://example.com/v1?access_token=abc123&api_key=def456&x=1")
        assertFalse(query.contains("abc123"))
        assertFalse(query.contains("def456"))
        assertTrue(query.contains("x=1"))

        val json = redact("""{"api_key":"sk-1234567890abcdefghij","password":"hunter2","note":"ok"}""")
        assertFalse(json.contains("1234567890abcdefghij"))
        assertFalse(json.contains("hunter2"))
        assertTrue(json.contains("\"note\":\"ok\""))

        val headers = redact("Authorization: Bearer abcdef123456\nX-API-Key: my-secret-value\nCookie: session=abc123; csrf=def456")
        assertFalse(headers.contains("abcdef123456"))
        assertFalse(headers.contains("my-secret-value"))
        assertFalse(headers.contains("abc123"))
        assertFalse(headers.contains("def456"))

        val url = redact("https://user:pass@github.com/a/b.git")
        assertFalse(url.contains("user"))
        assertFalse(url.contains("pass"))

        assertFalse(redact("ghp_1234567890abcdefghijklmnopqrstuvwxyz").contains("ghp_"))
        assertFalse(redact("github_pat_1234567890abcdefghijklmnopqrstuv").contains("github_pat_"))
        assertFalse(redact("key sk-1234567890abcdefghijklmnop").contains("1234567890"))
        assertFalse(redact("https://api.telegram.org/bot123456:ABCdef_ghi-jkl/getMe").contains("ABCdef"))
        assertFalse(redact("jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U").contains("eyJhbGci"))
        val pem = redact("-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\n-----END PRIVATE KEY-----")
        assertFalse(pem.contains("MIIEvQ"))
        assertTrue(pem.contains("[private key]"))
        // Ordinary text is left alone and long output stays bounded.
        assertEquals("ls -la", redact("ls -la"))
        assertEquals("token=[secret]", redact("token=topsecret"))
        assertEquals(500, redact("a".repeat(1000)).length)
    }

    @Test fun providerBaseRejectsCredentialsAndBadSchemes() {
        assertNull(validateProviderBase("https://openrouter.ai/api/v1"))
        assertNull(validateProviderBase("https://api.example.com:8443/v1"))
        assertNotNull(validateProviderBase("http://openrouter.ai/api/v1"))
        assertNotNull(validateProviderBase("https://user:pass@openrouter.ai/api/v1"))
        assertNotNull(validateProviderBase("https://@openrouter.ai/api/v1"))
        assertNotNull(validateProviderBase("https://openrouter.ai/api/v1?key=abc"))
        assertNotNull(validateProviderBase("https://openrouter.ai/api/v1#frag"))
        assertNotNull(validateProviderBase("https://openrouter.ai/api/v1 with space"))
        assertNotNull(validateProviderBase("https:///v1"))
        assertNotNull(validateProviderBase(""))
        assertNotNull(validateProviderBase("not a url"))
        assertThrows(IllegalArgumentException::class.java) { Provider("https://user:pass@openrouter.ai/api/v1", "k") }
        assertThrows(IllegalArgumentException::class.java) { Provider("http://openrouter.ai/api/v1", "k") }
        // Construction never makes a network request, so valid URLs only validate.
        Provider("https://openrouter.ai/api/v1", "k")
    }

    private fun scriptFile(): File? = listOf(
        File("src/main/assets/project.sh"), File("app/src/main/assets/project.sh"),
    ).firstOrNull { it.isFile }

    private fun gitAvailable(): Boolean =
        System.getenv("PATH")?.split(':')?.any { File(it, "git").canExecute() } == true ||
            listOf("/usr/bin/git", "/bin/git").any { File(it).canExecute() }

    private fun runOp(home: File, vararg args: String): Pair<Int, String> {
        val script = scriptFile()!!
        val pb = ProcessBuilder(listOf("bash", script.absolutePath) + args)
        pb.directory(script.absoluteFile.parentFile?.parentFile?.parentFile?.parentFile)
        pb.environment()["HOME"] = home.absolutePath
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return code to out
    }

    @Test fun projectScriptRejectsEmbeddedCredentialsAndQueryTokensInGitUrls() {
        assumeTrue("bash and git are required for the shell script test", File("/bin/bash").canExecute() && gitAvailable())
        val script = scriptFile()
        assumeTrue("project.sh not found from test working directory", script != null && script.isFile)
        val home = Files.createTempDirectory("palmforge-git-url-test").toFile()
        try {
            assertEquals(0, runOp(home, "create", "urltest", "").first)
            val creds = runOp(home, "remote", "urltest", "https://user:pass@github.com/a/b.git")
            assertTrue(creds.first != 0)
            assertTrue(creds.second.contains("username or token"))
            val bareAt = runOp(home, "remote", "urltest", "https://@github.com/a/b.git")
            assertTrue(bareAt.first != 0)
            val query = runOp(home, "remote", "urltest", "https://github.com/a/b.git?token=abc")
            assertTrue(query.first != 0)
            val fragment = runOp(home, "remote", "urltest", "https://github.com/a/b.git#secret")
            assertTrue(fragment.first != 0)
            val plain = runOp(home, "remote", "urltest", "https://github.com/a/b.git")
            assertEquals(0, plain.first)
        } finally {
            home.deleteRecursively()
        }
    }
}
