package studio.sculk.game.paper

import org.bukkit.World
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.testkit.FakeExecutor
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldUnloadRefused
import studio.sculk.world.Worlds
import studio.sculk.world.testing.FakeWorlds
import java.nio.file.Path

class ArenaCopyTest {
    private val key = WorldKey("test:skyfall-copy-1")
    private val executor = FakeExecutor(FakeExecutor.ThreadModel.SINGLE_THREAD)
    private val scope = SculkScope.root("arena-copy", executor) { throw it }

    /** The server's loaded worlds by key, as Bukkit answers. */
    private val loaded = mutableMapOf<WorldKey, World>()
    private val unloads = mutableListOf<World?>()

    /** Runs before each unload is answered; true when players are still inside. */
    private var occupied: () -> Boolean = { false }

    private val worlds = object : Worlds by FakeWorlds(scope) {
        override suspend fun create(spec: WorldSpec): SculkResult<WorldKey> {
            loaded.getOrPut(spec.key) { world("copy") }
            return SculkResult.success(spec.key)
        }

        override suspend fun unload(world: WorldKey, save: Boolean): SculkResult<Unit> {
            assertFalse(save)
            unloads += loaded[world]
            if (occupied()) return WorldUnloadRefused(world, WorldUnloadRefused.Reason.PLAYERS_PRESENT)
            loaded.remove(world)
            return SculkResult.ok()
        }
    }
    private val copy = ArenaCopy("skyfall-copy-1", key, Path.of("skyfall-copy-1"), worlds, loaded::get)

    @AfterEach
    fun close() {
        scope.close()
        executor.shutdown()
    }

    private fun world(name: String): World = proxy(World::class.java) { method, _ ->
        if (method == "toString") name else unsupported(method)
    }

    private fun load(): SculkResult<WorldKey> = executor.run { copy.load(WorldSpec(key, copy.name)) }

    private fun unload(): SculkResult<Unit> = executor.run { copy.unload(attempts = 5, retryTicks = 1) }

    @Test
    fun `a copy is unloaded once its players are out`() {
        assertInstanceOf(SculkResult.Success::class.java, load())
        var waiting = 2
        occupied = { waiting-- > 0 }
        assertInstanceOf(SculkResult.Success::class.java, unload())
        assertEquals(3, unloads.size)
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun `a world loaded under the copy's key between two attempts is never unloaded`() {
        load()
        val replacement = world("replacement")
        occupied = {
            loaded[key] = replacement
            true
        }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, unload())
        assertEquals(listOf("copy"), unloads.map { it.toString() })
        assertSame(replacement, loaded[key])
        assertTrue(copy.isReplaced())
    }

    @Test
    fun `a copy never passes for a world that took its key before it was loaded`() {
        val earlier = world("earlier")
        loaded[key] = earlier
        assertInstanceOf(SculkFailure.OperationFailed::class.java, load())
        assertTrue(copy.isReplaced())
        assertInstanceOf(SculkFailure.OperationFailed::class.java, unload())
        assertTrue(unloads.isEmpty())
        assertSame(earlier, loaded[key])
    }
}
