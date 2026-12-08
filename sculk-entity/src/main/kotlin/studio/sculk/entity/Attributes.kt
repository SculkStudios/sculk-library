package studio.sculk.entity

import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * An attribute by its registry key, such as `minecraft:max_health`. Keys stay valid across every
 * supported version, while Bukkit's constants change shape (an enum before 1.21.3, registry entries
 * after), and an attribute newer than the server is reported, not linked against.
 *
 * Resolved against the running server's registry when used: an attribute the server does not have
 * fails with [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public class AttributeKey private constructor(
    /** The namespaced key, always with its namespace. */
    public val key: String,
) {
    override fun equals(other: Any?): Boolean = other is AttributeKey && other.key == key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = key

    /** This attribute in the running server's registry, or null where the server does not have it. Needs a running server. */
    internal fun resolve(): Attribute? = NamespacedKey.fromString(key)?.let { Registry.ATTRIBUTE.get(it) }

    @SculkExperimental
    public companion object {
        private val NAMESPACE = Regex("[a-z0-9_.-]+")
        private val PATH = Regex("[a-z0-9_./-]+")

        // Minecraft 1.21.2 dropped the category prefixes; configuration written for older servers still has them.
        private val LEGACY_PREFIXES = listOf("generic.", "player.", "zombie.", "horse.")

        /** The attribute with [key]; a key without a namespace is in `minecraft`. Throws [IllegalArgumentException] for a malformed key. */
        public fun of(key: String): AttributeKey = when (val parsed = parse(key)) {
            is SculkResult.Success -> parsed.value
            is SculkFailure -> throw IllegalArgumentException(parsed.describe())
        }

        /**
         * The attribute named by [text] from configuration or another untrusted source: a namespaced
         * key, a bare `minecraft` path, a pre-1.21.2 name such as `generic.max_health`, or Bukkit's old
         * constant such as `GENERIC_MAX_HEALTH`.
         * [SculkFailure.InvalidInput] when it is not a key. Whether the server has it is decided where it is used.
         */
        public fun parse(text: String): SculkResult<AttributeKey> {
            val trimmed = text.trim().lowercase()
            val namespace = trimmed.substringBefore(':', "minecraft")
            var path = trimmed.substringAfter(':')
            // Bukkit's pre-1.21.3 constants, such as GENERIC_MAX_HEALTH, are the old paths with '_' for '.'.
            if (namespace == "minecraft") {
                path = path.replace(' ', '_')
                LEGACY_PREFIXES.firstOrNull { path.startsWith(it) || path.startsWith(it.replace('.', '_')) }?.let {
                    path =
                        path.drop(it.length)
                }
            }
            if (!NAMESPACE.matches(namespace) || !PATH.matches(path)) {
                return SculkFailure.InvalidInput("attribute", "a namespaced key such as minecraft:max_health", "'$text'")
            }
            return SculkResult.success(AttributeKey("$namespace:$path"))
        }

        public val MAX_HEALTH: AttributeKey = AttributeKey("minecraft:max_health")
        public val MAX_ABSORPTION: AttributeKey = AttributeKey("minecraft:max_absorption")
        public val ARMOR: AttributeKey = AttributeKey("minecraft:armor")
        public val ARMOR_TOUGHNESS: AttributeKey = AttributeKey("minecraft:armor_toughness")
        public val ATTACK_DAMAGE: AttributeKey = AttributeKey("minecraft:attack_damage")
        public val ATTACK_KNOCKBACK: AttributeKey = AttributeKey("minecraft:attack_knockback")
        public val ATTACK_SPEED: AttributeKey = AttributeKey("minecraft:attack_speed")
        public val KNOCKBACK_RESISTANCE: AttributeKey = AttributeKey("minecraft:knockback_resistance")
        public val EXPLOSION_KNOCKBACK_RESISTANCE: AttributeKey = AttributeKey("minecraft:explosion_knockback_resistance")
        public val MOVEMENT_SPEED: AttributeKey = AttributeKey("minecraft:movement_speed")
        public val MOVEMENT_EFFICIENCY: AttributeKey = AttributeKey("minecraft:movement_efficiency")
        public val WATER_MOVEMENT_EFFICIENCY: AttributeKey = AttributeKey("minecraft:water_movement_efficiency")
        public val FLYING_SPEED: AttributeKey = AttributeKey("minecraft:flying_speed")
        public val FOLLOW_RANGE: AttributeKey = AttributeKey("minecraft:follow_range")
        public val TEMPT_RANGE: AttributeKey = AttributeKey("minecraft:tempt_range")
        public val JUMP_STRENGTH: AttributeKey = AttributeKey("minecraft:jump_strength")
        public val STEP_HEIGHT: AttributeKey = AttributeKey("minecraft:step_height")
        public val GRAVITY: AttributeKey = AttributeKey("minecraft:gravity")
        public val SAFE_FALL_DISTANCE: AttributeKey = AttributeKey("minecraft:safe_fall_distance")
        public val FALL_DAMAGE_MULTIPLIER: AttributeKey = AttributeKey("minecraft:fall_damage_multiplier")
        public val SCALE: AttributeKey = AttributeKey("minecraft:scale")
        public val BURNING_TIME: AttributeKey = AttributeKey("minecraft:burning_time")
        public val OXYGEN_BONUS: AttributeKey = AttributeKey("minecraft:oxygen_bonus")
        public val LUCK: AttributeKey = AttributeKey("minecraft:luck")
        public val SPAWN_REINFORCEMENTS: AttributeKey = AttributeKey("minecraft:spawn_reinforcements")
        public val BLOCK_INTERACTION_RANGE: AttributeKey = AttributeKey("minecraft:block_interaction_range")
        public val ENTITY_INTERACTION_RANGE: AttributeKey = AttributeKey("minecraft:entity_interaction_range")
        public val BLOCK_BREAK_SPEED: AttributeKey = AttributeKey("minecraft:block_break_speed")
        public val MINING_EFFICIENCY: AttributeKey = AttributeKey("minecraft:mining_efficiency")
        public val SUBMERGED_MINING_SPEED: AttributeKey = AttributeKey("minecraft:submerged_mining_speed")
        public val SNEAKING_SPEED: AttributeKey = AttributeKey("minecraft:sneaking_speed")
        public val SWEEPING_DAMAGE_RATIO: AttributeKey = AttributeKey("minecraft:sweeping_damage_ratio")

        /** Present on the 1.21.11 anchor and later; [SculkFailure.UnsupportedCapability] on 1.21.4. */
        public val WAYPOINT_TRANSMIT_RANGE: AttributeKey = AttributeKey("minecraft:waypoint_transmit_range")

        /** Present on the 1.21.11 anchor and later; [SculkFailure.UnsupportedCapability] on 1.21.4. */
        public val WAYPOINT_RECEIVE_RANGE: AttributeKey = AttributeKey("minecraft:waypoint_receive_range")

        /** Every constant above that every supported version has, from 1.21.4 on. */
        public val EVERY_VERSION: List<AttributeKey> = listOf(
            MAX_HEALTH, MAX_ABSORPTION, ARMOR, ARMOR_TOUGHNESS, ATTACK_DAMAGE, ATTACK_KNOCKBACK, ATTACK_SPEED,
            KNOCKBACK_RESISTANCE, EXPLOSION_KNOCKBACK_RESISTANCE, MOVEMENT_SPEED, MOVEMENT_EFFICIENCY,
            WATER_MOVEMENT_EFFICIENCY, FLYING_SPEED, FOLLOW_RANGE, TEMPT_RANGE, JUMP_STRENGTH, STEP_HEIGHT, GRAVITY,
            SAFE_FALL_DISTANCE, FALL_DAMAGE_MULTIPLIER, SCALE, BURNING_TIME, OXYGEN_BONUS, LUCK, SPAWN_REINFORCEMENTS,
            BLOCK_INTERACTION_RANGE, ENTITY_INTERACTION_RANGE, BLOCK_BREAK_SPEED, MINING_EFFICIENCY,
            SUBMERGED_MINING_SPEED, SNEAKING_SPEED, SWEEPING_DAMAGE_RATIO,
        )
    }
}

/**
 * The base value of [attribute] on this entity, before modifiers. Runs on the thread that owns the
 * entity, which it checks. [SculkFailure.UnsupportedCapability] when the server has no such
 * attribute; [SculkFailure.InvalidInput] when this kind of entity does not carry it.
 */
@SculkExperimental
public fun LivingEntity.baseAttribute(attribute: AttributeKey): SculkResult<Double> {
    requireOwner(this, "Reading an attribute")
    val resolved = attribute.resolve() ?: return unknownAttribute(attribute)
    val instance = getAttribute(resolved)
        ?: return SculkFailure.InvalidInput("attribute $attribute", "an attribute ${type.key} carries", "an entity without it")
    return SculkResult.success(instance.baseValue)
}

/**
 * Sets the base value of [attribute] on this entity, adding the attribute when this kind of entity
 * does not carry it. Minecraft clamps [value] to the attribute's range. Setting `max_health` does
 * not heal: health stays what it was, capped at the new maximum.
 *
 * Runs on the thread that owns the entity, which it checks. [SculkFailure.UnsupportedCapability]
 * when the server has no such attribute. Throws [IllegalArgumentException] for a value that is not finite.
 */
@SculkExperimental
public fun LivingEntity.setBaseAttribute(attribute: AttributeKey, value: Double): SculkResult<Unit> {
    require(value.isFinite()) { "an attribute's base value must be finite, was $value" }
    requireOwner(this, "Setting an attribute")
    val resolved = attribute.resolve() ?: return unknownAttribute(attribute)
    applyBase(resolved, value)
    return SculkResult.ok()
}

/** Sets [attribute]'s base, registering it first where the entity type lacks it. The caller owns the entity. */
internal fun LivingEntity.applyBase(attribute: Attribute, value: Double) {
    val instance = getAttribute(attribute) ?: run {
        registerAttribute(attribute)
        checkNotNull(getAttribute(attribute)) { "Paper registered attribute ${attribute.key} on ${type.key} but did not keep it." }
    }
    instance.baseValue = value
}

internal fun unknownAttribute(attribute: AttributeKey): SculkFailure = SculkFailure.UnsupportedCapability(
    "Attribute $attribute",
    "this server's attribute registry has no such entry",
    hint = "Attributes added in later Minecraft versions are missing on older servers; check the key and the server version.",
)
