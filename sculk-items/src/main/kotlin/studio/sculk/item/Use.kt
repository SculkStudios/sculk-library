@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import net.kyori.adventure.key.Key
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The animation the holder plays while using an item. */
@SculkExperimental
public enum class UseAnimation {
    NONE,
    EAT,
    DRINK,
    BLOCK,
    BOW,

    /** Raising a trident to throw it; Paper 1.21.4 calls this `SPEAR`, and Sculk writes that name there. */
    TRIDENT,
    CROSSBOW,
    SPYGLASS,
    TOOT_HORN,
    BRUSH,
    BUNDLE,

    /** The spear's charge, new in Paper 1.21.11; on an older server [ItemSpec.check] reports it unsupported. */
    SPEAR,
}

/**
 * A status effect by its key, such as `minecraft:speed`. [ItemSpec.check] confirms the server has
 * registered [type].
 */
@SculkExperimental
public class StatusEffect(
    public val type: Key,
    /** How long it lasts, at least one tick (50 ms); [Duration.INFINITE] for until removed. */
    public val duration: Duration,
    /** The level minus one, 0 to 255. */
    public val amplifier: Int = 0,
    /** Whether it shows as a beacon's effect does, with fainter particles. */
    public val ambient: Boolean = false,
    public val particles: Boolean = true,
    /** Whether the effect's icon shows in the inventory and on the screen. */
    public val icon: Boolean = true,
) {
    init {
        require(duration == Duration.INFINITE || (duration.isFinite() && duration.inWholeMilliseconds >= TICK_MS)) {
            "duration must be at least one tick or infinite, was $duration"
        }
        require(duration == Duration.INFINITE || duration.inWholeMilliseconds / TICK_MS <= Int.MAX_VALUE) {
            "duration $duration is too long"
        }
        require(amplifier in 0..MAX_AMPLIFIER) { "amplifier must be 0 to $MAX_AMPLIFIER, was $amplifier" }
    }

    /** The duration in ticks; -1 for infinite, as Bukkit counts it. */
    internal val ticks: Int get() = if (duration == Duration.INFINITE) -1 else (duration.inWholeMilliseconds / TICK_MS).toInt()

    override fun equals(other: Any?): Boolean = other is StatusEffect &&
        other.type == type &&
        other.duration == duration &&
        other.amplifier == amplifier &&
        other.ambient == ambient &&
        other.particles == particles &&
        other.icon == icon

    override fun hashCode(): Int = listOf(type, duration, amplifier, ambient, particles, icon).hashCode()

    override fun toString(): String =
        "StatusEffect(type=$type, duration=$duration, amplifier=$amplifier, ambient=$ambient, particles=$particles, icon=$icon)"

    @SculkExperimental
    public companion object {
        public const val MAX_AMPLIFIER: Int = 255
        internal const val TICK_MS: Long = 50
    }
}

/** What happens to the holder when it finishes using a [Consumable], or when a [DeathProtection] saves it. */
@SculkExperimental
public sealed interface ConsumeEffect {
    /** Gives each of [effects], all together with [probability] 0 to 1. */
    @SculkExperimental
    public class ApplyEffects(effects: List<StatusEffect>, public val probability: Float = 1f) : ConsumeEffect {
        public val effects: List<StatusEffect> = effects.toList()

        init {
            require(probability in 0f..1f) { "probability must be 0 to 1, was $probability" }
        }

        override fun equals(other: Any?): Boolean =
            other is ApplyEffects && other.effects == effects && sameFloat(other.probability, probability)

        override fun hashCode(): Int = 31 * effects.hashCode() + probability.hashCode()

        override fun toString(): String = "ApplyEffects(effects=$effects, probability=$probability)"
    }

    /** Removes the status effects of [types], by key. */
    @SculkExperimental
    public class RemoveEffects(types: Set<Key>) : ConsumeEffect {
        public val types: Set<Key> = types.toSet()

        override fun equals(other: Any?): Boolean = other is RemoveEffects && other.types == types

        override fun hashCode(): Int = types.hashCode()

        override fun toString(): String = "RemoveEffects(types=$types)"
    }

    /** Removes every status effect, as milk does. */
    @SculkExperimental
    public data object ClearEffects : ConsumeEffect

    /** Teleports the holder to a random spot within [diameter] blocks, as a chorus fruit does. */
    @SculkExperimental
    public class TeleportRandomly(public val diameter: Float = 16f) : ConsumeEffect {
        init {
            require(diameter.isFinite() && diameter > 0f) { "diameter must be above 0, was $diameter" }
        }

        override fun equals(other: Any?): Boolean = other is TeleportRandomly && sameFloat(other.diameter, diameter)

        override fun hashCode(): Int = diameter.hashCode()

        override fun toString(): String = "TeleportRandomly(diameter=$diameter)"
    }

    /** Plays the sound event [sound], which need not be registered: a resource pack sound works. */
    @SculkExperimental
    public class PlaySound(public val sound: Key) : ConsumeEffect {
        override fun equals(other: Any?): Boolean = other is PlaySound && other.sound == sound

        override fun hashCode(): Int = sound.hashCode()

        override fun toString(): String = "PlaySound(sound=$sound)"
    }
}

/**
 * Makes the item usable to the end, as food or a potion is (`minecraft:consumable`): the holder uses
 * it for [duration], then [effects] apply and one item is used up. Pair with [Food] to restore hunger.
 */
@SculkExperimental
public class Consumable(
    public val duration: Duration = 1.6.seconds,
    public val animation: UseAnimation = UseAnimation.EAT,
    /** The sound event played while it is used; it need not be registered. */
    public val sound: Key = Key.key("minecraft:entity.generic.eat"),
    /** Whether item particles fly while it is used. */
    public val particles: Boolean = true,
    effects: List<ConsumeEffect> = emptyList(),
) {
    public val effects: List<ConsumeEffect> = effects.toList()

    init {
        require(duration.isFinite() && !duration.isNegative()) { "duration must be finite and not negative, was $duration" }
    }

    override fun equals(other: Any?): Boolean = other is Consumable &&
        other.duration == duration &&
        other.animation == animation &&
        other.sound == sound &&
        other.particles == particles &&
        other.effects == effects

    override fun hashCode(): Int = listOf(duration, animation, sound, particles, effects).hashCode()

    override fun toString(): String =
        "Consumable(duration=$duration, animation=$animation, sound=$sound, particles=$particles, effects=$effects)"
}

/** What eating the item restores (`minecraft:food`); the item also needs a [Consumable] to be eaten. */
@SculkExperimental
public class Food(
    /** Hunger points restored, 0 or more; a drumstick is two. */
    public val nutrition: Int,
    /** Saturation added, 0 or more. */
    public val saturation: Float,
    /** Whether it can be eaten on a full hunger bar. */
    public val canAlwaysEat: Boolean = false,
) {
    init {
        require(nutrition >= 0) { "nutrition must not be negative, was $nutrition" }
        require(saturation.isFinite() && saturation >= 0f) { "saturation must be 0 or more, was $saturation" }
    }

    override fun equals(other: Any?): Boolean =
        other is Food && other.nutrition == nutrition && sameFloat(other.saturation, saturation) && other.canAlwaysEat == canAlwaysEat

    override fun hashCode(): Int = listOf(nutrition, saturation, canAlwaysEat).hashCode()

    override fun toString(): String = "Food(nutrition=$nutrition, saturation=$saturation, canAlwaysEat=$canAlwaysEat)"
}

/**
 * A cooldown after each use (`minecraft:use_cooldown`), drawn over the item in the hotbar. Items of
 * one [group] share the cooldown; without a group the item's own key is used.
 */
@SculkExperimental
public class UseCooldown(
    /** Above zero. */
    public val duration: Duration,
    public val group: Key? = null,
) {
    init {
        require(duration.isFinite() && duration.isPositive()) { "duration must be finite and above zero, was $duration" }
    }

    override fun equals(other: Any?): Boolean = other is UseCooldown && other.duration == duration && other.group == group

    override fun hashCode(): Int = 31 * duration.hashCode() + group.hashCode()

    override fun toString(): String = "UseCooldown(duration=$duration, group=$group)"
}

/** Saves the holder from death as a totem does, then applies [effects] (`minecraft:death_protection`). */
@SculkExperimental
public class DeathProtection(effects: List<ConsumeEffect> = emptyList()) {
    public val effects: List<ConsumeEffect> = effects.toList()

    override fun equals(other: Any?): Boolean = other is DeathProtection && other.effects == effects

    override fun hashCode(): Int = effects.hashCode()

    override fun toString(): String = "DeathProtection(effects=$effects)"
}

/** The status effect keys these effects name, for the registry check. */
internal fun List<ConsumeEffect>.effectTypes(): List<Key> = flatMap { effect ->
    when (effect) {
        is ConsumeEffect.ApplyEffects -> effect.effects.map { it.type }
        is ConsumeEffect.RemoveEffects -> effect.types.toList()
        else -> emptyList()
    }
}
