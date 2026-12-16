package studio.sculk.world

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.PluginChunkTickets
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/** The world module's holds and another module's, such as an NPC's, on one chunk of one plugin. */
@OptIn(SculkInternal::class)
class SharedChunkTicketsTest {
    private val chunk = ChunkPosition(3, -7)
    private val held = mutableSetOf<ChunkPosition>()
    private val world = fake(World::class.java) { method, args ->
        when (method) {
            "getUID" -> UUID(0, 1)
            "getKey" -> NamespacedKey.minecraft("overworld")
            "addPluginChunkTicket" -> held.add(ChunkPosition(args[0] as Int, args[1] as Int))
            "removePluginChunkTicket" -> held.remove(ChunkPosition(args[0] as Int, args[1] as Int))
            else -> null
        }
    }
    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)
    private val tickets = PluginChunkTickets(fake(Plugin::class.java) { _, _ -> null })
    private val ledger = TicketLedger()
    private val load = BukkitLoad(WorldKeys.of(world), world, tickets)

    init {
        // Bukkit.setServer asks for build information only a real server provides.
        serverField.set(null, fake(Server::class.java) { method, _ -> if (method == "getWorld") world else null })
    }

    @AfterEach
    fun restore() = serverField.set(null, before)

    @Test
    fun `each borrower renews a ticket cleared by the plugin even when a world hold remains`() {
        ledger.acquire(load, chunk)
        held.clear()
        ledger.acquire(load, chunk)
        assertEquals(setOf(chunk), held)
        ledger.release(load, chunk)
        assertEquals(setOf(chunk), held)
        ledger.release(load, chunk)
        assertEquals(emptySet<ChunkPosition>(), held)
    }

    @Test
    fun `a chunk another module held first stays loaded for the world hold that outlives it`() {
        val other = tickets.acquire(world, chunk.x, chunk.z)
        ledger.acquire(load, chunk)
        other.close()
        assertEquals(setOf(chunk), held)
        ledger.release(load, chunk)
        assertEquals(emptySet<ChunkPosition>(), held)
    }

    @Test
    fun `a chunk the world module held first stays loaded for the other module that outlives it`() {
        ledger.acquire(load, chunk)
        val other = tickets.acquire(world, chunk.x, chunk.z)
        ledger.release(load, chunk)
        assertEquals(setOf(chunk), held)
        other.close()
        assertEquals(emptySet<ChunkPosition>(), held)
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
