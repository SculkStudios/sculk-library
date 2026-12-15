package studio.sculk.item

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.testing.FakeCustomItemSource
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(SculkExperimental::class)
class CustomItemSourceTest {
    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val items = CustomItems(scope)
    private val ruby = Key.key("nexo:ruby")

    @Test
    fun `an item asked for before its plugin has loaded is ItemsNotLoaded, not unknown`() {
        val nexo = FakeCustomItemSource("Nexo").apply { define(ruby) }
        items.register(nexo)
        val failure = assertInstanceOf(ItemsNotLoaded::class.java, items.create(ruby).failureOrNull())
        assertEquals("Nexo", failure.plugin)
    }

    @Test
    fun `an id a loaded plugin does not have is invalid input`() {
        val nexo = FakeCustomItemSource("Nexo").apply { load() }
        items.register(nexo)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, items.create(ruby).failureOrNull())
    }

    @Test
    fun `a source with its own namespaces is asked for any id but vanilla ones`() {
        val itemsAdder = FakeCustomItemSource("ItemsAdder", ownNamespaces = true).apply { load() }
        val nexo = FakeCustomItemSource("Nexo").apply { load() }
        items.register(itemsAdder)
        items.register(nexo)
        items.create(Key.key("iasurvival:ruby"))
        items.create(Key.key("minecraft:diamond"))
        items.create(ruby)
        assertEquals(listOf(Key.key("iasurvival:ruby"), ruby), itemsAdder.requested)
        assertEquals(listOf(ruby), nexo.requested)
    }

    @Test
    fun `onLoad runs at once when already loaded and again after every reload`() {
        val source = FakeCustomItemSource()
        var loads = 0
        source.onLoad(scope) { loads++ }
        assertEquals(0, loads)
        source.load()
        source.load()
        assertEquals(2, loads)
        source.onLoad(scope) { loads += 10 }
        assertEquals(12, loads)
    }

    @Test
    fun `registration racing the first load delivers that load once`() {
        val start = CyclicBarrier(2)
        repeat(100) {
            val source = FakeCustomItemSource()
            val calls = AtomicInteger()
            val loading = CompletableFuture.runAsync {
                start.await(5, TimeUnit.SECONDS)
                source.load()
            }
            start.await(5, TimeUnit.SECONDS)
            val handle = source.onLoad(scope) { calls.incrementAndGet() }
            loading.get(5, TimeUnit.SECONDS)
            assertEquals(1, calls.get())
            source.load()
            assertEquals(2, calls.get())
            handle.close()
        }
    }

    @Test
    fun `an immediate callback that throws is unsubscribed before the next reload`() {
        val source = FakeCustomItemSource().apply { load() }
        val caller = Thread.currentThread()
        var calls = 0
        assertThrows<IllegalStateException> {
            source.onLoad(scope) {
                assertEquals(caller, Thread.currentThread())
                error("broken")
            }
        }
        source.onLoad(scope) { calls++ }
        source.load()
        assertEquals(2, calls)
    }

    @Test
    fun `a failed listener does not prevent later listeners from receiving a load`() {
        val source = FakeCustomItemSource()
        var calls = 0
        source.onLoad(scope) { error("first") }
        source.onLoad(scope) { error("second") }
        source.onLoad(scope) { calls++ }
        val failure = assertThrows<IllegalStateException> { source.load() }
        assertEquals(1, calls)
        assertEquals("first", failure.message)
        assertEquals("second", failure.suppressed.single().message)
    }

    @Test
    fun `a closed scope stops onLoad listeners`() {
        val source = FakeCustomItemSource()
        val child = scope.child("menu")
        var loads = 0
        source.onLoad(child) { loads++ }
        child.close()
        source.load()
        assertEquals(0, loads)
    }

    @Test
    fun `ids are empty until the plugin loads`() {
        val source = FakeCustomItemSource().apply { define(ruby) }
        assertTrue(source.ids().isEmpty())
        assertFalse(source.isLoaded)
        source.load()
        assertEquals(setOf(ruby), source.ids())
    }

    @Test
    fun `an item reference without a namespace is vanilla`() {
        val diamond = ItemRef.parse("diamond").getOrThrow()
        assertTrue(diamond.isVanilla)
        assertEquals("minecraft:diamond", diamond.toString())
        assertEquals(ItemRef.of(ruby), ItemRef.parse(" nexo:ruby ").getOrThrow())
        assertFalse(ItemRef.of(ruby).isVanilla)
    }

    @Test
    fun `an item reference that is not a key is invalid input`() {
        listOf("", "nexo:", ":ruby", "Nexo:Ruby", "nexo:ruby sword", "a:b:c").forEach { text ->
            assertInstanceOf(SculkFailure.InvalidInput::class.java, ItemRef.parse(text).failureOrNull(), text)
        }
    }

    @Test
    fun `a custom item reference is created through its plugin`() {
        val nexo = FakeCustomItemSource("Nexo").apply { define(ruby) }
        items.register(nexo)
        assertInstanceOf(ItemsNotLoaded::class.java, items.create(ItemRef.of(ruby)).failureOrNull())
        assertEquals(listOf(ruby), nexo.requested)
    }
}
