package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkInternal
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

@OptIn(SculkInternal::class)
class PluginChunkTicketsTest {
    private val id = UUID(0, 1)
    private val held = mutableSetOf<Pair<Any?, Any?>>()
    private var refusing = false
    private val world = fake(World::class.java) { method, args ->
        when (method) {
            "getUID" -> id

            "addPluginChunkTicket" -> {
                if (refusing) throw IllegalStateException("no ticket now")
                held.add(args[0] to args[1])
            }

            "removePluginChunkTicket" -> held.remove(args[0] to args[1])

            else -> null
        }
    }
    private val server = fake(Server::class.java) { method, _ -> if (method == "getWorld") world else null }
    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)
    private val tickets = PluginChunkTickets(fake(Plugin::class.java) { _, _ -> null })

    init {
        // Bukkit.setServer asks for build information only a real server provides.
        serverField.set(null, server)
    }

    @AfterEach
    fun restore() = serverField.set(null, before)

    @Test
    fun `a chunk stays loaded until everyone who holds it let go`() {
        val first = tickets.acquire(world, 3, -7)
        val second = tickets.acquire(world, 3, -7)
        tickets.acquire(world, 4, -7)
        repeat(2) { first.close() }
        assertEquals(setOf<Any>(3 to -7, 4 to -7), held, "a hold is given up once however often it is closed")
        second.close()
        assertEquals(setOf<Any>(4 to -7), held)
    }

    @Test
    fun `a ticket the server refused is held by nobody`() {
        refusing = true
        assertThrows<IllegalStateException> { tickets.acquire(world, 0, 0) }
        refusing = false
        tickets.acquire(world, 0, 0).close()
        assertEquals(emptySet<Any>(), held)
    }

    @Test
    fun `a ticket the plugin added itself outlives the holds on its chunk`() {
        held += 0 to 0
        tickets.acquire(world, 0, 0).close()
        assertEquals(setOf<Any>(0 to 0), held)
    }

    @Test
    fun `a hold taken after its world was unloaded and loaded again keeps the chunk loaded`() {
        val before = tickets.acquire(world, 0, 0)
        held.clear()
        val after = tickets.acquire(world, 0, 0)
        assertEquals(setOf<Any>(0 to 0), held)
        before.close()
        after.close()
        assertEquals(emptySet<Any>(), held)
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
