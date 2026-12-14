package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.getOrThrow
import java.util.Locale

class VotifierTokensTest {
    private val topG = Secret("topg-token")
    private val fallback = Secret("default-token")

    @Test
    fun `a service name finds its token whatever the case of either`() {
        val tokens = VotifierTokens.of(mapOf("topg" to topG)).getOrThrow()

        assertEquals(topG, tokens.find("TopG"))
        assertEquals(topG, tokens.find("TOPG"))
        assertNull(tokens.find("PlanetMinecraft"))
    }

    @Test
    fun `a name with no token of its own falls back to the default token and says so`() {
        val tokens = VotifierTokens.of(mapOf("TopG" to topG, "Default" to fallback)).getOrThrow()
        val fellBack = mutableListOf<String>()

        assertEquals(fallback, tokens.find("PlanetMinecraft", fellBack::add))
        assertEquals(topG, tokens.find("topg", fellBack::add))
        assertEquals(listOf("PlanetMinecraft"), fellBack)
    }

    @Test
    fun `case folding ignores the server's locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val tokens = VotifierTokens.of(mapOf("MinecraftList" to topG)).getOrThrow()

            assertEquals(topG, tokens.find("MINECRAFTLIST"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `names that differ only by case are refused without showing a token`() {
        val result = VotifierTokens.of(mapOf("TopG" to topG, "TOPG" to fallback))

        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, result)
        assertEquals("'TOPG' and 'TopG'", failure.received)
    }
}
