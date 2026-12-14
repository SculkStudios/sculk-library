package studio.sculk.leaderboard.valkey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ValkeyLeaderboardKeysTest {
    private val keys = ValkeyLeaderboardKeys("sculk:leaderboard")

    @Test
    fun `each board period is its own sorted set and each board lists its periods`() {
        assertEquals("sculk:leaderboard:scores:kills:d2026-12-14", keys.scores("kills", "d2026-12-14"))
        assertEquals("sculk:leaderboard:periods:kills", keys.periods("kills"))
        assertNotEquals(keys.scores("kills", "all"), keys.scores("deaths", "all"))
    }

    @Test
    fun `a board called periods does not share a key with any board's period list`() {
        assertNotEquals(keys.periods("kills"), keys.scores("periods", "kills"))
    }

    @Test
    fun `a prefix Valkey users could misread or that is too long is a programming error`() {
        assertThrows<IllegalArgumentException> { ValkeyLeaderboardKeys("") }
        assertThrows<IllegalArgumentException> { ValkeyLeaderboardKeys("my boards") }
        assertThrows<IllegalArgumentException> { ValkeyLeaderboardKeys("x".repeat(65)) }
    }
}
