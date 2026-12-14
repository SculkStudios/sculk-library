package studio.sculk.game

import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.game.testing.GameTester
import studio.sculk.getOrNull

class TeamTest {
    private fun teamGame(assignment: TeamAssignment, maxPerTeam: Int? = null, teams: Int = 2, max: Int = 16) = plainGame(max = max) {
        teams {
            team("red", "<red>Red", NamedTextColor.RED)
            team("blue", "<blue>Blue", NamedTextColor.BLUE)
            if (teams > 2) team("green", "<green>Green", NamedTextColor.GREEN)
            this.assignment = assignment
            this.maxPerTeam = maxPerTeam
        }
    }

    private fun GameTester<Phase>.teamOf(name: String): String? = participant(name).team?.id

    @Test
    fun `players joining are spread across teams, the first declared team breaking ties`() {
        GameTester(teamGame(TeamAssignment.ON_JOIN, teams = 3)).use { test ->
            listOf("A", "B", "C", "D").forEach(test::join)
            assertEquals(listOf("red", "blue", "green", "red"), listOf("A", "B", "C", "D").map { test.teamOf(it) })
            assertEquals(listOf("A", "D"), test.game.team("red")?.members?.map { it.name })
        }
    }

    @Test
    fun `a player who leaves frees their team's place for the next to join`() {
        GameTester(teamGame(TeamAssignment.ON_JOIN)).use { test ->
            listOf("A", "B", "C").forEach(test::join)
            test.leave("B")
            test.join("D")
            assertEquals("blue", test.teamOf("D"))
        }
    }

    @Test
    fun `a game whose every team is full refuses another player`() {
        GameTester(teamGame(TeamAssignment.ON_JOIN, maxPerTeam = 1)).use { test ->
            test.join("A")
            test.join("B")
            assertEquals(GameRefused.Reason.FULL, test.tryJoin("C").refusal())
        }
    }

    @Test
    fun `balancing places the unassigned and levels teams by moving the latest joiners`() {
        GameTester(teamGame(TeamAssignment.MANUAL)).use { test ->
            listOf("A", "B", "C", "D", "E").forEach(test::join)
            assertEquals(null, test.teamOf("A"))
            test.game.chooseTeam(test.participant("A").id, "red")
            test.game.chooseTeam(test.participant("B").id, "blue")
            test.game.chooseTeam(test.participant("C").id, "red")
            test.game.balanceTeams()
            assertEquals(listOf("red", "blue", "red", "blue", "red"), listOf("A", "B", "C", "D", "E").map { test.teamOf(it) })
        }
    }

    @Test
    fun `a pick that would leave a team two players ahead is refused`() {
        GameTester(teamGame(TeamAssignment.MANUAL)).use { test ->
            listOf("A", "B", "C").forEach(test::join)
            assertEquals("red", test.game.chooseTeam(test.participant("A").id, "red").getOrNull()?.id)
            assertEquals(GameRefused.Reason.TEAM_UNBALANCED, test.game.chooseTeam(test.participant("B").id, "red").refusal())
            assertEquals("blue", test.game.chooseTeam(test.participant("B").id, "blue").getOrNull()?.id)
            assertEquals("red", test.game.chooseTeam(test.participant("C").id, "red").getOrNull()?.id)
        }
    }

    @Test
    fun `a full team or one that does not exist refuses a pick`() {
        GameTester(teamGame(TeamAssignment.MANUAL, maxPerTeam = 1)).use { test ->
            listOf("A", "B").forEach(test::join)
            test.game.chooseTeam(test.participant("A").id, "red")
            assertEquals(GameRefused.Reason.TEAM_FULL, test.game.chooseTeam(test.participant("B").id, "red").refusal())
            assertEquals(GameRefused.Reason.UNKNOWN_TEAM, test.game.chooseTeam(test.participant("B").id, "purple").refusal())
        }
    }

    @Test
    fun `a spectator cannot pick a team`() {
        GameTester(teamGame(TeamAssignment.MANUAL)).use { test ->
            val bob = test.spectate("Bob")
            assertEquals(GameRefused.Reason.NOT_A_PLAYER, test.game.chooseTeam(bob.id, "red").refusal())
        }
    }

    @Test
    fun `team scores add up`() {
        GameTester(teamGame(TeamAssignment.ON_JOIN)).use { test ->
            val red = test.game.team("red")
            red?.addScore(3)
            assertEquals(5, red?.addScore(2))
        }
    }

    @Test
    fun `a game with teams declares at least two and room for its minimum`() {
        assertThrows<IllegalArgumentException> {
            gameSpec<Phase>("one", Phase.Lobby) { teams { team("solo", "Solo", NamedTextColor.WHITE) } }
        }
        val thrown = assertThrows<IllegalArgumentException> {
            gameSpec<Phase>("small", Phase.Lobby) {
                players(min = 6, max = 8)
                teams {
                    team("red", "Red", NamedTextColor.RED)
                    team("blue", "Blue", NamedTextColor.BLUE)
                    maxPerTeam = 2
                }
            }
        }
        assertTrue(thrown.message?.contains("fewer than the 6") == true)
    }

    @Test
    fun `the balancer never puts more than the limit on a team`() {
        assertEquals(listOf(0, 1, 0, 1, null), TeamBalancer.balance(listOf(null, null, null, null, null), teams = 2, maxPerTeam = 2))
    }

    @Test
    fun `the balancer levels teams that differ by more than one`() {
        assertEquals(listOf(0, 0, 1, 1), TeamBalancer.balance(listOf(0, 0, 0, 0), teams = 2, maxPerTeam = null))
        assertEquals(listOf(1, 2, 0), TeamBalancer.balance(listOf(1, 1, 1), teams = 3, maxPerTeam = null))
    }
}
