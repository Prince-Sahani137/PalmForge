package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTest {
    @Test fun entriesAreUniqueAndUseHttps() {
        assertEquals(CATALOG.size, CATALOG.map { it.id }.toSet().size)
        assertTrue(CATALOG.filter { it.id != CUSTOM }.all { it.url.startsWith("https://") })
    }

    @Test fun savedUrlsMapToProviders() {
        assertEquals("openrouter", providerIdForUrl("https://openrouter.ai/api/v1/"))
        assertEquals(CUSTOM, providerIdForUrl("https://example.com/v1"))
        assertEquals(CUSTOM, providerIdForUrl("https://openrouter.ai.example.com/api/v1"))
    }

    @Test fun onlyConfirmedModelsAreFree() {
        assertEquals(CostStatus.FREE_CONFIRMED, costStatus("openrouter", "a/b:free"))
        assertEquals(CostStatus.UNKNOWN, costStatus("openrouter", "a/b"))
        assertEquals(CostStatus.FREE_TIER_LIMITED, costStatus("groq", "x"))
        assertEquals(CostStatus.UNKNOWN, costStatus("google", "x"))
        assertEquals(CostStatus.PAID, costStatus("openai", "x"))
        assertEquals(CostStatus.UNKNOWN, costStatus(CUSTOM, "x:free"))
    }
}
