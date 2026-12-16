package studio.sculk.npc.packets

import net.kyori.adventure.text.Component
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.npc.NpcClick
import studio.sculk.packet.Arm
import studio.sculk.packet.Billboard
import studio.sculk.packet.EntityEquipment
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityMetadata
import studio.sculk.packet.EntityPose
import studio.sculk.packet.EntityPosition
import studio.sculk.packet.EntityValues
import studio.sculk.packet.GuardFailure
import studio.sculk.packet.InteractEntity
import studio.sculk.packet.PacketHandle
import studio.sculk.packet.PacketItem
import studio.sculk.packet.PacketPriority
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.PlayerInfoAdd
import studio.sculk.packet.PlayerInfoRemove
import studio.sculk.packet.ProfileTextures
import studio.sculk.packet.RotateEntity
import studio.sculk.packet.RotateHead
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.packet.SkinParts
import studio.sculk.packet.VirtualEntity
import studio.sculk.packet.sendingAfter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.sqrt

/** What the engine needs from the server, so it runs over `FakePackets` in tests. */
internal interface NpcHost {
    /** The world [viewer] is in, or null when offline. Any thread. */
    fun world(viewer: UUID): WorldKey?

    /**
     * Renders [npc]'s name for [viewer] on the viewer's own thread and hands it to [then] there. When that will
     * never happen, as once they left, [never] runs instead, on any thread.
     */
    fun renderName(viewer: UUID, npc: UUID, never: () -> Unit = {}, then: (Component?) -> Unit)

    /** Runs [work] on [viewer]'s own thread: at once when the caller owns them, never when they left. */
    fun onViewer(viewer: UUID, work: () -> Unit)

    /** [viewer] clicked [npc]; called on the viewer's own thread. */
    fun click(viewer: UUID, npc: UUID, button: NpcClick.Button)
}

/** Head tracking for a drawn NPC, per viewer. */
internal data class Look(val range: Double, val everyTicks: Int)

/** An NPC as the engine draws it, with nothing of the server in it. */
internal data class NpcBody(
    val id: UUID,
    val world: WorldKey,
    val position: EntityPosition,
    val pose: EntityPose,
    val mainHand: Arm,
    val textures: ProfileTextures?,
    val equipment: Map<EntityEquipment.Slot, PacketItem>,
    val name: Component?,
    val description: Component?,
    val namesPerViewer: Boolean,
    val collidable: Boolean,
    val look: Look?,
)

/**
 * Player NPCs drawn per viewer, and per-viewer names on mannequins. Every piece of
 * per-viewer state lives here, in concurrent maps and under each NPC's own lock, outside any region:
 * a viewer's tick runs on that viewer's thread and only sends packets to them.
 */
internal class NpcEngine(private val packets: Packets, scope: SculkScope, private val range: Double, private val host: NpcHost) {
    private val entities = packets.entities(scope)
    private val drawn = ConcurrentHashMap<UUID, DrawnBody>()
    private val profileNames: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Lists, replaced whole: from 26.2 entity ids count per world, so an id may name a mannequin in each of two worlds.
    private val mannequins = ConcurrentHashMap<Int, List<MannequinNames>>()

    // Drawn NPCs by world and 64-block cell, and what each viewer is shown, so a viewer's tick reads only the NPCs near
    // them and their own, never every NPC on the server.
    private val cells = ConcurrentHashMap<Cell, MutableSet<DrawnBody>>()
    private val seen = ConcurrentHashMap<UUID, MutableSet<DrawnBody>>()

    // Of those, the ones whose head follows viewers: the only ones a tick between two checks has anything to do for.
    private val turning = ConcurrentHashMap<UUID, MutableSet<DrawnBody>>()
    private val due: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    @Volatile private var metadataGuard: PacketHandle? = null

    @Volatile private var closed = false

    val drawnCount: Int get() = drawn.size

    fun draw(body: NpcBody): DrawnBody {
        check(!closed) { "These packet NPCs are closed." }
        val values = EntityValues.of {
            set(EntityField.SKIN_PARTS, SkinParts.ALL)
            if (body.pose != EntityPose.STANDING) set(EntityField.POSE, body.pose)
            if (body.mainHand != Arm.RIGHT) set(EntityField.MAIN_HAND, body.mainHand)
        }
        val entity = entities.spawn(PLAYER, body.world, body.position, values)
        if (body.equipment.isNotEmpty()) entity.equip(body.equipment)
        val description = body.description?.let { text ->
            val at = body.position.copy(y = body.position.y + height(body.pose) + DESCRIPTION_LIFT)
            entities.spawn(
                TEXT_DISPLAY,
                body.world,
                at,
                EntityValues.of {
                    set(EntityField.TEXT, text)
                    set(EntityField.BILLBOARD, Billboard.CENTER)
                },
            )
        }
        val npc = DrawnBody(body, entity, description, uniqueProfileName(), "snpc-%08x".format(ThreadLocalRandom.current().nextInt()))
        entity.onClick { click ->
            val button = when {
                click.action == InteractEntity.Action.ATTACK -> NpcClick.Button.LEFT
                click.hand == InteractEntity.Hand.MAIN_HAND -> NpcClick.Button.RIGHT
                else -> return@onClick
            }
            host.click(click.viewer, body.id, button)
        }
        drawn[body.id] = npc
        cells.compute(Cell.of(body.world, body.position.x, body.position.z)) { _, here ->
            (here ?: ConcurrentHashMap.newKeySet()).also { it += npc }
        }
        refuseOnceClosed(npc::close)
        return npc
    }

    // Asked once a drawing is listed: whoever closes this from then on closes the drawing too.
    private fun refuseOnceClosed(undo: () -> Unit) {
        if (!closed) return
        undo()
        error("These packet NPCs are closed.")
    }

    // Eight colour codes print nothing, so the nametag shows only the team prefix, and no real player can have the name.
    private fun uniqueProfileName(): String {
        while (true) {
            val random = ThreadLocalRandom.current()
            val name = (1..PlayerInfoAdd.MAX_NAME / 2).joinToString("") { "§" + "0123456789abcdef"[random.nextInt(16)] }
            if (profileNames.add(name)) return name
        }
    }

    /**
     * [viewer]'s tick, on their own thread: turns heads every tick and, every [VIEW_EVERY] ticks or
     * when [recheck] asked, shows what came within range and hides what left it. [names] renders an
     * NPC's name for this viewer, on this thread.
     */
    fun tick(viewer: UUID, world: WorldKey, x: Double, y: Double, z: Double, tick: Long, names: (UUID) -> Component?) {
        if (tick % VIEW_EVERY != 0L && !due.remove(viewer)) {
            turningFor(viewer).forEach { it.look(viewer, x, y, z, tick) }
            return
        }
        val near = HashSet<DrawnBody>()
        seen[viewer]?.let(near::addAll)
        val reach = range + HYSTERESIS
        val (minX, maxX) = Cell.span(x, reach)
        val (minZ, maxZ) = Cell.span(z, reach)
        for (cellX in minX..maxX) {
            for (cellZ in minZ..maxZ) cells[Cell(world, cellX, cellZ)]?.let(near::addAll)
        }
        for (npc in near) npc.tick(viewer, world, x, y, z, tick, names)
    }

    /** Decides what [viewer] sees at their next tick rather than at the next check: after a teleport or a world change. */
    fun recheck(viewer: UUID) {
        due += viewer
    }

    /** The NPCs [viewer] is shown whose heads follow them. */
    internal fun turningFor(viewer: UUID): Set<DrawnBody> = turning[viewer].orEmpty()

    /** Draws everything again for [viewer] at their next tick, after a respawn that replaced what their client had. */
    fun resync(viewer: UUID) {
        seen[viewer]?.toList()?.forEach { it.hide(viewer) }
        forgetNames(viewer) { true }
        recheck(viewer)
    }

    /** [viewer] left [world], and their client dropped its mannequins: one they come back to is named anew. */
    fun leftWorld(viewer: UUID, world: WorldKey) {
        forgetNames(viewer) { it.world == world }
        recheck(viewer)
    }

    private fun forgetNames(viewer: UUID, which: (MannequinNames) -> Boolean) {
        mannequins.values.forEach { named -> named.forEach { if (which(it)) it.forget(viewer) } }
    }

    /** [viewer] left; their client forgot everything. */
    fun left(viewer: UUID) {
        seen.remove(viewer)?.forEach { it.forget(viewer) }
        turning.remove(viewer)
        due.remove(viewer)
        forgetNames(viewer) { true }
    }

    private fun shownTo(viewer: UUID, npc: DrawnBody) {
        seen.compute(viewer) { _, here -> (here ?: ConcurrentHashMap.newKeySet()).also { it += npc } }
        if (npc.body.look != null) turning.compute(viewer) { _, here -> (here ?: ConcurrentHashMap.newKeySet()).also { it += npc } }
    }

    private fun hiddenFrom(viewer: UUID, npc: DrawnBody) {
        seen.computeIfPresent(viewer) { _, here -> here.also { it -= npc }.ifEmpty { null } }
        turning.computeIfPresent(viewer) { _, here -> here.also { it -= npc }.ifEmpty { null } }
    }

    fun nameMannequin(id: UUID, entityId: Int, world: WorldKey, shared: Component?): MannequinNames {
        check(!closed) { "These packet NPCs are closed." }
        ensureGuard()
        val names = MannequinNames(id, entityId, world, shared)
        mannequins.compute(entityId) { _, others -> others.orEmpty() + names }
        refuseOnceClosed(names::close)
        return names
    }

    // Highest, so a per-viewer name has the last word over other plugins' rewrites.
    private fun ensureGuard() {
        if (metadataGuard != null) return
        synchronized(this) {
            if (metadataGuard != null) return
            val named = { _: UUID, entityId: Int -> mannequins.containsKey(entityId) }
            metadataGuard = packets.guardEntities(PacketType.ENTITY_METADATA, named, PacketPriority.HIGHEST, GuardFailure.PASS) { event ->
                if (!event.packet.values.has(EntityField.CUSTOM_NAME)) return@guardEntities
                val world = host.world(event.viewer) ?: return@guardEntities
                val names = mannequins[event.packet.entityId]?.firstOrNull { it.world == world } ?: return@guardEntities
                event.packet =
                    EntityMetadata(event.packet.entityId, event.packet.values.with(EntityField.CUSTOM_NAME, names.nameFor(event.viewer)))
            }
        }
    }

    fun close() {
        closed = true
        drawn.values.toList().forEach(DrawnBody::close)
        mannequins.values.flatten().forEach(MannequinNames::close)
        metadataGuard?.close()
    }

    /** One drawn NPC: a player entity per viewer, its player-list entry and its nametag team. */
    inner class DrawnBody(
        val body: NpcBody,
        private val entity: VirtualEntity,
        private val description: VirtualEntity?,
        val profileName: String,
        val teamName: String,
    ) {
        private val lock = Any()

        // Viewer to the name they were shown; present while the viewer's client has the entity, entry and team.
        private val shown = HashMap<UUID, Named>()

        // The viewers the head follows, and how each was last looked at.
        private val following = HashMap<UUID, Turned>()
        private var textures = body.textures
        private var ended = false

        val entityId: Int get() = entity.entityId
        val uuid: UUID get() = entity.uuid
        val viewers: Set<UUID> get() = synchronized(lock) { shown.keys.toSet() }

        internal fun tick(viewer: UUID, world: WorldKey, x: Double, y: Double, z: Double, tick: Long, render: (UUID) -> Component?) {
            val at = body.position
            val distance = if (world == body.world) distanceSquared(at, x, y, z) else Double.MAX_VALUE
            val visible = synchronized(lock) { viewer in shown }
            when {
                !visible && distance <= range * range -> show(viewer, render(body.id))
                visible && distance > (range + HYSTERESIS) * (range + HYSTERESIS) -> hide(viewer)
                visible -> look(viewer, x, y, z, tick)
            }
        }

        private fun show(viewer: UUID, name: Component?): Unit = sendingAfter(lock) {
            if (ended || viewer in shown) return@sendingAfter
            shown[viewer] = Named(name)
            shownTo(viewer, this)
            packets.send(viewer, PlayerInfoAdd(entity.uuid, profileName, textures, listed = false), silently = true)
            packets.send(viewer, team(ScoreboardTeam.Action.CREATE, name), silently = true)
            entity.show(viewer)
            description?.show(viewer)
        }

        internal fun hide(viewer: UUID): Unit = sendingAfter(lock) {
            if (shown.remove(viewer) == null) return@sendingAfter
            hiddenFrom(viewer, this)
            following.remove(viewer)
            description?.hide(viewer)
            entity.hide(viewer)
            packets.send(viewer, PlayerInfoRemove(listOf(entity.uuid)), silently = true)
            packets.send(viewer, ScoreboardTeam(teamName, ScoreboardTeam.Action.REMOVE), silently = true)
        }

        private fun team(action: ScoreboardTeam.Action, name: Component?) = ScoreboardTeam(
            teamName,
            action,
            prefix = name ?: Component.empty(),
            entries = if (action == ScoreboardTeam.Action.CREATE) listOf(profileName) else emptyList(),
            nameTagVisible = name != null,
            collides = body.collidable,
        )

        internal fun look(viewer: UUID, x: Double, y: Double, z: Double, tick: Long) {
            val look = body.look ?: return
            if (tick % look.everyTicks != 0L) return
            val at = body.position
            val eyeY = at.y + eyeHeight(body.pose)
            val (yaw, pitch) = synchronized(lock) {
                if (viewer !in shown) return
                if (distanceSquared(at.copy(y = eyeY), x, y, z) <= look.range * look.range) {
                    val facing = facing(at.x, eyeY, at.z, x, y, z)
                    val turned = Turned(step(facing.first), step(facing.second), tick)
                    if (following[viewer]?.covers(turned) == true) return
                    following[viewer] = turned
                    facing
                } else if (following.remove(viewer) != null) {
                    at.yaw to at.pitch
                } else {
                    return
                }
            }
            turn(viewer, yaw, pitch)
        }

        private fun turn(viewer: UUID, yaw: Float, pitch: Float) {
            packets.send(viewer, RotateHead(entity.entityId, yaw), silently = true)
            packets.send(viewer, RotateEntity(entity.entityId, yaw, pitch), silently = true)
        }

        /** Shows [name] to [viewer] from now, if they see this NPC. */
        fun rename(viewer: UUID, name: Component?): Unit = sendingAfter(lock) {
            if (ended || viewer !in shown) return@sendingAfter
            shown[viewer] = Named(name)
            packets.send(viewer, team(ScoreboardTeam.Action.UPDATE, name), silently = true)
        }

        /** Asks the host for every current viewer's name again. */
        fun refreshNames() {
            viewers.forEach { viewer -> host.renderName(viewer, body.id) { name -> rename(viewer, name) } }
        }

        /** Shows [skin] from now: a client reads a skin only when the entry is added, so each viewer gets the NPC again. */
        fun reskin(skin: ProfileTextures) {
            val watching = synchronized(lock) {
                if (ended) return
                textures = skin
                shown.keys.toList()
            }
            watching.forEach { viewer -> host.onViewer(viewer) { redraw(viewer) } }
        }

        // On the viewer's thread, so they stay in the world they are in. From another one the entity's id may be a real
        // entity's, which must not get this NPC's equipment; the NPC is drawn again when they are back near it.
        private fun redraw(viewer: UUID): Unit = sendingAfter(lock) {
            val named = shown[viewer] ?: return@sendingAfter
            hide(viewer)
            if (host.world(viewer) == body.world) show(viewer, named.name)
        }

        internal fun forget(viewer: UUID) {
            synchronized(lock) {
                if (shown.remove(viewer) != null) hiddenFrom(viewer, this)
                following.remove(viewer)
            }
        }

        fun close() {
            val ends = sendingAfter(lock) {
                shown.keys.toList().forEach(::hide)
                !ended.also { ended = true }
            }
            if (!ends) return
            entity.close()
            description?.close()
            drawn.remove(body.id, this)
            cells.computeIfPresent(Cell.of(body.world, body.position.x, body.position.z)) { _, here ->
                here.also { it -= this }.ifEmpty { null }
            }
            profileNames.remove(profileName)
        }
    }

    /** The per-viewer names of one mannequin, read by the metadata guard on network threads. */
    inner class MannequinNames(private val id: UUID, private val entityId: Int, val world: WorldKey, private val shared: Component?) {
        private val names = ConcurrentHashMap<UUID, Named>()

        // Viewers whose name renders: one asked for before they left answers nobody after.
        private val pending = ConcurrentHashMap<UUID, Render>()

        @Volatile private var ended = false

        /** The name the guard writes for [viewer]: theirs once rendered, until then the shared one while theirs renders. */
        internal fun nameFor(viewer: UUID): Component {
            names[viewer]?.let { return it.name ?: Component.empty() }
            val render = Render(Thread.currentThread())
            if (pending.putIfAbsent(viewer, render) == null) {
                try {
                    host.renderName(viewer, id, never = { pending.remove(viewer, render) }) { name ->
                        if (pending.remove(viewer, render)) named(viewer, name, announce = render.asker !== Thread.currentThread())
                    }
                } finally {
                    render.asker = null
                }
            }
            // A guard called on the viewer's own thread, as ProtocolLib may on Paper, renders at once: this packet carries it.
            return names[viewer]?.let { it.name ?: Component.empty() } ?: shared ?: Component.empty()
        }

        /** Keeps [name] for [viewer], and sends it in a packet of its own when [announce]d. */
        private fun named(viewer: UUID, name: Component?, announce: Boolean) {
            if (ended) return
            // Gone to another world, where this id may be any entity; the name renders again when they are back.
            if (host.world(viewer) != world) {
                names.remove(viewer)
                return
            }
            names[viewer] = Named(name)
            if (!announce) return
            val values = EntityValues.of {
                set(EntityField.CUSTOM_NAME, name ?: Component.empty())
                set(EntityField.CUSTOM_NAME_VISIBLE, true)
            }
            packets.send(viewer, EntityMetadata(entityId, values), silently = true)
        }

        fun refreshNames() {
            names.keys.toList().forEach { viewer -> host.renderName(viewer, id) { name -> named(viewer, name, announce = true) } }
        }

        internal fun forget(viewer: UUID) {
            names.remove(viewer)
            pending.remove(viewer)
        }

        fun close() {
            ended = true
            mannequins.computeIfPresent(entityId) { _, named -> (named - this).ifEmpty { null } }
        }
    }

    /** One render of a mannequin's name; [asker] is the thread whose packet asked for it, while it still asks. */
    private class Render(@Volatile var asker: Thread?)

    /** A square of 64 blocks a side of one world. */
    private data class Cell(val world: WorldKey, val x: Int, val z: Int) {
        companion object {
            fun of(world: WorldKey, x: Double, z: Double) = Cell(world, index(x), index(z))

            /** The cells a coordinate [at] reaches within [reach] blocks, lowest and highest. */
            fun span(at: Double, reach: Double): Pair<Int, Int> = index(at - reach) to index(at + reach)

            private fun index(at: Double): Int = Math.floorDiv(floor(at).toInt(), SIZE)

            private const val SIZE = 64
        }
    }

    /** How a viewer was looked at, in the steps a packet can tell apart, and the [tick] they were sent it. */
    private class Turned(val yaw: Int, val pitch: Int, val tick: Long) {
        /** Whether [next] looks the same to the client and this was sent recently enough to stand for it. */
        fun covers(next: Turned): Boolean = yaw == next.yaw && pitch == next.pitch && next.tick - tick in 0 until TURN_AGAIN
    }

    /** A rendered name, null for none; boxed so a map can hold "rendered as nothing". */
    class Named(val name: Component?)

    companion object {
        const val PLAYER = "minecraft:player"
        const val TEXT_DISPLAY = "minecraft:text_display"

        /** Blocks beyond the range before a viewer loses an NPC, so one standing at the edge does not flicker. */
        const val HYSTERESIS = 4.0

        /** Ticks between a viewer's checks of what is in range; heads still turn every tick. */
        const val VIEW_EVERY = 5L

        /** Ticks after which an unchanged look is sent again: a chunk sent anew brings the NPC back facing as it was placed. */
        const val TURN_AGAIN = 40L

        // A packet holds an angle as one of 256 steps of a turn.
        private fun step(degrees: Float): Int = (degrees * 256f / 360f).toInt()

        // A text display's text grows upwards from it; this puts the line just under a player's nametag.
        private const val DESCRIPTION_LIFT = 0.2

        fun height(pose: EntityPose): Double = when (pose) {
            EntityPose.STANDING -> 1.8
            EntityPose.CROUCHING -> 1.5
            EntityPose.SWIMMING, EntityPose.FALL_FLYING -> 0.6
            EntityPose.SLEEPING -> 0.2
        }

        fun eyeHeight(pose: EntityPose): Double = when (pose) {
            EntityPose.STANDING -> 1.62
            EntityPose.CROUCHING -> 1.27
            EntityPose.SWIMMING, EntityPose.FALL_FLYING -> 0.4
            EntityPose.SLEEPING -> 0.2
        }

        private fun distanceSquared(at: EntityPosition, x: Double, y: Double, z: Double): Double {
            val dx = at.x - x
            val dy = at.y - y
            val dz = at.z - z
            return dx * dx + dy * dy + dz * dz
        }

        /** Minecraft's yaw and pitch, in degrees, for looking from one point at another. */
        fun facing(fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): Pair<Float, Float> {
            val dx = toX - fromX
            val dy = toY - fromY
            val dz = toZ - fromZ
            val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            val pitch = Math.toDegrees(-atan2(dy, sqrt(dx * dx + dz * dz))).toFloat()
            return yaw to pitch
        }
    }
}
