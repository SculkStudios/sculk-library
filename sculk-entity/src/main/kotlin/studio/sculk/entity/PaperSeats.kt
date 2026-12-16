package studio.sculk.entity

import com.destroystokyo.paper.entity.ai.Goal
import kotlinx.coroutines.CompletableDeferred
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerTeleportEvent
import studio.sculk.ResourceScope
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.paper.ref
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Level

/** A [Seat] on Paper, Folia and Canvas. Its seat entity is never saved, so a crash cannot leave it in the world. */
internal class PaperSeat(
    private val owner: PaperEntities,
    private val player: Player,
    private val entity: Entity,
    private val place: Location,
    private val exit: Location,
    private val scope: ResourceScope,
) : Seat {
    override val rider: UUID = player.uniqueId
    override val seat: UUID = entity.uniqueId

    private val ending = AtomicReference<SeatEnd?>()
    private val ended = CompletableDeferred<SeatEnd>()

    override val end: SeatEnd? get() = ending.get()

    override suspend fun awaitEnd(): SeatEnd = ended.await()

    override fun close() = finish(SeatEnd.CLOSED)

    /** Ends the seat once: removes its entity on its thread and, unless the rider left or died, stands them where they sat down. */
    fun finish(why: SeatEnd) {
        if (!ending.compareAndSet(null, why)) return
        owner.forget(this)
        scope.release(this)
        // Inside a dismount event Minecraft is still taking the rider off; removing the seat waits a tick.
        owner.run(entity, later = why == SeatEnd.DISMOUNTED) { if (entity.isValid) entity.remove() }
        if (why != SeatEnd.QUIT && why != SeatEnd.DIED) {
            // The next tick, after Minecraft finished the dismount and placed the rider on top of the seat.
            owner.run(player, later = true) {
                // A player teleported off the seat is already elsewhere, and stays there.
                val near = player.world == place.world && player.location.distanceSquared(place) < NEAR_SEAT
                if (near && player.isOnline && !player.isDead && !player.isInsideVehicle && player.world == exit.world) {
                    val to = exit.clone()
                    to.yaw = player.location.yaw
                    to.pitch = player.location.pitch
                    player.teleportAsync(to, PlayerTeleportEvent.TeleportCause.DISMOUNT)
                }
            }
        }
        ended.complete(why)
    }

    override fun toString(): String = "Seat($rider on $seat, ${end ?: "seated"})"

    private companion object {
        /** Squared blocks from the seat within which a dismounted rider counts as having stood up there. */
        const val NEAR_SEAT = 9.0
    }
}

/** A [ModifierHandle] on Paper, Folia and Canvas. */
internal class PaperGoalHandle(
    private val owner: PaperEntities,
    private val mob: Mob,
    override val goal: MobGoal<*>,
    override val priority: Int,
    private val scope: ResourceScope,
    private val added: Goal<Mob>,
) : GoalHandle {
    override val entity: UUID = mob.uniqueId

    private val active = AtomicBoolean(true)

    override val isActive: Boolean get() = active.get()

    override fun close() = finish(removeFromEntity = true)

    /** Ends the handle once, removing the goal on the mob's thread unless the mob is already gone. */
    fun finish(removeFromEntity: Boolean) {
        if (!active.compareAndSet(true, false)) return
        owner.forget(this)
        scope.release(this)
        if (removeFromEntity) {
            owner.run(mob) {
                // Another goal under the same key may have replaced this one since; it stays.
                if (Bukkit.getMobGoals().getAllGoals(mob).any { it === added }) detachGoal(mob, goal)
            }
        }
    }

    override fun toString(): String = "GoalHandle(${goal.key} at $priority on $entity, active=$isActive)"
}

/** One key on one attribute of one entity, which holds a single modifier at a time. */
internal data class ModifierSlot(val entity: UUID, val attribute: Attribute, val key: NamespacedKey)

internal class PaperModifier(
    private val owner: PaperEntities,
    private val target: LivingEntity,
    private val resolved: Attribute,
    override val attribute: AttributeKey,
    override val modifier: ScopedModifier,
    private val scope: ResourceScope,
) : ModifierHandle {
    override val entity: UUID = target.uniqueId

    private val key = NamespacedKey(modifier.key.namespace(), modifier.key.value())
    private val applied = AttributeModifier(key, modifier.amount, modifier.operation)
    val slot: ModifierSlot = ModifierSlot(entity, resolved, key)
    private val active = AtomicBoolean(true)

    override val isActive: Boolean get() = active.get()

    /** Adds the modifier, replacing one under the same key. The caller owns the entity. */
    fun apply() {
        val instance = target.getAttribute(resolved) ?: run {
            target.registerAttribute(resolved)
            checkNotNull(target.getAttribute(resolved)) {
                "Paper registered attribute ${resolved.key} on ${target.type.key} but did not keep it."
            }
        }
        instance.removeModifier(key)
        instance.addTransientModifier(applied)
    }

    override fun close() = finish(removeFromEntity = true)

    /** Ends the handle once, removing the modifier on the entity's thread unless the entity is already gone. */
    fun finish(removeFromEntity: Boolean) {
        if (!active.compareAndSet(true, false)) return
        owner.forget(this)
        scope.release(this)
        if (removeFromEntity) owner.run(target) { removeNow() }
    }

    /** Removes the modifier unless another handle's took its place, however alike; the caller owns the entity. */
    fun removeNow() {
        if (!owner.vacate(this)) return
        val instance = target.getAttribute(resolved) ?: return
        if (instance.getModifier(key) == applied) instance.removeModifier(key)
    }

    override fun toString(): String = "ModifierHandle(${modifier.key} on $attribute of $entity, active=$isActive)"
}

/** [Controls] on Paper, Folia and Canvas; [changed] runs on the rider's thread only. */
internal class PaperControls(
    private val owner: PaperEntities,
    private val player: Player,
    private val onChange: (Steering) -> Unit,
    private val scope: ResourceScope,
) : Controls {
    override val rider: UUID = player.uniqueId

    private val active = AtomicBoolean(true)

    @Volatile private var held: Steering = Steering.NONE

    override val steering: Steering get() = if (active.get()) held else Steering.NONE

    override val isActive: Boolean get() = active.get()

    /** Records [steering] and hands it to the callback; the client resends unchanged keys, which are dropped. */
    fun changed(steering: Steering, first: Boolean = false) {
        if (!active.get() || (!first && steering == held)) return
        held = steering
        try {
            onChange(steering)
        } catch (failure: Exception) {
            player.server.logger.log(Level.WARNING, "A controls callback for ${player.name} threw; it keeps receiving input.", failure)
        }
    }

    override fun close() {
        if (!active.compareAndSet(true, false)) return
        owner.forget(this)
        scope.release(this)
    }

    override fun toString(): String = "Controls(${player.name}, ${if (isActive) held else "ended"})"
}

/**
 * Runs [work] on [entity]'s thread: at once when the caller owns it and [later] is false, otherwise
 * on its next tick; dropped while shutting down.
 */
internal fun PaperEntities.run(entity: Entity, later: Boolean = false, work: () -> Unit) {
    val context = ExecutionContext.Entity(entity.ref)
    if (!later && executor.owns(context)) {
        work()
        return
    }
    schedule(
        context,
        object : SculkExecutor.Work {
            override fun run() = work()
        },
    )
}
