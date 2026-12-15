package studio.sculk.packet

import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

/** One client-only entity; its state changes under its own lock, and every send happens inside it so viewers see changes in order. */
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
    private val lock = Any()

    // Each viewer with a token of this showing, which a click keeps: hidden and shown again is another one.
    // Changed under lock; read without it by clicks, so a connection never waits for a broadcast.
    private val shownTo = ConcurrentHashMap<UUID, Any>()
    private var at = position
    private var current = values
    private var closed = false

    @Volatile private var clickHandler: ((VirtualClick) -> Unit)? = null

    @Volatile private var checksReach = true
    private val pendingClicks = ConcurrentHashMap.newKeySet<Any>()

    override val position: EntityPosition get() = synchronized(lock) { at }
    override val values: EntityValues get() = synchronized(lock) { current }
    override val viewers: Set<UUID> get() = synchronized(lock) { shownTo.keys.toSet() }

    /** Stands for [viewer] seeing this entity from now until it is hidden, or null when they do not. */
    internal fun showing(viewer: UUID): Any? = shownTo[viewer]
    override val isClosed: Boolean get() = synchronized(lock) { closed }

    override fun show(viewer: UUID): Boolean = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        if (shownTo.putIfAbsent(viewer, Any()) != null) return false
        spawnFor(viewer)
        true
    }

    override fun hide(viewer: UUID): Boolean = synchronized(lock) {
        if (shownTo.remove(viewer) == null) return false
        destroyFor(viewer)
        true
    }

    override fun move(position: EntityPosition) = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        store.moved(this, at, position)
        at = position
        if (engine.source.teleports) {
            val teleport = TeleportEntity(entityId, position)
            shownTo.keys.forEach { engine.deliver(it, world, teleport) }
        } else {
            shownTo.keys.forEach(::spawnFor)
        }
    }

    override fun update(values: EntityValues) = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        EntityStore.checkFields(entityType, values)
        current = current.merge(values)
        val change = EntityMetadata(entityId, withWholeFlags(values))
        if (values.fields.isNotEmpty()) shownTo.keys.forEach { engine.deliver(it, world, change) }
    }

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
    internal fun clicked(viewer: UUID, showing: Any, packet: InteractEntity) {
        if (engine.repeatsLastUse(viewer, showing, packet)) return
        val handler = clickHandler ?: return
        if (!engine.admitsClick(viewer)) return
        if (!pendingClicks.add(showing)) return
        val click = VirtualClick(viewer, this, packet.action, packet.hand, packet.sneaking)
        val reach = checksReach
        engine.onViewer(viewer, release = { pendingClicks.remove(showing) }) {
            // While the click waited for the viewer's thread, the entity may have gone from them or they from its world.
            if (shownTo[viewer] !== showing || engine.source.world(viewer) != world) return@onViewer
            if (!reach || engine.reaches(viewer, world, position)) handler(click)
        }
    }

    internal fun resend(viewer: UUID) = synchronized(lock) {
        if (!closed && shownTo.containsKey(viewer)) spawnFor(viewer)
    }

    internal fun forget(viewer: UUID) = synchronized(lock) {
        shownTo.remove(viewer)?.let(pendingClicks::remove)
    }

    override fun close() {
        val viewers = synchronized(lock) {
            if (closed) return
            closed = true
            shownTo.keys.toList().also { shownTo.clear() }
        }
        viewers.forEach(::destroyFor)
        store.removed(this)
    }

    // Ids are per world from 26.2: in another world this id may be a real entity. A client drops this one on leaving its
    // world, and gets it back from chunkSent on returning.
    private fun destroyFor(viewer: UUID) = engine.deliver(viewer, world, DestroyEntities(listOf(entityId)))

    private fun spawnFor(viewer: UUID) {
        val spawn = SpawnEntity(entityId, uuid, entityType, at)
        if (current.fields.isEmpty()) {
            engine.deliver(viewer, world, spawn)
        } else {
            engine.deliver(viewer, world, spawn, EntityMetadata(entityId, current))
        }
    }

    override fun toString(): String = "VirtualEntity($entityId, $entityType, $world ${at.x} ${at.y} ${at.z})"
}
