package studio.sculk.world.testing

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import org.bukkit.block.data.BlockData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.world.BlockEdits
import studio.sculk.world.BlockEntityEdit
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.floor

class FakeWorldsGameplayTest {
    private val arena = WorldKey("sculk:arena")
    private val step = Key.key("minecraft", "step")
    private val executor = FakeExecutor(FakeExecutor.ThreadModel.REGIONIZED)
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val sculk = SculkScope.root("test", executor) { failures += it }
    private val worlds = FakeWorlds(sculk).add(arena, minY = 0, maxY = 128)

    @AfterEach
    fun close() {
        assertEquals(emptyList<Throwable>(), failures.toList())
        sculk.close()
        executor.shutdown()
    }

    @Test
    fun `a block entity edit lands with its block, and a plain write over it clears it`() {
        val sign = BlockEntityEdit.SignText(listOf(Component.text("Welcome")))
        val first = worlds.edit(arena, BlockEdits.of { set(1, 2, 3, block("oak_sign"), sign) }).getOrThrow()
        executor.run { first.await() }.getOrThrow()
        assertSame(sign, worlds.blockEntityAt(arena, 1, 2, 3))
        val second = worlds.edit(arena, BlockEdits.of { set(1, 2, 3, block("air")) }).getOrThrow()
        executor.run { second.await() }.getOrThrow()
        assertNull(worlds.blockEntityAt(arena, 1, 2, 3))
    }

    @Test
    fun `block entity edits refuse values Minecraft cannot hold`() {
        assertThrows<IllegalArgumentException> { BlockEntityEdit.SignText(List(5) { Component.text(it) }) }
        assertThrows<IllegalArgumentException> { BlockEntityEdit.Spawner(Key.key("minecraft", "zombie"), minDelay = 900, maxDelay = 100) }
        assertThrows<IllegalArgumentException> { BlockEntityEdit.SkullProfile(" ") }
    }

    @Test
    fun `game event handlers run on the region owning the position and can cancel it`() {
        val owned = CopyOnWriteArrayList<Boolean>()
        worlds.onGameEvent(setOf(step)) { heard ->
            owned +=
                sculk.execution.executor.owns(ExecutionContext.Region(arena, floor(heard.x).toInt() shr 4, floor(heard.z).toInt() shr 4))
            heard.cancelled = true
        }
        executor.run { worlds.emitGameEvent(step, arena, 40.5, 64.0, -3.5).getOrThrow() }
        executor.run { worlds.emitGameEvent(Key.key("minecraft", "block_place"), arena, 0.0, 64.0, 0.0).getOrThrow() }
        assertEquals(listOf(true), owned.toList())
        assertTrue(worlds.emitted.first().cancelled)
        assertFalse(worlds.emitted.last().cancelled, "a handler for step does not see block_place")
    }

    @Test
    fun `a game event in a world that is not loaded is refused`() {
        val result = executor.run { worlds.emitGameEvent(step, WorldKey("sculk:missing"), 0.0, 0.0, 0.0) }
        assertTrue(result is SculkFailure.InvalidInput)
    }

    @Test
    fun `vibration handlers end with their scope`() {
        val scope = ResourceScope.root("vibrations")
        val received = CopyOnWriteArrayList<Key>()
        worlds.onVibration(scope = scope) { received += it.event }
        assertFalse(worlds.receive(step, arena, 1, 2, 3))
        scope.close()
        worlds.receive(step, arena, 1, 2, 3)
        assertEquals(listOf(step), received.toList())
    }

    private fun block(name: String): BlockData = Proxy.newProxyInstance(BlockData::class.java.classLoader, arrayOf(BlockData::class.java)) {
            self,
            method,
            args,
        ->
        when (method.name) {
            "toString" -> name
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args?.get(0)
            else -> throw UnsupportedOperationException(method.name)
        }
    } as BlockData
}
