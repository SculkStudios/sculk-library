package studio.sculk.packet.paper

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/** Which world's real blocks a viewer is sent, and on whose thread, on a regionized server. */
@OptIn(SculkInternal::class)
class PaperViewersTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private val executor = runtime.executor
    private val overworld = world()
    private val nether = world()
    private val sent = mutableListOf<Any?>()
    private val stone = fake(BlockData::class.java) { _, _ -> null }
    private var standsIn = overworld
    private val steve: Player = UUID.randomUUID().let { id ->
        lateinit var player: Player
        player = fake(Player::class.java) { method, args ->
            when (method) {
                "getUniqueId" -> id

                "getType" -> EntityType.PLAYER

                "getWorld" -> standsIn

                "sendBlockChange" -> {
                    check(executor.owns(ExecutionContext.Entity(player.ref))) { "this thread does not own the viewer" }
                    sent += args[1]
                    null
                }

                else -> null
            }
        }
        player
    }
    private val server = fake(Server::class.java) { method, _ ->
        when (method) {
            "getPlayer" -> steve
            "getWorld" -> overworld
            else -> null
        }
    }
    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)
    private val tasks = OwnerTasks(executor, runtime.logged, "Viewers", stopping = { false })
    private val viewers = PaperViewers(fake(Plugin::class.java) { _, _ -> null }, executor) { tasks }

    init {
        // Bukkit.setServer asks for build information only a real server provides.
        serverField.set(null, server)
    }

    @AfterEach
    fun close() {
        serverField.set(null, before)
        runtime.close()
    }

    @Test
    fun `real blocks are sent on the viewer's own thread`() {
        viewers.resendBlocks(steve.uniqueId, WORLD, listOf(BlockPosition(1, 64, 1)))
        executor.tick(3)
        assertEquals(listOf<Any?>(stone), sent)
    }

    @Test
    fun `a viewer who left the world meanwhile is not sent its blocks`() {
        viewers.resendBlocks(steve.uniqueId, WORLD, listOf(BlockPosition(1, 64, 1)))
        standsIn = nether
        executor.tick(3)
        assertEquals(emptyList<Any?>(), sent)
    }

    private fun world(): World {
        lateinit var world: World
        world = fake(World::class.java) { method, args ->
            when (method) {
                "isChunkLoaded" -> true

                "getBlockAt" -> {
                    val (x, y, z) = args.map { (it as Int).toDouble() }
                    fake(Block::class.java) { asked, _ ->
                        when (asked) {
                            "getLocation" -> Location(world, x, y, z)
                            "getBlockData" -> stone
                            else -> null
                        }
                    }
                }

                else -> null
            }
        }
        return world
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

    private companion object {
        val WORLD = WorldKey("minecraft:overworld")
    }
}
