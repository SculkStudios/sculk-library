package studio.sculk.entity

import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.paper.withEntity

/**
 * Puts this entity on [vehicle] as its newest passenger, leaving any vehicle it rides first. Runs on
 * the thread that owns [vehicle]; call from a coroutine in a Sculk scope, on any thread.
 *
 * On Folia and Canvas a rider and its vehicle must stand in one region: teleport the rider next to
 * the vehicle first, with [teleportThen]. Fails with [SculkFailure.InvalidInput] when they do not,
 * or when either is already gone, and with [MountRefused] when Minecraft or a plugin refuses (an
 * `EntityMountEvent` cancelled, a vehicle that already carries the rider, a rider carrying the vehicle).
 */
@SculkExperimental
public suspend fun Entity.mount(vehicle: Entity): SculkResult<Unit> {
    require(vehicle !== this) { "An entity cannot ride itself." }
    val rider = this
    val outcome = withEntity(vehicle) {
        if (!rider.isValid) return@withEntity gone(rider)
        if (!Bukkit.isOwnedByCurrentRegion(rider)) return@withEntity apart(rider, vehicle)
        if (rider.vehicle === vehicle) return@withEntity SculkResult.ok()
        if (rider.isInsideVehicle) rider.leaveVehicle()
        if (vehicle.addPassenger(rider)) SculkResult.ok() else MountRefused(rider.type.key.asString(), vehicle.type.key.asString())
    }
    return when (outcome) {
        is EntityResult.Ran -> outcome.value
        is EntityResult.Gone -> gone(vehicle)
    }
}

/**
 * Stacks [riders] on this entity: the first rides it, each next one rides the one before, as a
 * totem of passengers. Stops at the first rider that cannot mount and returns its failure; the
 * riders mounted before it stay. Each mount follows the rules of [mount].
 */
@SculkExperimental
public suspend fun Entity.stack(riders: List<Entity>): SculkResult<Unit> {
    var below: Entity = this
    for (rider in riders) {
        val mounted = rider.mount(below)
        if (mounted is SculkFailure) return mounted
        below = rider
    }
    return SculkResult.ok()
}

/**
 * Takes this entity off whatever it rides, on its own thread. Returns false when it rode nothing,
 * was gone, or a plugin cancelled the dismount. Call from a coroutine in a Sculk scope.
 */
@SculkExperimental
public suspend fun Entity.dismount(): Boolean {
    val rider = this
    val outcome = withEntity(rider) { rider.isInsideVehicle && rider.leaveVehicle() }
    return (outcome as? EntityResult.Ran)?.value ?: false
}

/** The passengers on this entity and on each of them, depth first: the whole stack it carries. The caller owns the entity. */
@SculkExperimental
public fun Entity.allPassengers(): List<Entity> {
    requireOwner(this, "Reading passengers")
    val all = ArrayList<Entity>()
    fun visit(entity: Entity) {
        entity.passengers.forEach { passenger ->
            all += passenger
            visit(passenger)
        }
    }
    visit(this)
    return all
}

/** Minecraft or a plugin refused to let [rider] ride [vehicle]. */
@SculkExperimental
public class MountRefused(public val rider: String, public val vehicle: String) : SculkFailure() {
    override val message: String get() = "$rider could not ride $vehicle."
    override val hint: String
        get() = "A plugin cancelling EntityMountEvent, a vehicle that already carries the rider, " +
            "or a rider that carries the vehicle refuses it."
}

private fun gone(entity: Entity): SculkFailure =
    SculkFailure.InvalidInput("entity ${entity.uniqueId}", "an entity in the world", "one that was removed")

private fun apart(rider: Entity, vehicle: Entity): SculkFailure = SculkFailure.InvalidInput(
    "rider ${rider.uniqueId}",
    "a rider in the region that owns its vehicle ${vehicle.uniqueId}",
    "one in another region",
    hint = "Teleport the rider next to the vehicle first, with teleportThen.",
)
