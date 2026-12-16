@file:OptIn(SculkInternal::class)

package studio.sculk.recipe

import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionBrewer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.EntityRef
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.item.item
import studio.sculk.paper.OwnerTasks
import studio.sculk.runtime.SculkLog
import java.lang.reflect.Proxy
import java.util.UUID

class RecipeCleanupTest {
    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args.orEmpty())
        } as T

    private val entity = ExecutionContext.Entity(
        object : EntityRef {
            override val id: UUID = UUID.randomUUID()
            override val description: String = "Alex"
        },
    )
    private var context: ExecutionContext = ExecutionContext.Global
    private var stopping = false
    private val pending = mutableListOf<SculkExecutor.Work>()
    private val executor = stub<SculkExecutor> { method, args ->
        when (method) {
            "owns" -> args[0] == context

            "schedule" -> {
                assertEquals(ExecutionContext.Global, args[0])
                pending += args[2] as SculkExecutor.Work
                SculkHandle.NONE
            }

            else -> error(method)
        }
    }
    private val log = stub<SculkLog> { _, args -> error(args.toList()) }
    private val tasks = OwnerTasks(executor, log, "test", stopping = { stopping })
    private val removed = mutableListOf<Pair<String, ExecutionContext>>()
    private val brewer = stub<PotionBrewer> { method, _ ->
        removed += method to context
        null
    }
    private val server = stub<Server> { method, _ ->
        when (method) {
            "getPotionBrewer" -> brewer

            "removeRecipe" -> {
                removed += method to context
                true
            }

            else -> error(method)
        }
    }
    private val plugin = stub<Plugin> { _, _ -> server }
    private val root = ResourceScope.root("plugin")
    private val recipes = Recipes(plugin, root, tasks)
    private val input = Ingredient.of(Material.STICK)
    private val result = item(Material.DIAMOND)
    private val specs = listOf(
        RecipeSpec.Stonecutting(NamespacedKey("test", "stone"), input, result),
        RecipeSpec.Brewing(NamespacedKey("test", "brew"), input, input, result),
    )

    private fun drain() {
        context = ExecutionContext.Global
        pending.toList().forEach { it.run() }
        pending.clear()
    }

    @Test
    fun `closing the handle or scope removes recipes and mixes once on the global owner`() {
        for (caller in listOf(ExecutionContext.Async, entity, ExecutionContext.Global)) {
            for (scopeFirst in listOf(false, true)) {
                val scope = root.child("round")
                val handle = recipes.own(specs, scope)
                context = caller
                if (scopeFirst) scope.close() else handle.close()
                scope.close()
                handle.close()
                if (caller == ExecutionContext.Global) assertTrue(pending.isEmpty()) else assertTrue(removed.isEmpty())
                drain()
                assertEquals(listOf("removeRecipe" to ExecutionContext.Global, "removePotionMix" to ExecutionContext.Global), removed)
                removed.clear()
            }
        }
    }

    @Test
    fun `a delayed close cannot remove a new registration of the same specs`() {
        val old = recipes.own(specs, root)
        context = entity
        old.close()
        context = ExecutionContext.Global
        val current = recipes.own(specs, root)
        drain()
        assertTrue(removed.isEmpty())
        current.close()
        assertEquals(2, removed.size)
    }

    @Test
    fun `shutdown drains outstanding removals inline and never schedules more`() {
        val old = recipes.own(specs.take(1), root)
        recipes.own(specs.drop(1), root)
        context = ExecutionContext.Async
        old.close()
        assertEquals(1, pending.size)
        stopping = true
        root.close()
        assertEquals(1, pending.size)
        assertEquals(2, removed.size)
        drain()
        assertEquals(2, removed.size)
    }
}
