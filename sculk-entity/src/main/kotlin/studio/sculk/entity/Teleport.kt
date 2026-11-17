package studio.sculk.entity

import io.papermc.paper.entity.TeleportFlag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.future.await
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.event.player.PlayerTeleportEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.paper.withEntity

/** What happens to the entities riding the one that teleports. */
@SculkExperimental
public enum class Passengers {
    /** They travel with it and are still riding it when it arrives. */
    CARRY,

    /** They are dismounted first and stay where they were. */
    DISMOUNT,
}

/** How [teleportThen] ended. */
@SculkExperimental
public sealed interface TeleportResult<out R> {
    /** The entity arrived, and the continuation returned [value] on the thread that owns it there. */
    @SculkExperimental
    public data class Arrived<out R>(public val value: R) : TeleportResult<R>

    /** The server or a plugin refused the teleport; the entity did not move and the continuation did not run. */
    @SculkExperimental
    public data object Refused : TeleportResult<Nothing>

    /** The entity was removed before it arrived; the continuation did not run. */
    @SculkExperimental
    public data object Gone : TeleportResult<Nothing>
}

/**
 * Teleports this entity to [to] and runs [then] with it on the thread that owns it at the
 * destination. On Folia and Canvas a teleport across regions or worlds hands the entity to another
 * region thread; [then] runs there, never on the thread the teleport started from. The caller
 * resumes in its own context afterwards.
 *
 * Call from a coroutine in a Sculk scope, on any thread: the teleport itself starts on the thread
 * that owns the entity, as Paper requires. The destination chunk is loaded without blocking a tick.
 *
 * Riding entities, as Paper and Minecraft handle them:
 * - An entity that is riding another is dismounted and teleported alone. Paper does this itself;
 *   Folia refuses the teleport instead, so Sculk dismounts it first on every platform.
 * - [Passengers.CARRY] keeps its passengers on board. Up to 1.21.8 Paper refuses to move an entity
 *   with passengers unless asked to keep them, which this does; from 1.21.10 passengers come along
 *   by default. [Passengers.DISMOUNT] ejects them first, so they stay behind.
 *
 * Throws [IllegalArgumentException] for a destination without a world.
 */
@SculkExperimental
public suspend fun <T : Entity, R> T.teleportThen(
    to: Location,
    passengers: Passengers = Passengers.CARRY,
    cause: PlayerTeleportEvent.TeleportCause = PlayerTeleportEvent.TeleportCause.PLUGIN,
    then: suspend CoroutineScope.(T) -> R,
): TeleportResult<R> {
    val target = to.clone()
    requireNotNull(target.world) { "A teleport needs a destination with a world: $to" }
    val entity = this
    // Inside withEntity, the await resumes on the entity's dispatcher, which follows it to the destination region.
    val outcome = withEntity(entity) {
        if (entity.isInsideVehicle) entity.leaveVehicle()
        if (passengers == Passengers.DISMOUNT) entity.eject()
        val flags = if (passengers == Passengers.CARRY) arrayOf<TeleportFlag>(TeleportFlag.EntityState.RETAIN_PASSENGERS) else emptyArray()
        if (entity.teleportAsync(target, cause, *flags).await()) TeleportResult.Arrived(then(entity)) else TeleportResult.Refused
    }
    return when (outcome) {
        is EntityResult.Ran -> outcome.value
        is EntityResult.Gone -> TeleportResult.Gone
    }
}
