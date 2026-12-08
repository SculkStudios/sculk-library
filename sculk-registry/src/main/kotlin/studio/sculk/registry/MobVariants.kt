@file:OptIn(SculkExperimental::class)

package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * Registers [spec] as the mob variant [key] while the server starts, from a `PluginBootstrap` as
 * [registerEnchantment] describes. Returns [key], which `setVariant` in `sculk-entity` takes once the
 * world loads. Paper exposes no spawn conditions, so the variant never spawns naturally: a plugin
 * gives it to the mobs it chooses.
 *
 * Servers before 1.21.11 return [SculkFailure.UnsupportedCapability]; [SculkFailure.InvalidInput]
 * for a key in the `minecraft` namespace. Throws [IllegalArgumentException] when this plugin already
 * registered [key] for the same kind of mob.
 */
@SculkExperimental
public fun BootstrapContext.registerMobVariant(key: Key, spec: MobVariantSpec): SculkResult<Key> {
    val adapter = RegistryContent.modern(spec.event) ?: return RegistryContent.unsupported("Custom ${spec.mob} variants")
    return RegistryContent.claim(this, spec.registry, key) { key.also { adapter.mobVariant(this, it, spec) } }
}

/**
 * Registers [spec] as the sound variant [key], the sounds a mob makes, which `setSoundVariant` in
 * `sculk-entity` gives to a mob; see [registerMobVariant] for when and how. Paper accepts new sound
 * variants from 26.4; older servers return [SculkFailure.UnsupportedCapability]. Every sound is a sound
 * event the server registers, vanilla or from a datapack.
 */
@SculkExperimental
public fun BootstrapContext.registerMobSoundVariant(key: Key, spec: MobSoundVariantSpec): SculkResult<Key> {
    val adapter = RegistryContent.modern("WOLF_VARIANT")?.takeIf { it.hasSoundVariants(spec) }
        ?: return SculkFailure.UnsupportedCapability(
            "Custom ${spec.mob} sound variants",
            "Paper accepts new sound variants from 26.4",
            "Check the server version against https://docs.sculk.studio/reference/compatibility/ and skip them on older servers.",
        )
    return RegistryContent.claim(this, spec.registry, key) { key.also { adapter.mobSoundVariant(this, it, spec, spec.sets) } }
}

/** The body shape a pig, cow, chicken or zombie nautilus variant is drawn with; each mob has only some of them. */
@SculkExperimental
public enum class VariantModel {
    NORMAL,
    COLD,
    WARM,
}

/**
 * A mob's look, registered with [registerMobVariant]. Every texture is a client asset id such as
 * `shop:entity/cat/void`, which the client loads from `assets/shop/textures/entity/cat/void.png` of a
 * resource pack. Minecraft 26.1 gave babies their own models: a baby texture defaults to the adult
 * one, which suits the old model only, and servers before 26.1 ignore it.
 */
@SculkExperimental
public sealed class MobVariantSpec {
    internal abstract val mob: String

    internal val registry: Key get() = Key.key(Key.MINECRAFT_NAMESPACE, "${mob}_variant")

    /** The `RegistryEvents` field that exists where this registry accepts entries. */
    internal val event: String get() = "${mob.uppercase()}_VARIANT"
}

/** A cat's look; see [MobVariantSpec]. */
@SculkExperimental
public class CatVariantSpec(public val texture: Key, public val babyTexture: Key = texture) : MobVariantSpec() {
    override val mob: String get() = "cat"
}

/** A frog's look; see [MobVariantSpec]. */
@SculkExperimental
public class FrogVariantSpec(public val texture: Key) : MobVariantSpec() {
    override val mob: String get() = "frog"
}

/** A wolf's look when wild, tamed and angry; see [MobVariantSpec]. */
@SculkExperimental
public class WolfVariantSpec(
    public val wild: Key,
    public val tame: Key,
    public val angry: Key,
    public val babyWild: Key = wild,
    public val babyTame: Key = tame,
    public val babyAngry: Key = angry,
) : MobVariantSpec() {
    override val mob: String get() = "wolf"
}

/** A pig's look, on the [VariantModel.NORMAL] or [VariantModel.COLD] model; see [MobVariantSpec]. */
@SculkExperimental
public class PigVariantSpec(
    public val texture: Key,
    public val model: VariantModel = VariantModel.NORMAL,
    public val babyTexture: Key = texture,
) : MobVariantSpec() {
    init {
        require(model != VariantModel.WARM) { "a pig has a normal or a cold model" }
    }

    override val mob: String get() = "pig"
}

/** A cow's look, on any [VariantModel]; see [MobVariantSpec]. */
@SculkExperimental
public class CowVariantSpec(
    public val texture: Key,
    public val model: VariantModel = VariantModel.NORMAL,
    public val babyTexture: Key = texture,
) : MobVariantSpec() {
    override val mob: String get() = "cow"
}

/** A chicken's look, on the [VariantModel.NORMAL] or [VariantModel.COLD] model; see [MobVariantSpec]. */
@SculkExperimental
public class ChickenVariantSpec(
    public val texture: Key,
    public val model: VariantModel = VariantModel.NORMAL,
    public val babyTexture: Key = texture,
) : MobVariantSpec() {
    init {
        require(model != VariantModel.WARM) { "a chicken has a normal or a cold model" }
    }

    override val mob: String get() = "chicken"
}

/** A zombie nautilus's look, on the [VariantModel.NORMAL] or [VariantModel.WARM] model; see [MobVariantSpec]. */
@SculkExperimental
public class ZombieNautilusVariantSpec(public val texture: Key, public val model: VariantModel = VariantModel.NORMAL) : MobVariantSpec() {
    init {
        require(model != VariantModel.COLD) { "a zombie nautilus has a normal or a warm model" }
    }

    override val mob: String get() = "zombie_nautilus"
}

/**
 * The sounds a mob makes, registered with [registerMobSoundVariant]. Each sound is the key of a sound
 * event in the server's registry, such as `minecraft:entity.wolf.ambient`. Babies sound like adults
 * unless given their own set.
 */
@SculkExperimental
public sealed class MobSoundVariantSpec {
    internal abstract val mob: String

    /** Paper's sound sets in the order its `SoundSet.of` takes them, adult first; one set for a mob without sets. */
    internal abstract val sets: List<List<Key>>

    internal val registry: Key get() = Key.key(Key.MINECRAFT_NAMESPACE, "${mob}_sound_variant")
}

/** A wolf's sounds. */
@SculkExperimental
public class WolfSounds(
    public val ambient: Key,
    public val death: Key,
    public val growl: Key,
    public val hurt: Key,
    public val pant: Key,
    public val whine: Key,
    public val step: Key,
) {
    internal val keys: List<Key> get() = listOf(ambient, death, growl, hurt, pant, whine, step)
}

/** A wolf's sound variant; see [MobSoundVariantSpec]. */
@SculkExperimental
public class WolfSoundVariantSpec(public val adult: WolfSounds, public val baby: WolfSounds = adult) : MobSoundVariantSpec() {
    override val mob: String get() = "wolf"
    override val sets: List<List<Key>> get() = listOf(adult.keys, baby.keys)
}

/** A cat's sounds; [strayAmbient] plays for an untamed cat. */
@SculkExperimental
public class CatSounds(
    public val ambient: Key,
    public val strayAmbient: Key,
    public val hiss: Key,
    public val hurt: Key,
    public val death: Key,
    public val eat: Key,
    public val begForFood: Key,
    public val purr: Key,
    public val purreow: Key,
) {
    internal val keys: List<Key> get() = listOf(ambient, strayAmbient, hiss, hurt, death, eat, begForFood, purr, purreow)
}

/** A cat's sound variant; see [MobSoundVariantSpec]. */
@SculkExperimental
public class CatSoundVariantSpec(public val adult: CatSounds, public val baby: CatSounds = adult) : MobSoundVariantSpec() {
    override val mob: String get() = "cat"
    override val sets: List<List<Key>> get() = listOf(adult.keys, baby.keys)
}

/** A pig's sounds. */
@SculkExperimental
public class PigSounds(public val ambient: Key, public val hurt: Key, public val death: Key, public val step: Key, public val eat: Key) {
    internal val keys: List<Key> get() = listOf(ambient, hurt, death, step, eat)
}

/** A pig's sound variant; see [MobSoundVariantSpec]. */
@SculkExperimental
public class PigSoundVariantSpec(public val adult: PigSounds, public val baby: PigSounds = adult) : MobSoundVariantSpec() {
    override val mob: String get() = "pig"
    override val sets: List<List<Key>> get() = listOf(adult.keys, baby.keys)
}

/** A chicken's sounds. */
@SculkExperimental
public class ChickenSounds(public val ambient: Key, public val hurt: Key, public val death: Key, public val step: Key) {
    internal val keys: List<Key> get() = listOf(ambient, hurt, death, step)
}

/** A chicken's sound variant; see [MobSoundVariantSpec]. */
@SculkExperimental
public class ChickenSoundVariantSpec(public val adult: ChickenSounds, public val baby: ChickenSounds = adult) : MobSoundVariantSpec() {
    override val mob: String get() = "chicken"
    override val sets: List<List<Key>> get() = listOf(adult.keys, baby.keys)
}

/** A cow's sound variant: one set for calves and cows alike; see [MobSoundVariantSpec]. */
@SculkExperimental
public class CowSoundVariantSpec(public val ambient: Key, public val hurt: Key, public val death: Key, public val step: Key) :
    MobSoundVariantSpec() {
    override val mob: String get() = "cow"
    override val sets: List<List<Key>> get() = listOf(listOf(ambient, hurt, death, step))
}
