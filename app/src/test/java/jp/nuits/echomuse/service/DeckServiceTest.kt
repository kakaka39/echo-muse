package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckServiceTest {

    @Test
    fun `normalizeUrl accepts http and https and strips trailing slash`() {
        assertEquals("http://127.0.0.1:8765", DeckConfig.normalizeUrl("  http://127.0.0.1:8765/  "))
        assertEquals("https://pc.local:8765", DeckConfig.normalizeUrl("https://pc.local:8765///"))
        assertEquals("", DeckConfig.normalizeUrl("   "))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `normalizeUrl rejects invalid scheme`() {
        DeckConfig.normalizeUrl("ftp://127.0.0.1:8765")
    }

    @Test
    fun `maskedApiKey and isConfigured`() {
        val empty = DeckConfig(baseUrl = "http://127.0.0.1:8765", apiKey = "")
        assertFalse(empty.isConfigured)
        assertEquals("", empty.maskedApiKey())

        val ok = DeckConfig(baseUrl = "http://127.0.0.1:8765", apiKey = "abcdef1234")
        assertTrue(ok.isConfigured)
        assertEquals("****1234", ok.maskedApiKey())
    }
}
