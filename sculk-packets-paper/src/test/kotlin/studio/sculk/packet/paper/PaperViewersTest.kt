package studio.sculk.packet.paper

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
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
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

/** Which world's real blocks a viewer is sent, when and on whose thread, on a regionized server. */
@OptIn(SculkInternal::class)
class PaperViewersTest {
    private val runtime = FakeRuntime(platform = FakeRuntime.folia()).apply { start() }
    private var ownsChunks = true

    // A player and the chunks around them share a region, which the fake executor takes for two.
    private val executor = object : SculkExecutor by runtime.executor {
        override fun owns(context: ExecutionContext): Boolean = if (context is ExecutionContext.Region) {
            ownsChunks && owns(ExecutionContext.Entity(steve.ref))
        } else {
            runtime.executor.owns(
                context,
            )
        }
    }
    private val overworld = world("overworld")
    private val nether = world("the_nether")
    private var x = 0.0
    private val sent = mutableListOf<Any?>()
    private val stone = fake(BlockData::class.java) { _, _ -> null }
    private val gold = fake(BlockData::class.java) { _, _ -> null }
    private var real = stone
    private var standsIn = overworld
    private val steve: Player = UUID.randomUUID().let { id ->
        lateinit var player: Player
        player = fake(Player::class.java) { method, args ->
            when (method) {
                "getUniqueId" -> id

                "getType" -> EntityType.PLAYER

                "getWorld" -> standsIn

                "getLocation" -> Location(standsIn, x, 64.0, 0.0)

                "getViewDistance" -> 8

                // What Paper 1.21.4 answers for every chunk.
                "isChunkSent" -> false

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

    private fun task(work: () -> Unit) = object : SculkExecutor.Work {
        override fun run() = work()
    }

    private fun asViewer(work: () -> Unit) {
        runtime.executor.schedule(ExecutionContext.Entity(steve.ref), 0, task(work))
        runtime.executor.tick()
    }

    private fun resend() = viewers.resendBlocks(steve.uniqueId, WORLD, listOf(BlockPosition(1, 64, 1)))

    @Test
    fun `real blocks are read and sent before the call returns when the viewer's thread owns their chunk`() {
        asViewer {
            resend()
            assertEquals(listOf<Any?>(stone), sent)
        }
        runtime.executor.tick(3)
        assertEquals(1, sent.size)
    }

    @Test
    fun `a block in a chunk of another region is read once the viewer's region has it, so a newer one is never undone`() {
        ownsChunks = false
        asViewer(::resend)
        runtime.executor.tick(2)
        assertEquals(emptyList<Any?>(), sent)
        real = gold
        ownsChunks = true
        runtime.executor.tick(3)
        assertEquals(listOf<Any?>(gold), sent)
    }

    @Test
    fun `a viewer who left the world meanwhile is not sent its blocks`() {
        ownsChunks = false
        asViewer(::resend)
        standsIn = nether
        ownsChunks = true
        runtime.executor.tick(3)
        assertEquals(emptyList<Any?>(), sent)
        assertEquals(0, runtime.executor.pendingCount)
    }

    @Test
    fun `a chunk of another region is not waited for once it is out of the viewer's sight`() {
        ownsChunks = false
        asViewer(::resend)
        assertEquals(1, runtime.executor.pendingCount)
        x = 16.0 * 9
        runtime.executor.tick()
        assertEquals(0, runtime.executor.pendingCount)
        assertEquals(emptyList<Any?>(), sent)
    }

    private fun world(name: String): World {
        lateinit var world: World
        world = fake(World::class.java) { method, args ->
            when (method) {
                "getKey" -> NamespacedKey.minecraft(name)

                "isChunkLoaded" -> true

                "getBlockAt" -> {
                    val (x, y, z) = args.map { (it as Int).toDouble() }
                    fake(Block::class.java) { asked, _ ->
                        when (asked) {
                            "getLocation" -> Location(world, x, y, z)
                            "getBlockData" -> real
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
