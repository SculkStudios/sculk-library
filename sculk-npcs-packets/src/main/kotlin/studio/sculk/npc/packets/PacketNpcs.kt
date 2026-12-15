package studio.sculk.npc.packets

import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.inventory.MainHand
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.npc.DrawnNpc
import studio.sculk.npc.NpcClick
import studio.sculk.npc.NpcDrawing
import studio.sculk.npc.NpcDrawings
import studio.sculk.npc.NpcPose
import studio.sculk.npc.NpcSlot
import studio.sculk.packet.Arm
import studio.sculk.packet.EntityEquipment
import studio.sculk.packet.EntityPose
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.PacketItem
import studio.sculk.packet.Packets
import studio.sculk.packet.ProfileTextures
import studio.sculk.packet.packets
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * NPCs drawn with packets, for `Npcs`. Hand it to `Npcs(runtime, text, drawings)`:
 *
 * - where Paper has no mannequins (Minecraft 1.21.4 to 1.21.8), or everywhere with
 *   [replacesMannequins], each NPC is a player entity that exists only on clients: a player-list
 *   entry kept out of the tab list carries its skin, a team of its own carries its name, and it
 *   is sent to each player within [range] blocks and taken away when they leave it;
 * - on mannequins, each viewer's metadata gets the name `NpcSpec.nameFor` renders for them.
 *
 * Every player's view is decided on that player's own thread, from their own position, so on
 * Folia and Canvas nothing reaches into another region; the per-viewer state is kept here,
 * outside every region. Clicks arrive through the packet backend and run on the clicking player's
 * thread; heads turn towards each viewer separately.
 *
 * Thread-safe. Everything it draws is removed from every client when [scope] closes.
 */
@SculkExperimental
public class PacketNpcs(
    private val runtime: PaperRuntime,
    packets: Packets,
    scope: SculkScope = runtime.scope,
    override val replacesMannequins: Boolean = false,
    /** How near, in blocks, a player must come to be sent a drawn NPC. */
    public val range: Double = DEFAULT_RANGE,
) : NpcDrawings {
    private val npcs = ConcurrentHashMap<UUID, DrawnNpc>()
    private val ticking = ConcurrentHashMap<UUID, SculkHandle>()
    private val engine: NpcEngine
    private val listener = Viewers()

    @Volatile private var closed = false

    private val executor: SculkExecutor get() = runtime.scope.execution.executor

    init {
        require(range in MIN_RANGE..MAX_RANGE) { "range must be $MIN_RANGE to $MAX_RANGE blocks, was $range" }
        engine = NpcEngine(packets, scope, range, Host())
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        scope.resources.onClose(::close)
        Bukkit.getOnlinePlayers().forEach(::startTicking)
    }

    override fun draw(npc: DrawnNpc): NpcDrawing {
        val location = npc.location
        val world = requireNotNull(location.world) { "A drawn NPC needs a location with a world: $location" }
        val spec = npc.spec
        val body = NpcBody(
            id = npc.id,
            world = WorldKey(world.key.asString()),
            position = EntityPosition(location.x, location.y, location.z, location.yaw, location.pitch),
            pose = spec.pose.packet(),
            mainHand = if (spec.mainHand == MainHand.LEFT) Arm.LEFT else Arm.RIGHT,
            textures = npc.skinValue?.let { ProfileTextures(it, npc.skinSignature) },
            equipment = npc.equipment.entries.associate { (slot, item) -> slot.packet() to PacketItem(item) },
            name = npc.name,
            description = npc.description,
            namesPerViewer = npc.namesPerViewer,
            collidable = spec.collidable,
            look = spec.lookAt?.let { Look(it.range, it.everyTicks) },
        )
        val drawn = listed(npc) { engine.draw(body) }
        return object : NpcDrawing {
            override fun skin(value: String, signature: String?) = drawn.reskin(ProfileTextures(value, signature))

            override fun refreshNames() = drawn.refreshNames()

            override fun close() {
                drawn.close()
                npcs.remove(npc.id, npc)
            }
        }
    }

    override fun nameMannequin(npc: DrawnNpc, entity: LivingEntity): NpcDrawing {
        val names = listed(npc) { engine.nameMannequin(npc.id, entity.entityId, WorldKey(entity.world.key.asString()), npc.name) }
        return object : NpcDrawing {
            // The mannequin carries its own skin; this drawing only names it.
            override fun skin(value: String, signature: String?) {}

            override fun refreshNames() = names.refreshNames()

            override fun close() {
                names.close()
                npcs.remove(npc.id, npc)
            }
        }
    }

    // Listed before it is drawn, since a viewer may ask for its name at once; a drawing that fails is never closed.
    private inline fun <T> listed(npc: DrawnNpc, draw: () -> T): T {
        npcs[npc.id] = npc
        try {
            return draw()
        } catch (failure: RuntimeException) {
            npcs.remove(npc.id, npc)
            throw failure
        }
    }

    // Each player's view is ticked on their own thread; a retired task (the player left or was removed) ends quietly.
    private fun startTicking(player: Player) {
        if (closed) return
        val viewer = player.uniqueId
        var tick = 0L
        val work = object : SculkExecutor.Work {
            override fun run() {
                val eye = player.eyeLocation
                val world = eye.world ?: return
                engine.tick(viewer, WorldKey(world.key.asString()), eye.x, eye.y, eye.z, tick, { id -> npcs[id]?.nameFor(player) })
                tick += PERIOD
            }

            override fun retired() {
                ticking.remove(viewer)
            }
        }
        val handle = try {
            executor.scheduleRepeating(ExecutionContext.Entity(player.ref), PERIOD, PERIOD, work)
        } catch (_: IllegalStateException) {
            return
        }
        ticking.put(viewer, handle)?.close()
    }

    private fun close() {
        if (closed) return
        closed = true
        HandlerList.unregisterAll(listener)
        ticking.values.forEach(SculkHandle::close)
        ticking.clear()
        engine.close()
    }

    private inner class Host : NpcHost {
        override fun world(viewer: UUID): WorldKey? = Bukkit.getPlayer(viewer)?.world?.let { WorldKey(it.key.asString()) }

        override fun renderName(viewer: UUID, npc: UUID, never: () -> Unit, then: (Component?) -> Unit) {
            val player = Bukkit.getPlayer(viewer)
            val drawn = npcs[npc]
            if (player == null || drawn == null) never() else onPlayer(player, never) { then(drawn.nameFor(player)) }
        }

        override fun onViewer(viewer: UUID, work: () -> Unit) {
            Bukkit.getPlayer(viewer)?.let { onPlayer(it, {}, work) }
        }

        private fun onPlayer(player: Player, never: () -> Unit, work: () -> Unit) {
            val context = ExecutionContext.Entity(player.ref)
            if (executor.owns(context)) {
                work()
                return
            }
            try {
                executor.schedule(
                    context,
                    0,
                    object : SculkExecutor.Work {
                        override fun run() = work()

                        override fun retired() = never()
                    },
                )
            } catch (_: IllegalStateException) {
                // Shutting down: nothing more is shown.
                never()
            }
        }

        override fun click(viewer: UUID, npc: UUID, button: NpcClick.Button) {
            val player = Bukkit.getPlayer(viewer) ?: return
            npcs[npc]?.click(player, button)
        }
    }

    private inner class Viewers : Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        fun onJoin(event: PlayerJoinEvent) {
            startTicking(event.player)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            val viewer = event.player.uniqueId
            ticking.remove(viewer)?.close()
            engine.left(viewer)
        }

        // Range is checked every few ticks; a jump is checked at the next one, so nothing pops in late.
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onTeleport(event: PlayerTeleportEvent) {
            engine.recheck(event.player.uniqueId)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onWorldChange(event: PlayerChangedWorldEvent) {
            engine.recheck(event.player.uniqueId)
        }

        // A respawn gives the client a new level and its chunks again; everything is drawn afresh.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onRespawn(event: PlayerRespawnEvent) {
            engine.resync(event.player.uniqueId)
            if (!ticking.containsKey(event.player.uniqueId)) startTicking(event.player)
        }
    }

    @SculkExperimental
    public companion object {
        /** Paper's default tracking range for players. */
        public const val DEFAULT_RANGE: Double = 48.0
        public const val MIN_RANGE: Double = 8.0
        public const val MAX_RANGE: Double = 128.0

        // Ticks between a player's ticks, which turn heads; look-at runs on multiples of it, range checks less often.
        private const val PERIOD = 1
    }
}

private fun NpcPose.packet(): EntityPose = when (this) {
    NpcPose.STANDING -> EntityPose.STANDING
    NpcPose.SNEAKING -> EntityPose.CROUCHING
    NpcPose.SWIMMING -> EntityPose.SWIMMING
    NpcPose.GLIDING -> EntityPose.FALL_FLYING
    NpcPose.SLEEPING -> EntityPose.SLEEPING
}

private fun NpcSlot.packet(): EntityEquipment.Slot = when (this) {
    NpcSlot.MAIN_HAND -> EntityEquipment.Slot.MAIN_HAND
    NpcSlot.OFF_HAND -> EntityEquipment.Slot.OFF_HAND
    NpcSlot.HEAD -> EntityEquipment.Slot.HEAD
    NpcSlot.CHEST -> EntityEquipment.Slot.CHEST
    NpcSlot.LEGS -> EntityEquipment.Slot.LEGS
    NpcSlot.FEET -> EntityEquipment.Slot.FEET
}

/**
 * Packet NPCs over the runtime's one [Packets] engine, ending with [runtime]. Without
 * one, an [UnsupportedCapability][SculkFailure.UnsupportedCapability] that says what to install.
 */
@SculkExperimental
public fun packetNpcs(
    runtime: PaperRuntime,
    replacesMannequins: Boolean = false,
    range: Double = PacketNpcs.DEFAULT_RANGE,
): SculkResult<PacketNpcs> = when (val found = packets(runtime)) {
    is SculkResult.Success -> SculkResult.success(PacketNpcs(runtime, found.value, runtime.scope, replacesMannequins, range))

    is SculkFailure -> SculkFailure.UnsupportedCapability(
        "Packet NPCs and per-viewer NPC names",
        "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
        hint = "Install PacketEvents and add sculk-packets-packetevents (or ProtocolLib with sculk-packets-protocollib); " +
            "mannequins need no backend from Minecraft 1.21.9.",
    )
}
