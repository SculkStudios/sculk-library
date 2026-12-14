package studio.sculk.example.lobby

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.config.SculkConfig
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.presentation.WarmupCancel
import studio.sculk.presentation.WarmupResult
import studio.sculk.presentation.testing.FakeCountdowns
import studio.sculk.region.Cuboid
import studio.sculk.region.ShapeConfig
import studio.sculk.region.testing.FakeRegions
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Files
import java.nio.file.Path

/** The spawn area's greetings, the /spawn warmup and the config that places them. */
class SpawnTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("lobby", executor) { failures += it }
    private val overworld = WorldKey("minecraft:overworld")
    private val steve = TestPlayer("Steve")

    @AfterEach
    fun close() {
        scope.close()
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `walking into spawn greets the player and walking out says goodbye`() {
        val regions = FakeRegions(scope)
        SpawnArea(regions) { LobbySettings() }.apply {
            update()
            greet()
        }

        regions.join(steve.player, overworld, 100.0, 64.0, 100.0)
        regions.move(steve.player, overworld, 0.0, 64.0, 0.0)
        regions.move(steve.player, overworld, 100.0, 64.0, 0.0)

        assertEquals(listOf("Welcome to spawn.", "You left spawn."), steve.messages)
        assertEquals(emptyList<Throwable>(), regions.failures)
    }

    @Test
    fun `a reload that moves the spawn area greets a player the new area now holds`() {
        val regions = FakeRegions(scope)
        var settings = LobbySettings()
        val area = SpawnArea(regions) { settings }.apply {
            update()
            greet()
        }
        regions.join(steve.player, overworld, 100.0, 64.0, 100.0)

        settings = settings.copy(spawnArea = Cuboid.between(overworld, 90, 0, 90, 110, 100, 110))
        area.update()

        assertEquals(listOf("Welcome to spawn."), steve.messages)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `spawn teleports only a player who stood still through the warmup`() {
        val countdowns = FakeCountdowns()
        val arrived = mutableListOf<String>()
        val spawn = SpawnTeleport(countdowns, { LobbySettings(spawnWarmupSeconds = 2) }) { arrived += it.name }
        val alex = TestPlayer("Alex")

        val still = scope.async { spawn.travel(steve.player) }
        val restless = scope.async { spawn.travel(alex.player) }
        executor.tick(10)
        countdowns.move(alex.player)
        executor.tickUntil { still.isCompleted && restless.isCompleted }

        assertEquals(WarmupResult.Completed, still.getCompleted())
        assertEquals(WarmupResult.Cancelled(WarmupCancel.MOVE), restless.getCompleted())
        assertEquals(listOf("Steve"), arrived)
    }

    @Test
    fun `the first start writes a config an operator can read, and it loads back the same`(@TempDir dir: Path) {
        val file = dir.resolve("config.yml")
        val written = SculkConfig.load<LobbySettings>(file) { serializers = ShapeConfig.serializers }.getOrThrow()
        val text = Files.readString(file)
        val again = SculkConfig.load<LobbySettings>(file) { serializers = ShapeConfig.serializers }.getOrThrow()

        assertEquals(LobbySettings(), written.value)
        assertEquals(written.value, again.value)
        check("vote-reward: 50" in text) { text }
        check("minecraft:overworld" in text) { text }
    }
}
