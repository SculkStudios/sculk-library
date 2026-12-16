package studio.sculk.effect

import net.kyori.adventure.key.Key
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/** What marking an entity leaves on it and in the table, whatever happens to the entity first. */
@OptIn(SculkInternal::class)
class PaperWaypointsTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.canvas()).apply { start() }
    private val executor = runtime.executor
    private val icons = HashMap<LivingEntity, Icon>()
    private val plugin = fake(Plugin::class.java) { if (it == "getName" || it == "namespace") "test" else null }
    private val work = EntityWork(plugin, runtime.scope, OwnerTasks(executor, runtime.logged, "test", stopping = { false }))
    private val waypoints = PaperWaypoints(work, { Adapter() }, locatorBarDisabled = false)
    private val marker = WaypointSpec(WaypointStyle.BOWTIE, Color.RED, 32.0)

    private data class Icon(var style: Key = WaypointStyle.DEFAULT.key, var color: Color? = null, val ranges: MutableSet<Key> = HashSet())

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `a mob that leaves the world gets its look back and is forgotten, whenever its handle closes`() {
        val mob = mob()
        val handle = waypoints.show(mob, marker).getOrThrow()
        executor.tick()
        assertEquals(Icon(WaypointStyle.BOWTIE.key, Color.RED), icons.getValue(mob).copy(ranges = HashSet()))
        on(mob) { waypoints.removed(mob) }
        assertEquals(Icon(), icons[mob])
        assertEquals(0, waypoints.size)
        executor.remove(mob.ref)
        handle.close()
        settle()
        assertEquals(0, waypoints.size)
    }

    @Test
    fun `marking or hiding a mob that already left keeps nothing of it`() {
        val mob = mob()
        executor.remove(mob.ref)
        waypoints.show(mob, marker)
        waypoints.hide(mob)
        executor.tickUntil { waypoints.size == 0 }
        assertEquals(emptyMap<LivingEntity, Icon>(), icons)
    }

    @Test
    fun `a mob loaded again with the same id is marked anew, and the end of the old one leaves it alone`() {
        val old = mob()
        val first = waypoints.show(old, marker).getOrThrow()
        executor.tick()
        on(old) { waypoints.removed(old) }
        val reloaded = mob(old.uniqueId)
        waypoints.show(reloaded, marker)
        executor.tick()
        on(old) { waypoints.removed(old) }
        first.close()
        settle()
        assertEquals(WaypointStyle.BOWTIE.key, icons.getValue(reloaded).style)
        assertEquals(Icon(), icons[old])
        assertEquals(1, waypoints.size)
    }

    private fun settle() {
        while (executor.pendingCount > 0) executor.tick()
    }

    private fun on(entity: LivingEntity, action: () -> Unit) {
        work.onEntity(entity) { action() }
        executor.tick()
    }

    private fun mob(id: UUID = UUID.randomUUID()): LivingEntity = fake(LivingEntity::class.java) { method ->
        when (method) {
            "getUniqueId" -> id
            "getType" -> EntityType.ZOMBIE
            else -> null
        }
    }

    private fun <T> fake(type: Class<T>, answer: (String) -> Any?): T {
        val handler = InvocationHandler { self, method, args ->
            when (method.name) {
                "equals" -> self === args[0]
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> answer(method.name) ?: error("the test fake ${type.simpleName} cannot answer ${method.name}")
            }
        }
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
    }

    private inner class Adapter : WaypointAdapter {
        private fun icon(entity: LivingEntity): Icon {
            check(executor.owns(ExecutionContext.Entity(entity.ref))) { "this thread does not own the mob" }
            return icons.getOrPut(entity) { Icon() }
        }

        override fun style(entity: LivingEntity): Key = icon(entity).style

        override fun color(entity: LivingEntity): Color? = icon(entity).color

        override fun setStyle(entity: LivingEntity, style: Key) {
            icon(entity).style = style
        }

        override fun setColor(entity: LivingEntity, color: Color?) {
            icon(entity).color = color
        }

        override fun modifyRange(entity: LivingEntity, key: NamespacedKey, amount: Double, multiply: Boolean): Boolean =
            icon(entity).ranges.add(key)

        override fun unmodifyRange(entity: LivingEntity, key: NamespacedKey) {
            icon(entity).ranges.remove(key)
        }
    }
}
