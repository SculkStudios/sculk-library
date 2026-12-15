package studio.sculk.entity

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import kotlinx.coroutines.future.await
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDismountEvent
import org.bukkit.event.entity.EntityRemoveEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerInputEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.getOrNull
import studio.sculk.failureOrNull
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import studio.sculk.pdc.PdcValue
import studio.sculk.pdc.write
import studio.sculk.runtime.SculkRuntime
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** [Entities] on Paper, Folia and Canvas. */
internal class PaperEntities(private val runtime: SculkRuntime, private val plugin: Plugin, internal val text: Text) : Entities {
    private val handles = ConcurrentHashMap<UUID, PaperEntityHandle<*>>()
    private val seatsByEntity = ConcurrentHashMap<UUID, PaperSeat>()
    private val seatsByRider = ConcurrentHashMap<UUID, PaperSeat>()
    private val modifiers: MutableSet<PaperModifier> = ConcurrentHashMap.newKeySet()

    // Whose modifier is on the entity, also while a closed handle's removal still waits; changed on the entity's thread.
    private val placed = ConcurrentHashMap<ModifierSlot, PaperModifier>()
    private val controls: MutableSet<PaperControls> = ConcurrentHashMap.newKeySet()
    private val goals: MutableSet<PaperGoalHandle> = ConcurrentHashMap.newKeySet()
    private val listener = TrackingListener()
    private val listening = AtomicBoolean()

    @Volatile private var closed = false

    internal val executor: SculkExecutor get() = runtime.scope.execution.executor

    init {
        runtime.scope.resources.onClose(::shutDown)
    }

    override val scope: ResourceScope get() = runtime.scope.resources

    override val tracked: Collection<EntityHandle<*>> get() = handles.values.toList()

    override fun handle(id: UUID): EntityHandle<*>? = handles[id]

    override suspend fun <T : Entity> spawn(spec: EntitySpec<T>, location: Location, scope: ResourceScope): SculkResult<EntityHandle<T>> {
        val world = requireNotNull(location.world) { "An entity needs a location with a world: $location" }
        check(!closed && !scope.isClosed) { "Cannot spawn an entity into closed scope '${scope.name}'." }
        val attributes = LinkedHashMap<AttributeKey, Attribute>()
        for (key in spec.attributes.keys) attributes[key] = key.resolve() ?: return unknownAttribute(key)
        spec.equipment.values.forEach { equipped -> equipped.item.check().failureOrNull()?.let { return it } }
        listen()
        val at = location.clone()
        val chunkX = at.blockX shr CHUNK_SHIFT
        val chunkZ = at.blockZ shr CHUNK_SHIFT
        return withRegion(at) {
            // Nothing holds the chunk between an async load and this region task, and on Folia and
            // Canvas an unwatched chunk can unload in between; loading from here and checking again
            // usually resumes in the tick the load completes, while it is certainly loaded.
            var loads = 0
            while (!world.isChunkLoaded(chunkX, chunkZ)) {
                if (loads++ == CHUNK_LOADS) {
                    return@withRegion SculkFailure.InvalidInput(
                        "spawn location",
                        "a chunk that stays loaded",
                        "chunk $chunkX, $chunkZ of ${world.name} unloaded again $CHUNK_LOADS times before the entity could stand in it",
                    )
                }
                world.getChunkAtAsync(chunkX, chunkZ).await()
            }
            // Paper adds the entity only after the consumer returns, so a refusal thrown here leaves nothing behind.
            val entity = try {
                world.spawn(at, spec.type, spec.randomized) { created -> setUp(created, spec, attributes) }
            } catch (refused: SetUpRefused) {
                return@withRegion refused.failure
            }
            if (!entity.isValid) return@withRegion EntitySpawnRefused(entity.type.key.asString())
            val handle = PaperEntityHandle(this@PaperEntities, spec, entity)
            handles[handle.id] = handle
            handle.start(scope)
            SculkResult.success(handle)
        }
    }

    override suspend fun sit(rider: Player, at: Location, scope: ResourceScope): SculkResult<Seat> {
        val world = requireNotNull(at.world) { "A seat needs a location with a world: $at" }
        check(!closed && !scope.isClosed) { "Cannot seat a player in closed scope '${scope.name}'." }
        listen()
        val place = at.clone()
        return withRegion(place) {
            if (!rider.isOnline) return@withRegion SculkFailure.InvalidInput("rider ${rider.name}", "an online player", "one who left")
            if (!Bukkit.isOwnedByCurrentRegion(rider)) {
                return@withRegion SculkFailure.InvalidInput(
                    "seat for ${rider.name}",
                    "a seat in the region the player stands in",
                    "one in another region",
                    hint = "Seat players near where they stand; teleport them first otherwise.",
                )
            }
            if (rider.isInsideVehicle || seatsByRider.containsKey(rider.uniqueId)) {
                return@withRegion SculkFailure.InvalidInput("rider ${rider.name}", "a player who rides nothing", "one already riding")
            }
            val exit = rider.location
            val entity = world.spawn(place, ItemDisplay::class.java) { display ->
                // Never saved: a crash or a missed close cannot leave a seat in the world file.
                display.isPersistent = false
                display.setGravity(false)
                display.isInvulnerable = true
                display.isSilent = true
            }
            if (!entity.isValid) return@withRegion EntitySpawnRefused(entity.type.key.asString())
            val seat = PaperSeat(this@PaperEntities, rider, entity, place, exit, scope)
            seatsByEntity[seat.seat] = seat
            seatsByRider[seat.rider] = seat
            if (!entity.addPassenger(rider)) {
                forget(seat)
                entity.remove()
                return@withRegion MountRefused(rider.type.key.asString(), entity.type.key.asString())
            }
            scope.own(seat)
            SculkResult.success(seat)
        }
    }

    override suspend fun modify(
        entity: LivingEntity,
        attribute: AttributeKey,
        modifier: ScopedModifier,
        scope: ResourceScope,
    ): SculkResult<ModifierHandle> {
        check(!closed && !scope.isClosed) { "Cannot modify an attribute for closed scope '${scope.name}'." }
        val resolved = attribute.resolve() ?: return unknownAttribute(attribute)
        listen()
        val outcome = withEntity(entity) {
            if (!entity.isValid) return@withEntity null
            val handle = PaperModifier(this@PaperEntities, entity, resolved, attribute, modifier, scope)
            place(handle)
            scope.own(handle)
            handle
        }
        return outcome.getOrNull()?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("entity ${entity.uniqueId}", "an entity in the world", "one that was removed")
    }

    /** Puts [handle]'s modifier on its entity, ending the handle of the one it replaces. The caller owns the entity. */
    internal fun place(handle: PaperModifier) {
        handle.apply()
        modifiers += handle
        placed.put(handle.slot, handle)?.finish(removeFromEntity = false)
    }

    /** Gives up [modifier]'s place, from its entity's thread; false when another handle has it by now. */
    internal fun vacate(modifier: PaperModifier): Boolean = placed.remove(modifier.slot, modifier)

    override suspend fun controls(rider: Player, scope: ResourceScope, onChange: (Steering) -> Unit): SculkResult<Controls> {
        check(!closed && !scope.isClosed) { "Cannot follow controls for closed scope '${scope.name}'." }
        listen()
        val outcome = withEntity(rider) {
            if (!rider.isOnline) return@withEntity null
            val handle = PaperControls(this@PaperEntities, rider, onChange, scope)
            controls += handle
            scope.own(handle)
            handle.changed(Steering.of(rider.currentInput), first = true)
            handle
        }
        return outcome.getOrNull()?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("rider ${rider.uniqueId}", "a player on the server", "one who left")
    }

    override suspend fun <T : Mob> goal(mob: T, priority: Int, goal: MobGoal<in T>, scope: ResourceScope): SculkResult<GoalHandle> {
        require(priority >= 0) { "a goal's priority is 0 or more, was $priority" }
        check(!closed && !scope.isClosed) { "Cannot give a goal for closed scope '${scope.name}'." }
        listen()
        val outcome = withEntity(mob) {
            if (!mob.isValid) return@withEntity null
            // A goal under the same key is replaced on the mob, so the handle that added it ends.
            goals.filter { it.entity == mob.uniqueId && it.goal.key == goal.key }.forEach { it.finish(removeFromEntity = false) }
            val handle = PaperGoalHandle(this@PaperEntities, mob, goal, priority, scope, attachGoal(mob, priority, goal))
            goals += handle
            scope.own(handle)
            handle
        }
        return outcome.getOrNull()?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("mob ${mob.uniqueId}", "a mob in the world", "one that was removed")
    }

    internal fun forget(goal: PaperGoalHandle) {
        goals.remove(goal)
    }

    internal fun forget(controls: PaperControls) {
        this.controls.remove(controls)
    }

    internal fun forget(handle: PaperEntityHandle<*>) {
        handles.remove(handle.id, handle)
    }

    internal fun forget(seat: PaperSeat) {
        seatsByEntity.remove(seat.seat, seat)
        seatsByRider.remove(seat.rider, seat)
    }

    internal fun forget(modifier: PaperModifier) {
        modifiers.remove(modifier)
    }

    /** Schedules [work] for the next tick; a refusal means the server or plugin is shutting down, and the work is dropped. */
    internal fun schedule(context: ExecutionContext, work: SculkExecutor.Work) {
        try {
            executor.schedule(context, 0, work)
        } catch (_: IllegalStateException) {
            // Shutting down: nothing scheduled now would run.
        }
    }

    // Region thread, before the entity enters the world.
    private fun setUp(entity: Entity, spec: EntitySpec<*>, attributes: Map<AttributeKey, Attribute>) {
        entity.isPersistent = spec.persistent
        spec.name?.let { name ->
            entity.customName(name.render(text))
            entity.isCustomNameVisible = spec.nameVisible
        }
        entity.isGlowing = spec.glowing
        entity.setGravity(spec.gravity)
        entity.isSilent = spec.silent
        entity.isInvulnerable = spec.invulnerable
        spec.data.forEach { value -> writeData(entity, value) }
        if (entity is LivingEntity) setUpLiving(entity, spec, attributes)
        if (entity is Mob) applyGoals(entity, spec)
    }

    private fun setUpLiving(entity: LivingEntity, spec: EntitySpec<*>, attributes: Map<AttributeKey, Attribute>) {
        if (!spec.ai) entity.setAI(false)
        // A handle owns the entity's lifetime; Minecraft despawning it far from players would end it behind the plugin's back.
        entity.removeWhenFarAway = false
        spec.attributes.forEach { (key, base) -> entity.applyBase(checkNotNull(attributes[key]), base) }
        attributes[AttributeKey.MAX_HEALTH]?.let { maxHealth -> entity.getAttribute(maxHealth)?.value?.let { entity.health = it } }
        spec.equipment.forEach { (slot, item) ->
            unusableSlot(entity, slot)?.let { throw SetUpRefused(it) }
            entity.applyEquipment(slot, item, text)
        }
    }

    private fun <V : Any> writeData(entity: Entity, value: PdcValue<V>) = entity.write(value.key, value.value)

    private fun listen() {
        if (listening.compareAndSet(false, true)) plugin.server.pluginManager.registerEvents(listener, plugin)
    }

    private fun shutDown() {
        closed = true
        handles.values.toList().forEach(PaperEntityHandle<*>::close)
        seatsByEntity.values.toList().forEach(PaperSeat::close)
        modifiers.toList().forEach(PaperModifier::close)
        controls.toList().forEach(PaperControls::close)
        goals.toList().forEach(PaperGoalHandle::close)
        if (listening.get()) HandlerList.unregisterAll(listener)
    }

    private inner class TrackingListener : Listener {
        // Every event here fires on the thread that owns its entity, which is the only thread that changes its tracking state.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onRemove(event: EntityRemoveEvent) {
            // A dimension change carries no cause: the entity lives on, under the same UUID, in the other world.
            val cause: EntityRemoveEvent.Cause? = event.cause
            if (cause == null) return
            val id = event.entity.uniqueId
            handles[id]?.leftWorld(event.entity, cause.name)
            seatsByEntity[id]?.finish(SeatEnd.REMOVED)
            if (event.entity !is Player) {
                placed.values.filter { it.entity == id }.forEach { modifier ->
                    vacate(modifier)
                    modifier.finish(removeFromEntity = false)
                }
            }
            goals.filter { it.entity == id }.forEach { it.finish(removeFromEntity = false) }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onDismount(event: EntityDismountEvent) {
            val seat = seatsByEntity[event.dismounted.uniqueId] ?: return
            if (seat.rider == event.entity.uniqueId) seat.finish(SeatEnd.DISMOUNTED)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onDeath(event: PlayerDeathEvent) {
            seatsByRider[event.player.uniqueId]?.finish(SeatEnd.DIED)
        }

        // A transient modifier is not saved, but removing it here keeps a player who rejoins before
        // the scope closes from finding it again on an object Paper reuses.
        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            val id = event.player.uniqueId
            seatsByRider[id]?.finish(SeatEnd.QUIT)
            controls.filter { it.rider == id }.forEach(PaperControls::close)
            placed.values.filter { it.entity == id }.forEach { modifier ->
                modifier.removeNow()
                modifier.finish(removeFromEntity = false)
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onInput(event: PlayerInputEvent) {
            val id = event.player.uniqueId
            controls.forEach { if (it.rider == id) it.changed(Steering.of(event.input)) }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onAdd(event: EntityAddToWorldEvent) {
            handles[event.entity.uniqueId]?.arrived(event.entity)
        }
    }

    private companion object {
        const val CHUNK_SHIFT = 4
        const val CHUNK_LOADS = 3
    }
}

/** A spec the entity cannot take, found while setting it up; thrown out of Paper's spawn consumer so it is never added. */
private class SetUpRefused(val failure: SculkFailure) : RuntimeException(failure.describe(), null, false, false)

/** Removes [EntitySpec.removedGoals] and adds [EntitySpec.goals]; idempotent. The caller owns the mob. */
internal fun applyGoals(mob: Mob, spec: EntitySpec<*>) {
    spec.removedGoals.forEach { type -> Bukkit.getMobGoals().removeAllGoals(mob, type) }
    spec.goals.forEach { attachGoal(mob, it.priority, it.goal) }
}

internal class PaperEntityHandle<T : Entity>(private val owner: PaperEntities, override val spec: EntitySpec<T>, spawned: T) :
    EntityHandle<T> {
    override val id: UUID = spawned.uniqueId

    private val tracking = Tracking(spawned) { ended() }

    // Set once while spawning; volatile because a closing scope may end the handle from another thread meanwhile.
    @Volatile private var scope: ResourceScope? = null

    override val state: EntityState get() = tracking.state

    override val entity: T? get() = tracking.entity

    override val removal: EntityRemoval? get() = tracking.removal

    override suspend fun awaitEnd(): EntityRemoval? = tracking.awaitEnd()

    override suspend fun remove(): Boolean {
        val current = tracking.entity ?: return false
        val outcome = withEntity(current) {
            // On the entity's thread, where loads and unloads happen, so the check and the removal see the same state.
            if (tracking.entity !== current || !tracking.removed(CLOSED_BY_HANDLE)) return@withEntity false
            current.remove()
            true
        }
        return outcome.getOrNull() ?: false
    }

    /**
     * Removes a non-persistent entity: at once when the caller owns it, otherwise on its next tick.
     * Lets go of a persistent one. During shutdown, when no task can run any more, a non-persistent
     * entity is left to the server, which never saves it.
     */
    override fun close() {
        if (spec.persistent) {
            tracking.released()
            return
        }
        val current = tracking.entity
        if (!tracking.removed(CLOSED_BY_HANDLE)) return
        current ?: return
        val context = ExecutionContext.Entity(current.ref)
        if (owner.executor.owns(context)) {
            current.remove()
            return
        }
        owner.schedule(
            context,
            object : SculkExecutor.Work {
                override fun run() = current.remove()
            },
        )
    }

    override fun toString(): String = "EntityHandle(${spec.type.simpleName} $id, $state)"

    internal fun start(owner: ResourceScope) {
        scope = owner
        owner.own(this)
    }

    /** The server removed or unloaded the entity; runs on the entity's thread. */
    internal fun leftWorld(entity: Entity, cause: String) {
        if (cause == "UNLOAD" && entity.isPersistent) {
            tracking.unloaded()
            return
        }
        tracking.removed(removalOf(cause))
    }

    /** The entity entered a world: spawned, its chunk loaded again, or it changed dimension. Runs on the entity's thread. */
    internal fun arrived(entity: Entity) {
        if (!spec.type.isInstance(entity) || !tracking.loaded(spec.type.cast(entity))) return
        // Goals live on the server's entity object, which a reload or a dimension change replaces.
        if (entity is Mob && (spec.goals.isNotEmpty() || spec.removedGoals.isNotEmpty())) applyGoals(entity, spec)
    }

    private fun ended() {
        owner.forget(this)
        scope?.release(this)
    }
}
