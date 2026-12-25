package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectsTest {
    @Test fun folderNamesAreSafe() {
        val valid = Regex("^[a-z0-9][a-z0-9-]*$")
        listOf("My App!", "../../etc", "नमस्ते", "", "a".repeat(80)).forEach { assertTrue(slugFor(it, 123456789L).matches(valid)) }
    }

    @Test fun repositoryNameComesFromTheAddress() {
        assertEquals("demo", repoName("https://github.com/a/demo.git/"))
    }
}
