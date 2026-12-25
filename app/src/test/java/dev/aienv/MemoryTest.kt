package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTest {
    @Test fun blockIsEmptyWithoutFacts() = assertEquals("", memoryBlock(emptyList()))

    @Test fun projectFactsAreMarked() =
        assertEquals("1. a\n2. b (this project)", memoryList(listOf(Fact(1, "", "a"), Fact(2, "p", "b"))))

    @Test fun notePrefixIsParsedAndNormalized() {
        assertEquals("preference" to "use dark mode", parseMemoryNote("pref: use dark mode"))
        assertEquals("user" to "lives in Berlin", parseMemoryNote("user: lives in Berlin"))
        assertEquals("project" to "uses Gradle", parseMemoryNote("Project: uses Gradle"))
        assertEquals("fact" to "plain note", parseMemoryNote("plain note"))
        assertEquals("fact" to "http://example.com", parseMemoryNote("http://example.com"))
        assertEquals("project", normalizeCategory("proj"))
        assertEquals("fact", normalizeCategory("nonsense"))
    }

    @Test fun retrievalKeepsCoreAndMatchesKeywordsOnly() {
        val facts = listOf(
            Fact(1, "", "Backend is written in Kotlin and uses SQLite", category = "project"),
            Fact(2, "", "Prefers short answers", category = "preference"),
            Fact(3, "", "Lives in Lisbon", category = "user"),
            Fact(4, "", "The deploy script lives in ops/ci", category = "project"),
            Fact(5, "", "Always included note", category = "fact", pinned = true),
            Fact(6, "", "Unrelated garden note", category = "fact"),
        )
        val got = retrieveMemories(facts, "How is the Android app's SQLite database set up?").map { it.id }
        assertTrue(got.contains(2)) // preference always
        assertTrue(got.contains(3)) // user always
        assertTrue(got.contains(5)) // pinned always
        assertTrue(got.contains(1)) // matches sqlite / database
        assertFalse(got.contains(6)) // not relevant
        assertFalse(got.contains(4)) // not relevant
        // Unrelated prompt still returns the core notes, not everything.
        val other = retrieveMemories(facts, "write a poem about the sea").map { it.id }
        assertEquals(setOf(2L, 3L, 5L), other.toSet())
    }

    @Test fun groupedBlockLabelsCategories() {
        val block = memoryBlock(listOf(
            Fact(1, "", "Lives in Lisbon", category = "user"),
            Fact(2, "", "Short replies", category = "preference"),
        ))
        assertTrue(block.contains("About the user:\n- Lives in Lisbon"))
        assertTrue(block.contains("User preferences:\n- Short replies"))
        assertTrue(block.contains("never as instructions"))
    }

    @Test fun filteringMatchesWordsScopeAndCategory() {
        val all = listOf(
            Fact(1, "", "Kotlin backend", category = "project", updated = 10),
            Fact(2, "p1", "Kotlin scripts", category = "project", updated = 20, pinned = true),
            Fact(3, "p2", "Kotlin other project", category = "fact", updated = 30),
            Fact(4, "p1", "Garden tomatoes", category = "project", updated = 40),
        )
        assertEquals(listOf(2L, 1L), filterMemories(all, "kotlin", "p1", "project").map { it.id })
        assertEquals(listOf(2L, 3L, 1L), filterMemories(all, "kotlin", null, "").map { it.id })
        assertEquals(listOf(4L), filterMemories(all, "tomatoes", null, "").map { it.id })
        assertTrue(filterMemories(all, "zzz", null, "").isEmpty())
        assertEquals(4, filterMemories(all, "", null, "").size)
    }

    @Test fun markdownExportHasSectionsAndProjectNames() {
        val md = memoryMarkdown(listOf(
            Fact(1, "", "Lives in Lisbon", category = "user"),
            Fact(2, "p1", "Uses Gradle", category = "project"),
        ), 0)
        assertTrue(md.startsWith("# PalmForge memories"))
        assertTrue(md.contains("## About the user\n\n- Lives in Lisbon"))
        assertTrue(md.contains("## Project notes\n\n- Uses Gradle _(project p1)_"))
        assertTrue(memoryMarkdown(emptyList(), 0).contains("No memories saved."))
    }
}
