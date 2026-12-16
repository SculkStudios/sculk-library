package studio.sculk.example.lobby

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.command.CommandDispatcher
import studio.sculk.config.SculkConfig
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.LeaderboardKey
import studio.sculk.leaderboard.LeaderboardPlaceholders
import studio.sculk.leaderboard.LeaderboardSettings
import studio.sculk.leaderboard.testing.FakeLeaderboard
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.presentation.testing.FakeBossBars
import studio.sculk.presentation.testing.FakeCountdowns
import studio.sculk.region.ShapeConfig
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.testing.FakeVotes
import java.nio.file.Path
import java.util.UUID

/** Votes, coins, the board, its placeholders and the boss bar, wired as the plugin wires them, with the published fakes. */
class CoinsTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("lobby", executor) { failures += it }
    private val store = FakePlayerStore<Profile>()
    private val profiles = FakePlayerData(scope, store) { Profile() }
    private val names = mapOf(id("Steve") to "Steve", id("Alex") to "Alex")
    private val board = FakeLeaderboard(LeaderboardSettings("coins"), LeaderboardKey.UUID, names = { names[it] })
    private val coins = Coins(profiles, board)
    private val votes = FakeVotes(scope)
    private val thanked = mutableListOf<String>()

    init {
        payVotes(votes, coins, { 50 }) { vote, profile -> thanked += "${vote.username}: ${profile.coins}" }
    }

    @AfterEach
    fun close() {
        scope.close()
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a vote pays the voter, saves their profile and ranks them, even while they are offline`() {
        votes.fire("Steve", uniqueId = id("Steve"))
        executor.tickUntil { thanked.isNotEmpty() }
        assertEquals(listOf("Steve: 50"), thanked)
        assertEquals(Profile(coins = 50, votes = 1), store.saved(id("Steve")))
        runTest { assertEquals(50.0, board.score(id("Steve")).getOrThrow()) }
    }

    @Test
    fun `a vote from a name the server never saw pays nobody`() {
        votes.fire("Herobrine")
        executor.tick(5)
        assertEquals(emptyList<String>(), thanked)
    }

    @Test
    fun `coins tells a player their balance and top lists the board through its placeholders`(@TempDir dir: Path) = runTest {
        coins.payVote(id("Steve"), 120).getOrThrow()
        coins.payVote(id("Alex"), 80).getOrThrow()
        board.refresh().getOrThrow()
        val placeholders = PlaceholderRegistry(scope)
        val top = LeaderboardPlaceholders.register(placeholders, board, playerKey = { it })
        val settings = SculkConfig.load<LobbySettings>(dir.resolve("config.yml")) { serializers = ShapeConfig.serializers }.getOrThrow()
        val spawn = SpawnTeleport(FakeCountdowns(), { settings.value }) { }
        val commands = LobbyCommands({ coins }, { top }, placeholders, spawn, settings)
        val dispatcher = CommandDispatcher().apply { commands.all.forEach(::register) }
        val steve = FakeCommandSource("Steve")
        val console = FakeCommandSource.console()

        dispatcher.execute(steve, "coins")
        dispatcher.execute(console, "coins top")

        assertEquals(listOf("You have 120 coins."), steve.plainMessages)
        assertEquals(listOf("1. Steve 120", "2. Alex 80"), console.plainMessages)
    }

    @Test
    fun `the shared boss bar names the richest player once the board refreshes`() = runTest {
        val bars = FakeBossBars()
        val bar = richestBar(bars, coins) { LobbySettings().bossBar }
        assertTrue(plain(bar.title).contains("nobody yet"))

        coins.payVote(id("Alex"), 300).getOrThrow()
        board.refresh().getOrThrow()

        assertEquals("Richest player: Alex with 300 coins", plain(bar.title))
    }

    private fun id(name: String): UUID = checkNotNull(FakeCommandSource(name).uniqueId)

    private fun plain(component: Component) = PlainTextComponentSerializer.plainText().serialize(component)
}
