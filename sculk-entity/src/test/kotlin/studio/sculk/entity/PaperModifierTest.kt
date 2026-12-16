package studio.sculk.entity

import net.kyori.adventure.key.Key
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeInstance
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.paper.withEntity
import studio.sculk.testkit.FakeRuntime
import studio.sculk.text.Text
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/** Which handle a modifier on an entity belongs to when two add the same one. */
class PaperModifierTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private val entities = PaperEntities(runtime, fake(Plugin::class.java) { _, _ -> null }, Text.DEFAULT)
    private val speed = ScopedModifier(Key.key("test", "speed"), 0.2, AttributeModifier.Operation.ADD_NUMBER)
    private val attribute = fake(Attribute::class.java) { _, _ -> null }
    private val onEntity = HashMap<NamespacedKey, AttributeModifier>()
    private val instance = fake(AttributeInstance::class.java) { method, args ->
        when (method) {
            "getModifier" -> onEntity[args[0] as NamespacedKey]
            "removeModifier" -> onEntity.remove(args[0] as? NamespacedKey ?: (args[0] as AttributeModifier).key)
            "addTransientModifier" -> (args[0] as AttributeModifier).let { onEntity[it.key] = it }
            else -> error("the test attribute cannot answer $method")
        }
    }
    private val id = UUID.randomUUID()
    private val zombie = fake(LivingEntity::class.java) { method, _ ->
        when (method) {
            "getUniqueId" -> id
            "getType" -> EntityType.ZOMBIE
            "getAttribute" -> instance
            else -> error("the test entity cannot answer $method")
        }
    }

    @AfterEach
    fun close() = runtime.close()

    private fun modify(): PaperModifier = PaperModifier(entities, zombie, attribute, AttributeKey.MOVEMENT_SPEED, speed, entities.scope)
        .also { handle -> runtime.executor.run { withEntity(zombie) { entities.place(handle) } } }

    @Test
    fun `closing a replaced handle leaves an identical modifier of the next one alone`() {
        val first = modify()
        val second = modify()
        assertFalse(first.isActive)
        first.close()
        runtime.executor.tick(2)
        assertEquals(1, onEntity.size)
        second.close()
        runtime.executor.tick(2)
        assertEquals(0, onEntity.size)
    }

    @Test
    fun `a removal that still waits when the modifier is added again leaves the new one alone`() {
        val first = modify()
        val second = PaperModifier(entities, zombie, attribute, AttributeKey.MOVEMENT_SPEED, speed, entities.scope)
        runtime.executor.run {
            withEntity(zombie) {
                // Closed on another thread just before: its removal is queued behind this work.
                Thread(first::close).apply { start() }.join()
                entities.place(second)
            }
        }
        runtime.executor.tick(2)
        assertTrue(second.isActive)
        assertEquals(1, onEntity.size)
    }

    private fun <T> fake(type: Class<T>, answer: (String, Array<Any?>) -> Any?): T {
        val handler = InvocationHandler { self, method, args ->
            when (method.name) {
                "equals" -> self === args[0]
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> answer(method.name, args ?: emptyArray())
            }
        }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }
}
