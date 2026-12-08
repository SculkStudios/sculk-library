package studio.sculk.packet

import studio.sculk.execution.WorldKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The [VirtualEntities] of one scope. */
internal class EntityStore(private val engine: PacketEngine, private val name: String) : VirtualEntities {
    private val entities = ConcurrentHashMap<Pair<WorldKey, Int>, VirtualEntityImpl>()

    @Volatile private var closed = false

    override val all: Collection<VirtualEntity> get() = entities.values.toList()

    override fun spawn(
        entityType: String,
        world: WorldKey,
        position: EntityPosition,
        values: EntityValues,
        viewers: Collection<UUID>,
    ): VirtualEntity {
        check(!closed) { "The virtual entities of '$name' are closed; the entity would never be removed." }
        checkFields(entityType, values)
        val entity =
            VirtualEntityImpl(engine, this, engine.source.nextEntityId(world), UUID.randomUUID(), entityType, world, position, values)
        entities[entity.world to entity.entityId] = entity
        engine.claim(entity)
        viewers.forEach(entity::show)
        return entity
    }

    override fun byId(entityId: Int): VirtualEntity? = entities.values.firstOrNull { it.entityId == entityId }

    internal fun removed(entity: VirtualEntityImpl) {
        entities.remove(entity.world to entity.entityId, entity)
        engine.release(entity)
    }

    fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        for (entity in entities.values) {
            if (entity.world == world && entity.position.chunkX == chunkX && entity.position.chunkZ == chunkZ) entity.resend(viewer)
        }
    }

    fun left(viewer: UUID) {
        entities.values.forEach { it.forget(viewer) }
    }

    override fun close() {
        if (closed) return
        closed = true
        entities.values.toList().forEach(VirtualEntityImpl::close)
        engine.forget(this)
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
    private val shownTo = LinkedHashSet<UUID>()
    private var at = position
    private var current = values
    private var closed = false

    @Volatile private var clickHandler: ((VirtualClick) -> Unit)? = null

    @Volatile private var checksReach = true
    private val pendingClicks = ConcurrentHashMap.newKeySet<UUID>()

    override val position: EntityPosition get() = synchronized(lock) { at }
    override val values: EntityValues get() = synchronized(lock) { current }
    override val viewers: Set<UUID> get() = synchronized(lock) { shownTo.toSet() }
    override val isClosed: Boolean get() = synchronized(lock) { closed }

    override fun show(viewer: UUID): Boolean = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        if (!shownTo.add(viewer)) return false
        if (engine.source.world(viewer) == world) spawnFor(viewer)
        true
    }

    override fun hide(viewer: UUID): Boolean = synchronized(lock) {
        if (!shownTo.remove(viewer)) return false
        engine.source.send(viewer, DestroyEntities(listOf(entityId)), silently = true)
        true
    }

    override fun move(position: EntityPosition) = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        at = position
        if (engine.source.teleports) {
            forViewersHere { engine.source.send(it, TeleportEntity(entityId, position), silently = true) }
        } else {
            forViewersHere(::spawnFor)
        }
    }

    override fun update(values: EntityValues) = synchronized(lock) {
        check(!closed) { "Virtual entity $entityId is closed." }
        EntityStore.checkFields(entityType, values)
        current = current.merge(values)
        if (values.fields.isNotEmpty()) forViewersHere { engine.source.send(it, EntityMetadata(entityId, values), silently = true) }
    }

    override fun onClick(checkReach: Boolean, handler: (VirtualClick) -> Unit) {
        checksReach = checkReach
        clickHandler = handler
    }

    // On the connection's thread: the budget and the pending mark are taken before anything is scheduled,
    // so a flood of clicks costs one task per viewer and entity at most.
    internal fun clicked(viewer: UUID, packet: InteractEntity) {
        if (engine.repeatsLastUse(viewer, entityId, packet)) return
        val handler = clickHandler ?: return
        if (!engine.admitsClick(viewer)) return
        if (!pendingClicks.add(viewer)) return
        val click = VirtualClick(viewer, this, packet.action, packet.hand, packet.sneaking)
        val reach = checksReach
        engine.onViewer(viewer, release = { pendingClicks.remove(viewer) }) {
            if (!reach || engine.reaches(viewer, world, position)) handler(click)
        }
    }

    internal fun resend(viewer: UUID) = synchronized(lock) {
        if (!closed && viewer in shownTo) spawnFor(viewer)
    }

    internal fun forget(viewer: UUID) = synchronized(lock) {
        pendingClicks.remove(viewer)
        shownTo.remove(viewer)
    }

    override fun close() {
        val viewers = synchronized(lock) {
            if (closed) return
            closed = true
            shownTo.toList().also { shownTo.clear() }
        }
        viewers.forEach { engine.source.send(it, DestroyEntities(listOf(entityId)), silently = true) }
        store.removed(this)
    }

    // A viewer in another world has no copy; they get one from chunkSent when they come back.
    private fun forViewersHere(action: (UUID) -> Unit) {
        shownTo.filter { engine.source.world(it) == world }.forEach(action)
    }

    private fun spawnFor(viewer: UUID) {
        engine.source.send(viewer, SpawnEntity(entityId, uuid, entityType, at), silently = true)
        if (current.fields.isNotEmpty()) engine.source.send(viewer, EntityMetadata(entityId, current), silently = true)
    }

    override fun toString(): String = "VirtualEntity($entityId, $entityType, $world ${at.x} ${at.y} ${at.z})"
}
