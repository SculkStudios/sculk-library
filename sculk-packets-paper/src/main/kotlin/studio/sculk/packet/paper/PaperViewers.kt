package studio.sculk.packet.paper

import io.papermc.paper.event.packet.PlayerChunkLoadEvent
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.EntityRef
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.ViewerReach
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.UUID
import kotlin.math.abs

/** The Paper half of every packet backend: players, worlds, entity ids, real blocks, chunk sends and departures. */
@SculkInternal
public class PaperViewers internal constructor(
    private val plugin: Plugin,
    private val executor: SculkExecutor,
    private val ownerTasks: () -> OwnerTasks,
) {
    /** The players of [runtime]'s server, for its plugin. */
    public constructor(runtime: PaperRuntime) : this(runtime.plugin, runtime.scope.execution.executor, { runtime.ownerTasks })

    /** The online player [viewer], or null. */
    public fun player(viewer: UUID): Player? = Bukkit.getPlayer(viewer)

    /** The player of [viewer]'s stay on the server, one object from join to quit; null when offline. */
    public fun connection(viewer: UUID): Any? = player(viewer)

    /** Whether this thread owns [viewer]: the world it reads for them stays theirs until it returns. */
    public fun owns(viewer: UUID): Boolean = player(viewer)?.let { executor.owns(ExecutionContext.Entity(it.ref)) } ?: false

    // A field read of the player's current level, from any thread; only their own knows they are still in it.

    /** The world [viewer] is in, or null when offline. */
    public fun world(viewer: UUID): WorldKey? = player(viewer)?.world?.let(::keyOf)

    /** [viewer] as an entity reference, or null when offline. */
    public fun entity(viewer: UUID): EntityRef? = player(viewer)?.ref

    // Read on the viewer's own thread. The attribute exists from 1.20.5; the fallback covers a server that strips it.

    /** Where [viewer]'s eyes are and how far they reach, or null when offline. */
    public fun reach(viewer: UUID): ViewerReach? {
        val player = player(viewer) ?: return null
        val eye = player.eyeLocation
        val range = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE)?.value
            ?: if (player.gameMode == GameMode.CREATIVE) CREATIVE_REACH else SURVIVAL_REACH
        return ViewerReach(keyOf(player.world), EntityPosition(eye.x, eye.y, eye.z), range)
    }

    /** Disconnects [viewer] with [reason]. */
    public fun kick(viewer: UUID, reason: String) {
        player(viewer)?.kick(Component.text(reason))
    }

    /** An entity id the server will never hand out to a real entity in [world]. */
    // UnsafeValues is deprecated as unsupported, yet it is the only source of ids the server will never reuse.
    @Suppress("DEPRECATION")
    public fun nextEntityId(world: WorldKey): Int {
        val unsafe: Any = Bukkit.getUnsafe()
        val perWorld = PER_WORLD_ID
        return if (perWorld != null) {
            perWorld.invoke(unsafe, worldOf(world)) as Int
        } else {
            GLOBAL_ID.invoke(unsafe) as Int
        }
    }

    /** The loaded world [key]; throws when it is not loaded. */
    public fun worldOf(key: WorldKey): World {
        val namespaced = requireNotNull(NamespacedKey.fromString(key.value)) { "$key is not a namespaced key." }
        return requireNotNull(Bukkit.getWorld(namespaced)) { "No world $key is loaded." }
    }

    /**
     * Sends [viewer] the real blocks at [positions] while they are in [world]; on the viewer's own thread. A block
     * is read and sent in one turn of the thread that owns both, so a later change by the server reaches the client
     * after it. A client ignores a block of a chunk it does not have, which arrives whole when it is sent.
     */
    public fun resendBlocks(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) {
        player(viewer)?.let { resendBlocks(it, world, positions) }
    }

    private fun resendBlocks(player: Player, world: WorldKey, positions: Collection<BlockPosition>) {
        val bukkit = player.world
        if (keyOf(bukkit) != world) return
        val here = player.location
        val sight = player.viewDistance
        // On Folia a chunk the player sees joins their region within ticks, and one still owned by another waits for
        // that. Player.isChunkSent cannot tell which those are: on Paper 1.21.4 it is false for every chunk.
        val elsewhere = positions.groupBy { it.chunkX to it.chunkZ }.filter { (chunk, blocks) ->
            val (x, z) = chunk
            if (!executor.owns(ExecutionContext.Region(world, x, z))) {
                return@filter abs((here.blockX shr 4) - x) <= sight && abs((here.blockZ shr 4) - z) <= sight
            }
            if (bukkit.isChunkLoaded(x, z)) {
                blocks.forEach { at -> bukkit.getBlockAt(at.x, at.y, at.z).let { player.sendBlockChange(it.location, it.blockData) } }
            }
            false
        }
        if (elsewhere.isNotEmpty()) ownerTasks().onEntity(player, 1) { resendBlocks(player, world, elsewhere.values.flatten()) }
    }

    /** Reports chunk sends and departures to [sink] until the handle closes. */
    public fun listen(sink: PacketSink): SculkHandle {
        val listener = object : Listener {
            // Paper fires this right after queueing the chunk, so what is sent here arrives after it.
            @EventHandler(priority = EventPriority.MONITOR)
            fun onChunk(event: PlayerChunkLoadEvent) {
                sink.chunkSent(event.player.uniqueId, keyOf(event.chunk.world), event.chunk.x, event.chunk.z)
            }

            @EventHandler(priority = EventPriority.MONITOR)
            fun onQuit(event: PlayerQuitEvent) {
                sink.left(event.player.uniqueId)
            }
        }
        Bukkit.getPluginManager().registerEvents(listener, plugin)
        return SculkHandle.once { HandlerList.unregisterAll(listener) }
    }

    private companion object {
        const val SURVIVAL_REACH = 3.0
        const val CREATIVE_REACH = 5.0

        fun keyOf(world: World): WorldKey = WorldKey(world.key.asString())

        // Entity ids are per world from 26.2; older servers have one counter.
        val PER_WORLD_ID: MethodHandle? = find("nextEntityId", MethodType.methodType(Int::class.javaPrimitiveType, World::class.java))
        val GLOBAL_ID: MethodHandle by lazy {
            checkNotNull(find("nextEntityId", MethodType.methodType(Int::class.javaPrimitiveType))) {
                "This server has no UnsafeValues.nextEntityId."
            }
        }

        // UnsafeValues is deprecated as a whole, but nextEntityId has no supported replacement.
        @Suppress("DEPRECATION")
        fun find(name: String, type: MethodType): MethodHandle? = try {
            MethodHandles.publicLookup().findVirtual(org.bukkit.UnsafeValues::class.java, name, type)
        } catch (missing: NoSuchMethodException) {
            null
        }
    }
}
