package studio.sculk.entity

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.event.entity.EntityDamageEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * Damage to deal with [hurt]: [amount] of the damage type [type], such as `minecraft:player_attack`
 * or a type a plugin registered at bootstrap, from [causing] (who gets the kill credit and appears
 * in the death message) through [direct] (the arrow, the fireball; the causing entity itself for a
 * melee hit), at [location] for damage with no entity behind it, such as an explosion.
 *
 * The type decides armour, enchantment and resistance interactions, the death message and whether
 * the hit ignores invulnerability frames, exactly as vanilla damage of that type. A [direct]
 * entity needs a [causing] one; a [location] needs neither. Immutable; the entities are kept as
 * references, so build it where it is used. Building one, on any thread, touches no entity; only [hurt]
 * needs the hurt entity's own thread.
 */
@SculkExperimental
public class Damage private constructor(
    public val type: Key,
    public val amount: Double,
    public val causing: Entity?,
    public val direct: Entity?,
    location: Location?,
) {
    private val at: Location? = location?.clone()

    /** Where the damage came from, for damage with no entity behind it; a copy. */
    public val location: Location? get() = at?.clone()

    init {
        require(amount.isFinite() && amount >= 0.0) { "an amount of damage is zero or more, not $amount" }
        require(direct == null || causing != null) { "a direct entity needs a causing entity: Minecraft credits the causing one" }
    }

    override fun toString(): String = "Damage($type, $amount, causing=${causing?.type}, direct=${direct?.type}, at=$at)"

    @SculkExperimental
    public companion object {
        /** [amount] of damage of [type] from [causing], hitting directly unless [direct] names a projectile or another go-between. */
        public fun by(type: Key, amount: Double, causing: Entity, direct: Entity = causing): Damage =
            Damage(type, amount, causing, direct, null)

        /** [amount] of damage of [type] from [location], with no entity behind it. */
        public fun from(type: Key, amount: Double, location: Location): Damage = Damage(type, amount, null, null, location)

        /** [amount] of damage of [type] with no source at all, as the void or starvation deal. */
        public fun of(type: Key, amount: Double): Damage = Damage(type, amount, null, null, null)
    }
}

/** What dealing [Damage] did. */
@SculkExperimental
public sealed interface DamageOutcome {
    /** The entity lost [lost] health and absorption together; [killed] when it died of it. */
    @SculkExperimental
    public data class Dealt(public val lost: Double, public val killed: Boolean) : DamageOutcome

    /**
     * Nothing was lost: a plugin cancelled the damage event, the entity was invulnerable, still in its
     * invulnerability frames, blocking, or its armour took it all.
     */
    @SculkExperimental
    public data object Prevented : DamageOutcome
}

/**
 * Deals [damage] to this entity as Minecraft deals damage of its type, so kill credit, the death
 * message, armour, enchantments and resistance all follow from the type and the source.
 *
 * Runs on the thread that owns this entity, which it checks; the causing and direct entities are
 * only referenced, as vanilla does. [SculkFailure.UnsupportedCapability] when the server's damage
 * type registry has no [Damage.type].
 */
@SculkExperimental
public fun LivingEntity.hurt(damage: Damage): SculkResult<DamageOutcome> {
    requireOwner(this, "Dealing damage")
    val type = damageType(damage.type) ?: return unknownDamageType(damage.type)
    val builder = DamageSource.builder(type)
    damage.causing?.let(builder::withCausingEntity)
    damage.direct?.let(builder::withDirectEntity)
    damage.location?.let(builder::withDamageLocation)
    val before = health + absorptionAmount
    damage(damage.amount, builder.build())
    val lost = before - (if (isDead || health <= 0.0) 0.0 else health + absorptionAmount)
    return SculkResult.success(if (lost <= 0.0) DamageOutcome.Prevented else DamageOutcome.Dealt(lost, isDead || health <= 0.0))
}

/**
 * The damage an event reports, read as Sculk values: the type's key, who caused it, what hit, and
 * where it came from. Read it in the event's handler, on the thread the event fires on.
 */
@SculkExperimental
public class DamageInfo internal constructor(
    public val type: Key,
    public val causing: Entity?,
    public val direct: Entity?,
    location: Location?,
    /** Whether the causing and direct entities differ, as for an arrow or a thrown potion. */
    public val indirect: Boolean,
) {
    private val at: Location? = location?.clone()

    /** Where the damage came from: the source location Minecraft records; a copy. */
    public val location: Location? get() = at?.clone()

    override fun toString(): String = "DamageInfo($type, causing=${causing?.type}, direct=${direct?.type}, indirect=$indirect)"
}

/** The source of this damage event as [DamageInfo]. */
@SculkExperimental
public val EntityDamageEvent.damageInfo: DamageInfo
    get() {
        val source = damageSource
        val key = source.damageType.key
        return DamageInfo(
            Key.key(key.namespace, key.key),
            source.causingEntity,
            source.directEntity,
            source.sourceLocation,
            source.isIndirect,
        )
    }

private fun damageType(key: Key): DamageType? =
    RegistryAccess.registryAccess().getRegistry(RegistryKey.DAMAGE_TYPE).get(NamespacedKey(key.namespace(), key.value()))

private fun unknownDamageType(key: Key): SculkFailure = SculkFailure.UnsupportedCapability(
    "Damage type ${key.asString()}",
    "this server's damage type registry has no such entry",
    hint = "Register a custom type at bootstrap, or check the key against the server version.",
)
