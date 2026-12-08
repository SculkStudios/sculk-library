package studio.sculk.item

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.testing.FakeCustomItemSource
import studio.sculk.testkit.FakeExecutor

@OptIn(SculkExperimental::class)
class CustomItemSourceTest {
    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val items = CustomItems()
    private val ruby = Key.key("nexo:ruby")

    @Test
    fun `an item asked for before its plugin has loaded is ItemsNotLoaded, not unknown`() {
        val nexo = FakeCustomItemSource("Nexo").apply { define(ruby) }
        items.register(scope, nexo)
        val failure = assertInstanceOf(ItemsNotLoaded::class.java, items.create(ruby).failureOrNull())
        assertEquals("Nexo", failure.plugin)
    }

    @Test
    fun `an id a loaded plugin does not have is invalid input`() {
        val nexo = FakeCustomItemSource("Nexo").apply { load() }
        items.register(scope, nexo)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, items.create(ruby).failureOrNull())
    }

    @Test
    fun `a source with its own namespaces is asked for any id but vanilla ones`() {
        val itemsAdder = FakeCustomItemSource("ItemsAdder", ownNamespaces = true).apply { load() }
        val nexo = FakeCustomItemSource("Nexo").apply { load() }
        items.register(scope, itemsAdder)
        items.register(scope, nexo)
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
        items.register(scope, nexo)
        assertInstanceOf(ItemsNotLoaded::class.java, items.create(ItemRef.of(ruby)).failureOrNull())
        assertEquals(listOf(ruby), nexo.requested)
    }
}
