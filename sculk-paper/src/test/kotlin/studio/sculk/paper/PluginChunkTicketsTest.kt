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
    private var held = mutableSetOf<Pair<Any?, Any?>>()
    private var refusing = false
    private var world = loadWorld()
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
        world = loadWorld()
        val after = tickets.acquire(world, 0, 0)
        assertEquals(setOf<Any>(0 to 0), held)
        before.close()
        assertEquals(setOf<Any>(0 to 0), held, "the earlier world's hold is none of this one's")
        after.close()
        assertEquals(emptySet<Any>(), held)
    }

    @Test
    fun `a hold from before a reload leaves alone the ticket the plugin added itself since`() {
        val early = tickets.acquire(world, 0, 0)
        val late = tickets.acquire(world, 0, 0)
        world = loadWorld()
        held += 0 to 0
        early.close()
        tickets.acquire(world, 0, 0).close()
        late.close()
        assertEquals(setOf<Any>(0 to 0), held)
    }

    @Test
    fun `no chunk is held in a world that was unloaded`() {
        val unloaded = world
        world = loadWorld()
        assertThrows<IllegalStateException> { tickets.acquire(unloaded, 0, 0) }
        assertEquals(emptySet<Any>(), held)
    }

    // A world loaded again is another object with the same id and none of the earlier one's tickets.
    private fun loadWorld(): World {
        val own = mutableSetOf<Pair<Any?, Any?>>()
        held = own
        return fake(World::class.java) { method, args ->
            when (method) {
                "getUID" -> id

                "getName" -> "arena"

                "addPluginChunkTicket" -> {
                    if (refusing) throw IllegalStateException("no ticket now")
                    own.add(args[0] to args[1])
                }

                "removePluginChunkTicket" -> own.remove(args[0] to args[1])

                else -> null
            }
        }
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
