package studio.sculk.entity

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Keyed
import org.bukkit.NamespacedKey
import org.bukkit.Registry
import org.bukkit.entity.Cat
import org.bukkit.entity.Entity
import org.bukkit.entity.Frog
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.Wolf
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.EntityResult
import studio.sculk.paper.PaperProbes
import studio.sculk.paper.withEntity

/**
 * Sets this entity's variant to the registry entry [variant], such as `minecraft:tabby` for a cat or
 * `minecraft:warm` for a pig. Cats, wolves and frogs have registry variants on every supported
 * version; pigs, cows and chickens from 1.21.5 and zombie nautiluses from 1.21.11, which Sculk reaches
 * through an adapter (ADR-0028). Custom variants a plugin registered resolve like the vanilla ones.
 *
 * Runs on the thread that owns this entity, which it checks. [SculkFailure.UnsupportedCapability]
 * when this kind of entity has no variants on this server, [SculkFailure.InvalidInput] when the
 * variant registry has no [variant].
 */
@SculkExperimental
public fun Entity.setVariant(variant: Key): SculkResult<Unit> {
    requireOwner(this, "Setting a variant")
    val key = NamespacedKey(variant.namespace(), variant.value())
    val applied: Boolean? = when (this) {
        is Cat -> registry(RegistryKey.CAT_VARIANT).get(key)?.let { catType = it } != null
        is Wolf -> registry(RegistryKey.WOLF_VARIANT).get(key)?.let { this.variant = it } != null
        is Frog -> registry(RegistryKey.FROG_VARIANT).get(key)?.let { this.variant = it } != null
        else -> EntityAdapters.variants?.set(this, key)
    }
    return when (applied) {
        null -> SculkFailure.UnsupportedCapability(
            "Variants of ${type.key}",
            "this kind of entity has no registry variants on this server",
            hint = "Pigs, cows and chickens have variants from Minecraft 1.21.5; cats, wolves and frogs on every version.",
        )

        false -> SculkFailure.InvalidInput("variant of ${type.key}", "an entry of its variant registry", "'${variant.asString()}'")

        true -> SculkResult.ok()
    }
}

/**
 * Sets the sounds this entity makes to the sound variant [variant], such as `minecraft:big` for a
 * wolf; a plugin's own come from `registerMobSoundVariant` in `sculk-registry`. Wolves have sound
 * variants from Minecraft 1.21.5 (the 1.21.11 anchor here), cats, pigs, cows and chickens from 26.1.
 *
 * Runs on the thread that owns this entity, which it checks. [SculkFailure.UnsupportedCapability]
 * when this kind of entity has no sound variants on this server, [SculkFailure.InvalidInput] when
 * the sound variant registry has no [variant].
 */
@SculkExperimental
public fun Entity.setSoundVariant(variant: Key): SculkResult<Unit> {
    requireOwner(this, "Setting a sound variant")
    return when (EntityAdapters.variants?.setSound(this, NamespacedKey(variant.namespace(), variant.value()))) {
        null -> SculkFailure.UnsupportedCapability(
            "Sound variants of ${type.key}",
            "this kind of entity has no sound variants on this server",
            hint = "Wolves have sound variants from Minecraft 1.21.5; cats, pigs, cows and chickens from 26.1.",
        )

        false -> SculkFailure.InvalidInput(
            "sound variant of ${type.key}",
            "an entry of its sound variant registry",
            "'${variant.asString()}'",
        )

        true -> SculkResult.ok()
    }
}

/**
 * The key of this entity's sound variant, or null when its kind has none on this server. Runs on the
 * thread that owns this entity, which it checks.
 */
@SculkExperimental
public fun Entity.soundVariant(): Key? {
    requireOwner(this, "Reading a sound variant")
    return EntityAdapters.variants?.sound(this)
}

private fun <T : Keyed> registry(key: RegistryKey<T>): Registry<T> = RegistryAccess.registryAccess().getRegistry(key)

/**
 * Fixes this entity in [pose], such as `SLEEPING` or `SITTING`, until [releasePose]: Minecraft no
 * longer changes it as the entity moves. Runs on the thread that owns this entity, which it checks.
 * [SculkFailure.InvalidInput] for a player, whose client decides its own pose.
 */
@SculkExperimental
public fun Entity.fixPose(pose: Pose): SculkResult<Unit> {
    requireOwner(this, "Setting a pose")
    if (this is Player) return SculkFailure.InvalidInput("pose of $name", "an entity whose pose the server decides", "a player")
    setPose(pose, true)
    return SculkResult.ok()
}

/** Lets Minecraft decide this entity's pose again after [fixPose]. Runs on the thread that owns it, which it checks. */
@SculkExperimental
public fun Entity.releasePose() {
    requireOwner(this, "Releasing a pose")
    if (hasFixedPose()) setPose(pose, false)
}

/**
 * Leashes this entity to [holder], or unleashes it when [holder] is null, as a lead does. Runs on the
 * thread that owns this entity; call from a coroutine in a Sculk scope, on any thread. On Folia and
 * Canvas the holder must stand in the same region. Unleashing drops no lead item.
 *
 * Fails with [SculkFailure.InvalidInput] when either entity is gone, they stand in different
 * regions, or Minecraft or a plugin refuses (an entity that cannot be leashed, such as a player
 * on versions before players could hold leads, or a cancelled `EntityLeashEvent`).
 */
@SculkExperimental
public suspend fun LivingEntity.leashTo(holder: Entity?): SculkResult<Unit> {
    val leashed = this
    val outcome = withEntity(leashed) {
        if (holder == null) {
            if (leashed.isLeashed) leashed.setLeashHolder(null)
            return@withEntity SculkResult.ok()
        }
        if (!holder.isValid) {
            return@withEntity SculkFailure.InvalidInput(
                "leash holder ${holder.uniqueId}",
                "an entity in the world",
                "one that was removed",
            )
        }
        if (!Bukkit.isOwnedByCurrentRegion(holder)) {
            return@withEntity SculkFailure.InvalidInput(
                "leash holder ${holder.uniqueId}",
                "a holder in the region that owns ${leashed.uniqueId}",
                "one in another region",
                hint = "Teleport the holder or the entity next to the other first.",
            )
        }
        if (leashed.setLeashHolder(holder)) {
            SculkResult.ok()
        } else {
            SculkFailure.InvalidInput(
                "leash on ${leashed.type.key}",
                "an entity that can be leashed to ${holder.type.key}",
                "a refused leash",
            )
        }
    }
    return when (outcome) {
        is EntityResult.Ran -> outcome.value
        is EntityResult.Gone -> SculkFailure.InvalidInput("entity ${leashed.uniqueId}", "an entity in the world", "one that was removed")
    }
}

/** Registry variants of pigs, cows, chickens and zombie nautiluses, and sound variants (ADR-0028). Not API. Runs on the entity's thread. */
@SculkInternal
public interface VariantAdapter {
    /** Sets [entity]'s variant to [key]: null when its kind has no variants here, false when the registry lacks [key]. */
    public fun set(entity: Entity, key: NamespacedKey): Boolean?

    /** Sets [entity]'s sound variant to [key]: null when its kind has none here, false when the registry lacks [key]. */
    public fun setSound(entity: Entity, key: NamespacedKey): Boolean?

    /** [entity]'s sound variant, or null when its kind has none here. */
    public fun sound(entity: Entity): Key?
}

/** Loads each adapter by name after probing the types it links against; never linked on a server without them. */
internal object EntityAdapters {
    private const val VARIANTS = "studio.sculk.entity.adapter.PaperVariantAdapter"

    val variants: VariantAdapter? by lazy {
        val present = listOf("org.bukkit.entity.Pig\$Variant", "org.bukkit.entity.Cow\$Variant", "org.bukkit.entity.Chicken\$Variant")
            .all { PaperProbes.classExists(it) } &&
            PaperProbes.classExists(REGISTRY_KEY) &&
            PaperProbes.fieldExists(Class.forName(REGISTRY_KEY, false, EntityAdapters::class.java.classLoader), "CHICKEN_VARIANT")
        PaperProbes.loadIf(present, VariantAdapter::class, VARIANTS)
    }

    private const val REGISTRY_KEY = "io.papermc.paper.registry.RegistryKey"
}
