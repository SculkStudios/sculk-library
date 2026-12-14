package studio.sculk.game.paper

import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.game.GameSpec
import studio.sculk.game.gameSpec
import studio.sculk.game.testing.GameTester

class TeamRulesTest {
    private fun teamGame(friendlyFire: Boolean = false): GameSpec<String> = gameSpec("teams", "lobby") {
        players(1, 8)
        teams {
            team("red", "Red", NamedTextColor.RED)
            team("blue", "Blue", NamedTextColor.BLUE)
            this.friendlyFire = friendlyFire
        }
    }

    @Test
    fun `teammates cannot hurt each other unless the game allows friendly fire`() {
        GameTester(teamGame()).use { test ->
            val (alice, bob, carol) = listOf("Alice", "Bob", "Carol").map(test::join)
            assertEquals(alice.team, carol.team)
            assertTrue(FriendlyFire.blocks(test.games, alice.id, carol.id))
            assertFalse(FriendlyFire.blocks(test.games, alice.id, bob.id))
        }
        GameTester(teamGame(friendlyFire = true)).use { test ->
            val (alice, _, carol) = listOf("Alice", "Bob", "Carol").map(test::join)
            assertFalse(FriendlyFire.blocks(test.games, alice.id, carol.id))
        }
    }

    @Test
    fun `a spectator hurts nobody, and someone outside every game is not held back`() {
        GameTester(teamGame()).use { test ->
            val alice = test.join("Alice")
            val watcher = test.spectate("Watcher")
            assertTrue(FriendlyFire.blocks(test.games, watcher.id, alice.id))
            assertFalse(FriendlyFire.blocks(test.games, test.member("Stranger").id, alice.id))
            assertFalse(FriendlyFire.blocks(test.games, alice.id, test.member("Stranger").id))
        }
    }

    @Test
    fun `a team player's chat reaches the team, and a shout reaches everyone`() {
        GameTester(teamGame()).use { test ->
            val (alice, _, carol) = listOf("Alice", "Bob", "Carol").map(test::join)

            assertEquals(TeamChat.Audience.Team(setOf(alice.id, carol.id)), TeamChat.audience(test.games, alice.id, "push mid", "!"))
            assertEquals(TeamChat.Audience.Shout, TeamChat.audience(test.games, alice.id, "!gg", "!"))
            assertEquals(TeamChat.Audience.Team(setOf(alice.id, carol.id)), TeamChat.audience(test.games, alice.id, "!gg", ""))
        }
    }

    @Test
    fun `chat from someone without a team is left alone`() {
        GameTester(gameSpec("solo", "lobby") { players(1, 8) }).use { test ->
            val alice = test.join("Alice")
            assertEquals(TeamChat.Audience.Everyone, TeamChat.audience(test.games, alice.id, "hi", "!"))
            assertEquals(TeamChat.Audience.Everyone, TeamChat.audience(test.games, test.member("Stranger").id, "hi", "!"))
        }
    }
}
