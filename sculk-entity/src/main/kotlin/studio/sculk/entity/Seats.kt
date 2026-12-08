package studio.sculk.entity

import net.kyori.adventure.key.Key
import org.bukkit.attribute.AttributeModifier
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * A player sitting on an invisible seat that [Entities.sit] made. The seat is a display entity that
 * is never saved and has no hitbox; it is removed when the handle ends, so no seat outlives its rider
 * or its scope. Every member is thread-safe; closing stands the rider up and is safe to repeat.
 */
@SculkExperimental
public interface Seat : SculkHandle {
    /** The sitting player's UUID. */
    public val rider: UUID

    /** The seat entity's UUID. */
    public val seat: UUID

    /** Why the seat ended, once it has; null while the player sits. */
    public val end: SeatEnd?

    /** Suspends until the seat ends and returns why. */
    public suspend fun awaitEnd(): SeatEnd
}

/** Why a [Seat] ended. */
@SculkExperimental
public enum class SeatEnd {
    /** The player stood up: sneaking, a teleport, or a plugin dismounting them. */
    DISMOUNTED,

    /** The player left the server. */
    QUIT,

    /** The player died. */
    DIED,

    /** The seat entity left the world without its handle: its chunk unloaded, or a plugin removed it. */
    REMOVED,

    /** The handle was closed, or its scope closed. */
    CLOSED,
}

/**
 * A modifier for [Entities.modify]: [amount] applied with [operation] under the stable [key], so
 * applying it again replaces it rather than stacking. Always transient: Minecraft never saves it with
 * the entity or the player file, so a crash or a missed close cannot make it permanent.
 */
@SculkExperimental
public data class ScopedModifier(public val key: Key, public val amount: Double, public val operation: AttributeModifier.Operation) {
    init {
        require(amount.isFinite()) { "a modifier's amount is finite, not $amount" }
    }
}

/**
 * A [ScopedModifier] on one entity's attribute, removed when the handle closes, its scope closes,
 * the player leaves, or the entity leaves the world. Every member is thread-safe; closing is safe to repeat.
 */
@SculkExperimental
public interface ModifierHandle : SculkHandle {
    /** The modified entity's UUID. */
    public val entity: UUID

    public val attribute: AttributeKey

    public val modifier: ScopedModifier

    /** True until the modifier is removed. */
    public val isActive: Boolean
}
