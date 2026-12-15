package studio.sculk.packet

import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** The [VirtualEntities] of one scope. */
internal class EntityStore(private val engine: PacketEngine, private val owner: SculkScope) : VirtualEntities {
    private val entities = ConcurrentHashMap<Pair<WorldKey, Int>, VirtualEntityImpl>()

    // By chunk, so a chunk send, which comes for every chunk every player loads, reads only its own entities.
    private val byChunk = ConcurrentHashMap<ChunkAt, MutableSet<VirtualEntityImpl>>()

    // Publishing an entity and closing exclude each other, so close never misses one; nothing is sent under it.
    private val lifecycle = Any()

    // Written under lifecycle.
    private var closed = false

    internal val isClosed: Boolean get() = synchronized(lifecycle) { closed }

    override val all: Collection<VirtualEntity> get() = entities.values.toList()

    override fun spawn(
        entityType: String,
        world: WorldKey,
        position: EntityPosition,
        values: EntityValues,
        viewers: Collection<UUID>,
    ): VirtualEntity {
        synchronized(lifecycle) { checkOpen() }
        checkFields(entityType, values)
        val entity =
            VirtualEntityImpl(engine, this, engine.source.nextEntityId(world), UUID.randomUUID(), entityType, world, position, values)
        synchronized(lifecycle) {
            checkOpen()
            index(entity, position)
            engine.claim(entity)
            // Last: whoever finds it here may close it at once, which must find the two above to undo.
            entities[entity.world to entity.entityId] = entity
        }
        viewers.forEach(entity::show)
        return entity
    }

    private fun checkOpen() = check(!closed) { "The virtual entities of '${owner.name}' are closed; the entity would never be removed." }

    override fun byId(entityId: Int): VirtualEntity? = entities.values.firstOrNull { it.entityId == entityId }

    override fun byId(world: WorldKey, entityId: Int): VirtualEntity? = entities[world to entityId]

    internal fun removed(entity: VirtualEntityImpl) {
        entities.remove(entity.world to entity.entityId, entity)
        unindex(entity, entity.position)
        engine.release(entity)
    }

    /** [entity] moved from [from] to [to]; called under the entity's lock. */
    internal fun moved(entity: VirtualEntityImpl, from: EntityPosition, to: EntityPosition) {
        if (from.chunkX == to.chunkX && from.chunkZ == to.chunkZ) return
        index(entity, to)
        unindex(entity, from)
    }

    private fun index(entity: VirtualEntityImpl, at: EntityPosition) {
        byChunk.compute(ChunkAt(entity.world, at.chunkX, at.chunkZ)) { _, here ->
            (here ?: ConcurrentHashMap.newKeySet()).also { it += entity }
        }
    }

    private fun unindex(entity: VirtualEntityImpl, at: EntityPosition) {
        byChunk.computeIfPresent(ChunkAt(entity.world, at.chunkX, at.chunkZ)) { _, here -> here.also { it -= entity }.ifEmpty { null } }
    }

    fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        val here = byChunk[ChunkAt(world, chunkX, chunkZ)] ?: return
        for (entity in here) {
            // The index may lag a move by an instant; the entity's own position decides.
            val at = entity.position
            if (at.chunkX == chunkX && at.chunkZ == chunkZ) entity.resend(viewer)
        }
    }

    private data class ChunkAt(val world: WorldKey, val chunkX: Int, val chunkZ: Int)

    fun left(viewer: UUID) {
        entities.values.forEach { it.forget(viewer) }
    }

    override fun close() {
        val open = synchronized(lifecycle) {
            if (closed) return
            closed = true
            entities.values.toList()
        }
        open.forEach(VirtualEntityImpl::close)
        engine.forget(this, owner)
    }

    companion object {
        private val DISPLAYS = setOf("minecraft:text_display", "minecraft:item_display", "minecraft:block_display")

        fun checkFields(entityType: String, values: EntityValues) {
            if (values.has(EntityField.BILLBOARD)) {
                require(entityType in DISPLAYS) { "Only display entities have a billboard, not $entityType." }
            }
            if (values.has(EntityField.TEXT)) {
                require(entityType == "minecraft:text_display") {
                    "Only text displays have text, not $entityType."
                }
            }
            if (values.has(EntityField.SKIN_PARTS) || values.has(EntityField.MAIN_HAND)) {
                require(entityType in PLAYER_SHAPED) { "Only players and mannequins have skin parts and a main hand, not $entityType." }
            }
        }

        private val PLAYER_SHAPED = setOf("minecraft:player", "minecraft:mannequin")
    }
}

/**
 * One client-only entity. Its state changes under its own lock, and each change takes its place in its viewers'
 * order there, so they see changes in order; what it sends goes out once the lock is released.
 */
internal class VirtualEntityImpl(
    private val engine: PacketEngine,
    private val store: EntityStore,
    override val entityId: Int,
    override val uuid: UUID,
    override val entityType: String,
    override val world: WorldKey,
    position: EntityPosition,
    values: EntityValues,
) : VirtualEntity {
    /** One viewer seeing this entity, from being shown it until it is hidden or they leave: shown again is another one. */
    internal class Showing {
        // Guarded by the entity's lock.
        var spawn: Deliveries.Delivery? = null

        // Whether a click of this showing waits for the viewer's thread, and their last use of the entity; a connection's own.
        val clicking = AtomicBoolean()

        @Volatile private var lastUse: LastUse? = null

        /**
         * Whether [use] at [now] is the second half of one vanilla right click: the client sends INTERACT_AT and
         * then INTERACT for the same entity and hand in one tick. Attacks are never merged.
         */
        fun repeats(use: InteractEntity, now: Long): Boolean {
            if (use.action == InteractEntity.Action.ATTACK) return false
            val previous = lastUse
            lastUse = LastUse(use.action, use.hand, now)
            return previous != null &&
                previous.hand == use.hand &&
                previous.action != use.action &&
                now - previous.nanos <= SAME_CLICK_NANOS
        }

        private class LastUse(val action: InteractEntity.Action, val hand: InteractEntity.Hand?, val nanos: Long)
    }

    private val lock = Any()

    // Changed under lock; read without it by clicks, so a connection never waits for a broadcast.
    private val shownTo = ConcurrentHashMap<UUID, Showing>()
    private var at = position
    private var current = values
    private var equipment: Map<EntityEquipment.Slot, PacketItem> = emptyMap()
    private var closed = false

    @Volatile private var clickHandler: ((VirtualClick) -> Unit)? = null

    @Volatile private var checksReach = true

    override val position: EntityPosition get() = synchronized(lock) { at }
    override val values: EntityValues get() = synchronized(lock) { current }
    override val viewers: Set<UUID> get() = synchronized(lock) { shownTo.keys.toSet() }

    /** What stands for [viewer] seeing this entity, or null when they do not. */
    internal fun showing(viewer: UUID): Showing? = shownTo[viewer]
    override val isClosed: Boolean get() = synchronized(lock) { closed }

    override fun show(viewer: UUID): Boolean = sendingAfter(lock) {
        checkOpen()
        val showing = Showing()
        val isNew = shownTo.putIfAbsent(viewer, showing) == null
        if (isNew) spawnFor(viewer, showing)
        isNew
    }

    override fun hide(viewer: UUID): Boolean = sendingAfter(lock) {
        val wasShown = shownTo.remove(viewer) != null
        if (wasShown) destroyFor(viewer)
        wasShown
    }

    override fun move(position: EntityPosition) = sendingAfter(lock) {
        checkOpen()
        store.moved(this, at, position)
        at = position
        if (engine.source.teleports) {
            val teleport = TeleportEntity(entityId, position)
            shownTo.keys.forEach { engine.deliver(it, world, teleport) }
        } else {
            shownTo.forEach(::spawnFor)
        }
    }

    override fun update(values: EntityValues) = sendingAfter(lock) {
        checkOpen()
        EntityStore.checkFields(entityType, values)
        current = current.merge(values)
        val change = EntityMetadata(entityId, withWholeFlags(values))
        if (values.fields.isNotEmpty()) shownTo.keys.forEach { engine.deliver(it, world, change) }
    }

    override fun equip(items: Map<EntityEquipment.Slot, PacketItem>) = sendingAfter(lock) {
        checkOpen()
        val change = EntityEquipment(entityId, items.toMap())
        equipment = equipment + change.items
        shownTo.keys.forEach { engine.deliver(it, world, change) }
    }

    private fun checkOpen() = check(!closed) { "Virtual entity $entityId is closed." }

    // The flags share one byte on the wire, where a flag left out is cleared: one that changes takes the others along.
    private fun withWholeFlags(values: EntityValues): EntityValues {
        if (EntityField.FLAGS.none(values::has)) return values
        return EntityField.FLAGS.filter(current::has).fold(values) { all, flag -> all.with(flag, current.value(flag)) }
    }

    override fun onClick(checkReach: Boolean, handler: (VirtualClick) -> Unit) {
        checksReach = checkReach
        clickHandler = handler
    }

    // On the connection's thread: the budget and the pending mark are taken before anything is scheduled,
    // so a flood of clicks costs one task per viewer and entity at most.
    internal fun clicked(viewer: UUID, showing: Showing, packet: InteractEntity) {
        if (showing.repeats(packet, engine.nanos())) return
        val handler = clickHandler ?: return
        val admitted = engine.admitsClick(viewer)
        // A quit ends every showing before it forgets the viewer's budget: one taken since would stay for good.
        if (shownTo[viewer] !== showing) return engine.forgetClicks(viewer)
        if (!admitted || !showing.clicking.compareAndSet(false, true)) return
        val click = VirtualClick(viewer, this, packet.action, packet.hand, packet.sneaking)
        val reach = checksReach
        engine.onViewer(viewer, release = { showing.clicking.set(false) }) {
            // While the click waited for the viewer's thread, the entity may have gone from them or they from its world.
            if (shownTo[viewer] !== showing || engine.source.world(viewer) != world) return@onViewer
            if (!reach || engine.reaches(viewer, world, position)) handler(click)
        }
    }

    /** Spawns it again behind a chunk [viewer] was just sent, unless their spawn still waits and so follows the chunk itself. */
    internal fun resend(viewer: UUID) = sendingAfter(lock) {
        val showing = shownTo[viewer]
        if (!closed && showing != null && !engine.waits(showing.spawn)) spawnFor(viewer, showing)
    }

    internal fun forget(viewer: UUID) {
        synchronized(lock) { shownTo.remove(viewer) }
    }

    override fun close() {
        val ends = sendingAfter(lock) {
            val ends = !closed
            closed = true
            shownTo.keys.forEach(::destroyFor)
            shownTo.clear()
            ends
        }
        if (ends) store.removed(this)
    }

    // Ids are per world from 26.2: in another world this id may be a real entity. A client drops this one on leaving its
    // world, and gets it back from chunkSent on returning.
    private fun destroyFor(viewer: UUID) {
        engine.deliver(viewer, world, DestroyEntities(listOf(entityId)))
    }

    private fun spawnFor(viewer: UUID, showing: Showing) {
        val packets = ArrayList<ClientboundPacket>(WHOLE)
        packets += SpawnEntity(entityId, uuid, entityType, at)
        if (current.fields.isNotEmpty()) packets += EntityMetadata(entityId, current)
        if (equipment.isNotEmpty()) packets += EntityEquipment(entityId, equipment)
        showing.spawn = engine.deliver(viewer, world, packets)
    }

    override fun toString(): String = "VirtualEntity($entityId, $entityType, $world ${at.x} ${at.y} ${at.z})"

    private companion object {
        // A spawn, its metadata and its equipment.
        const val WHOLE = 3

        // One tick: both halves of one click are sent together, and a second click comes far later.
        const val SAME_CLICK_NANOS: Long = 50_000_000
    }
}
