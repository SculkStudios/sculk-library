package studio.sculk.game.paper

import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.SculkScope
import studio.sculk.game.Game
import studio.sculk.game.GameHost
import studio.sculk.game.GameMember
import studio.sculk.game.GameParticipant
import studio.sculk.game.GameSpec
import studio.sculk.game.Games
import studio.sculk.game.LeaveReason
import studio.sculk.game.RejoinPolicy
import studio.sculk.game.gameSpec
import studio.sculk.game.testing.RecordingGameHost
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CompletableFuture

/** Real games over a player whose thread is a queue the test runs, as a player's region is on Folia. */
class PlayerStatesTest {
    private val key = NamespacedKey("test", "game_return")
    private val lobby = world("lobby")
    private val loadedWorlds = mutableMapOf(lobby.name to lobby)
    private val state = PlayerState().apply {
        level = 7
        location = Location(lobby, 10.0, 64.0, 10.0)
    }
    private val player: Player get() = state.player
    private val waiting = ArrayDeque<() -> Unit>()
    private val later = ArrayDeque<() -> Unit>()
    private var ownsPlayer = false
    private val failures = mutableListOf<Throwable>()

    private val parts = setOf(PlayerPart.INVENTORY, PlayerPart.EXPERIENCE)
    private val states = PlayerStates(
        PaperGameSettings(saved = parts + PlayerPart.LOCATION + PlayerPart.GAME_MODE, reset = parts),
        key,
        onOwner = { _, change -> if (ownsPlayer) change() else waiting += change },
        nextTick = { _, change -> later += change },
        locate = { point -> loadedWorlds[point.world.value.substringAfter(':')]?.let { Location(it, point.x, point.y, point.z) } },
        onFailure = { _, failure -> failures += failure },
    )
    private val executor = FakeExecutor(FakeExecutor.ThreadModel.SINGLE_THREAD)
    private val scope = SculkScope.root("player-states", executor) { failures += it }
    private val games = Games(scope, Host())

    private inner class Host : GameHost by RecordingGameHost() {
        override fun admitted(game: Game<*>, participant: GameParticipant) = states.admitted(player, participant) { null }

        override fun roleChanged(game: Game<*>, participant: GameParticipant) = states.roleChanged(player, participant) { null }

        override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) =
            states.released(player, participant, reason)

        override fun disconnected(game: Game<*>, participant: GameParticipant) = states.disconnected(player, participant)

        override fun reconnected(game: Game<*>, participant: GameParticipant) = states.reconnected(player, participant)
    }

    @AfterEach
    fun close() {
        scope.close()
        executor.shutdown()
        assertEquals(emptyList<Throwable>(), failures)
    }

    private fun member() = GameMember.of(state.id, state.name)

    private fun spec(rejoin: RejoinPolicy = RejoinPolicy.Never): GameSpec<String> = gameSpec("plain", "lobby") {
        players(1, 8)
        this.rejoin = rejoin
    }

    private fun playersThread(action: () -> Unit) {
        ownsPlayer = true
        try {
            action()
        } finally {
            ownsPlayer = false
        }
    }

    private fun runWaiting() = playersThread { while (waiting.isNotEmpty()) waiting.removeFirst()() }

    private fun runNextTick() {
        val due = later.toList()
        later.clear()
        playersThread { due.forEach { it() } }
        runWaiting()
    }

    /** Refuses the next [times] teleports as Canvas does while a player is on their way elsewhere, then lets them arrive. */
    private fun refuseTeleports(times: Int) {
        var left = times
        state.teleportResult = {
            check(left-- <= 0) { "Cannot teleport async when another region handoff is present!" }
            CompletableFuture.completedFuture(true)
        }
    }

    private fun assertUntouched() {
        assertEquals(7, state.level)
        assertEquals(GameMode.SURVIVAL, state.gameMode)
    }

    @Test
    fun `a game saves and clears a joining player and gives everything back when they leave`() {
        val game = games.start(spec())
        game.join(member()).getOrThrow()
        runWaiting()
        assertEquals(0, state.level)
        assertEquals(GameMode.ADVENTURE, state.gameMode)
        game.leave(state.id)
        runWaiting()
        assertUntouched()
        assertEquals(10.0, state.teleports.last().x)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a player whose game ended before their state was saved is left as they were`() {
        val game = games.start(gameSpec<String>("short", "lobby") { state("lobby") { onJoin { game.end() } } })
        game.join(member())
        runWaiting()
        assertUntouched()
        assertTrue(state.data.isEmpty())
        assertTrue(state.teleports.isEmpty())
    }

    @Test
    fun `a player who leaves on their own thread before their state was saved keeps it`() {
        val game = games.start(spec())
        game.join(member()).getOrThrow()
        playersThread { game.leave(state.id) }
        runWaiting()
        assertUntouched()
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `moving straight to another game still gives back what the player had before the first`() {
        val first = games.start(spec())
        val second = games.start(spec())
        first.join(member()).getOrThrow()
        runWaiting()
        first.leave(state.id)
        playersThread { second.join(member()).getOrThrow() }
        runWaiting()
        assertEquals(0, state.level)
        second.leave(state.id)
        runWaiting()
        assertUntouched()
    }

    @Test
    fun `a player who skips through a game that never saved them is saved by the next one`() {
        val first = games.start(spec())
        val second = games.start(spec())
        first.join(member()).getOrThrow()
        first.leave(state.id)
        second.join(member()).getOrThrow()
        runWaiting()
        assertEquals(0, state.level)
        second.leave(state.id)
        runWaiting()
        assertUntouched()
    }

    @Test
    fun `leaving from an event of being admitted restores what was saved`() {
        val game = games.start(spec())
        var left = false
        state.onGameMode = {
            if (!left) {
                left = true
                game.leave(state.id)
            }
        }
        game.join(member()).getOrThrow()
        runWaiting()
        assertUntouched()
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a player quitting before they were restored is saved as they were, with their return kept for the next join`() {
        val game = games.start(spec())
        game.join(member()).getOrThrow()
        runWaiting()
        game.leave(state.id)
        playersThread { states.quit(player) { games.disconnected(state.id) } }
        assertUntouched()
        assertTrue(state.teleports.isEmpty())
        assertTrue(key in state.data)

        runWaiting()
        assertTrue(state.teleports.isEmpty())
        states.sendBack(player)
        runWaiting()
        assertEquals(10.0, state.teleports.single().x)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a disconnected player is saved as they were and gets the game's state back on returning`() {
        val game = games.start(spec(RejoinPolicy.Within(100)))
        game.join(member()).getOrThrow()
        game.transition("playing")
        runWaiting()
        state.level = 3
        playersThread { states.quit(player) { games.disconnected(state.id) } }
        assertUntouched()
        games.reconnected(member())
        runWaiting()
        assertEquals(3, state.level)
        assertEquals(GameMode.ADVENTURE, state.gameMode)
        game.leave(state.id)
        runWaiting()
        assertUntouched()
    }

    private fun storeReturn(world: String = "lobby") {
        state.data[key] = "minecraft:$world|10.0|64.0|10.0|0.0|0.0"
    }

    @Test
    fun `a player returning on a server that cannot teleport during login is at their place in the game a tick later`() {
        val game = games.start(spec(RejoinPolicy.Within(100)))
        game.join(member()).getOrThrow()
        game.transition("playing")
        runWaiting()
        state.location = Location(lobby, 50.0, 64.0, 50.0)
        playersThread { states.quit(player) { games.disconnected(state.id) } }
        states.loggingIn(player)
        games.reconnected(member())
        runWaiting()
        assertEquals(GameMode.ADVENTURE, state.gameMode)
        assertTrue(state.teleports.isEmpty())
        runNextTick()
        assertEquals(50.0, state.teleports.single().x)
        assertTrue(later.isEmpty())
    }

    @Test
    fun `a return the server refuses while the player is on their way elsewhere is followed once they arrived`() {
        storeReturn()
        refuseTeleports(2)
        states.sendBack(player)
        runWaiting()
        assertTrue(key in state.data)
        runNextTick()
        runNextTick()
        assertEquals(3, state.teleports.size)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a teleport that was put off never follows a newer one or outlives the game that asked for it`() {
        val game = games.start(spec())
        val participant = game.join(member()).getOrThrow()
        runWaiting()
        refuseTeleports(1)
        states.teleport(player, participant, Location(lobby, 90.0, 64.0, 0.0))
        runWaiting()
        game.leave(state.id)
        runWaiting()
        runNextTick()
        assertEquals(listOf(90.0, 10.0), state.teleports.map { it.x })
    }

    @Test
    fun `a teleport the server never allows is given up and reported`() {
        storeReturn()
        refuseTeleports(Int.MAX_VALUE)
        states.sendBack(player)
        runWaiting()
        while (later.isNotEmpty()) runNextTick()
        assertEquals(1, failures.size)
        assertTrue(key in state.data)
        failures.clear()
    }

    @Test
    fun `a return waits in the player's data until its world is loaded again`() {
        storeReturn()
        loadedWorlds.clear()
        states.sendBack(player)
        runWaiting()
        assertTrue(key in state.data)
        assertTrue(state.teleports.isEmpty())
        loadedWorlds[lobby.name] = lobby
        states.sendBack(player)
        runWaiting()
        assertEquals(10.0, state.teleports.single().x)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a return that cannot be read is dropped`() {
        state.data[key] = "nonsense"
        states.sendBack(player)
        runWaiting()
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a return stays after a teleport that was refused or failed`() {
        val answers = listOf<CompletableFuture<Boolean>>(
            CompletableFuture.completedFuture(false),
            CompletableFuture.failedFuture(IllegalStateException("no chunk")),
        )
        answers.forEach { answer ->
            storeReturn()
            state.teleportResult = { answer }
            states.sendBack(player)
            runWaiting()
            assertTrue(key in state.data)
        }
    }

    @Test
    fun `an arrival from an earlier return never clears the one a new game wrote`() {
        val arrival = CompletableFuture<Boolean>()
        storeReturn()
        state.teleportResult = { arrival }
        states.sendBack(player)
        runWaiting()
        games.start(spec()).join(member()).getOrThrow()
        runWaiting()
        arrival.complete(true)
        runWaiting()
        assertTrue(key in state.data)
    }

    @Test
    fun `an unfinished return survives another game, and is followed once its world is loaded`() {
        storeReturn("home")
        states.sendBack(player)
        val game = games.start(spec())
        game.join(member()).getOrThrow()
        runWaiting()
        assertTrue(state.teleports.isEmpty())
        game.leave(state.id)
        runWaiting()
        assertUntouched()
        assertEquals(lobby.name, state.teleports.single().world?.name)
        assertEquals("minecraft:home", (state.data[key] as String).substringBefore('|'))

        loadedWorlds["home"] = world("home")
        states.sendBack(player)
        runWaiting()
        assertEquals("home", state.teleports.last().world?.name)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `leaving a game follows an unfinished return whose world was loaded meanwhile`() {
        storeReturn("home")
        val game = games.start(spec())
        game.join(member()).getOrThrow()
        runWaiting()
        loadedWorlds["home"] = world("home")
        game.leave(state.id)
        runWaiting()
        assertEquals("home", state.teleports.single().world?.name)
        assertTrue(state.data.isEmpty())
    }

    @Test
    fun `a player quitting while their game cannot be told is saved as they were, and returns to the game as they left it`() {
        val game = games.start(spec(RejoinPolicy.Within(100)))
        game.join(member()).getOrThrow()
        game.transition("playing")
        runWaiting()
        state.level = 3
        playersThread { states.quit(player) { } }
        assertUntouched()
        games.disconnected(state.id)
        runWaiting()
        games.reconnected(member())
        runWaiting()
        assertEquals(3, state.level)
        game.leave(state.id)
        runWaiting()
        assertUntouched()
    }

    @Test
    fun `a change a handler asked for never reaches a player whose game ended before their thread got to it`() {
        val game = games.start(spec())
        val participant = game.join(member()).getOrThrow()
        states.change(player, participant) { state.level = 99 }
        game.end()
        runWaiting()
        assertUntouched()
    }

    @Test
    fun `a change a handler asked for waits for the player's own state to be saved, on whichever thread it asks`() {
        val game = games.start(spec())
        val participant = game.join(member()).getOrThrow()
        var found: Int? = null
        playersThread {
            states.change(player, participant) {
                found = state.level
                state.level = 50
            }
        }
        assertEquals(0, found)
        assertEquals(50, state.level)
        game.leave(state.id)
        runWaiting()
        assertUntouched()
    }

    @Test
    fun `a change a handler asked for skips a player who disconnected or has joined the game anew since`() {
        val game = games.start(spec(RejoinPolicy.Within(100)))
        val before = game.join(member()).getOrThrow()
        game.leave(state.id)
        val now = game.join(member()).getOrThrow()
        runWaiting()
        game.transition("playing")
        states.change(player, before) { state.level = 99 }
        runWaiting()
        assertEquals(0, state.level)
        playersThread { states.quit(player) { games.disconnected(state.id) } }
        states.change(player, now) { state.level = 99 }
        runWaiting()
        assertUntouched()
    }

    private fun world(name: String): World = proxy(World::class.java) { method, _ ->
        when (method) {
            "getKey" -> NamespacedKey("minecraft", name)
            "getName", "toString" -> name
            "hashCode" -> name.hashCode()
            "equals" -> false
            else -> unsupported(method)
        }
    }
}
