@file:OptIn(SculkExperimental::class)

package studio.sculk.registry.adapter

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType
import io.papermc.paper.registry.RegistryBuilder
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.CatTypeRegistryEntry
import io.papermc.paper.registry.data.ChickenVariantRegistryEntry
import io.papermc.paper.registry.data.CowVariantRegistryEntry
import io.papermc.paper.registry.data.FrogVariantRegistryEntry
import io.papermc.paper.registry.data.PigVariantRegistryEntry
import io.papermc.paper.registry.data.WolfVariantRegistryEntry
import io.papermc.paper.registry.data.ZombieNautilusVariantRegistryEntry
import io.papermc.paper.registry.data.client.ClientTextureAsset
import io.papermc.paper.registry.event.RegistryComposeEvent
import net.kyori.adventure.key.Key
import org.bukkit.entity.Cat
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Frog
import org.bukkit.entity.Pig
import org.bukkit.entity.Wolf
import org.bukkit.entity.ZombieNautilus
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.CatSoundVariantSpec
import studio.sculk.registry.CatVariantSpec
import studio.sculk.registry.ChickenSoundVariantSpec
import studio.sculk.registry.ChickenVariantSpec
import studio.sculk.registry.CowSoundVariantSpec
import studio.sculk.registry.CowVariantSpec
import studio.sculk.registry.FrogVariantSpec
import studio.sculk.registry.MobSoundVariantSpec
import studio.sculk.registry.MobVariantSpec
import studio.sculk.registry.PigSoundVariantSpec
import studio.sculk.registry.PigVariantSpec
import studio.sculk.registry.RegistryEventLookup
import studio.sculk.registry.VariantModel
import studio.sculk.registry.WolfSoundVariantSpec
import studio.sculk.registry.WolfVariantSpec
import studio.sculk.registry.ZombieNautilusVariantSpec
import studio.sculk.registry.composeRegistry
import java.lang.reflect.Method
import java.util.function.Consumer

private typealias ComposeEventType = LifecycleEventType.Prioritizable<BootstrapContext, RegistryComposeEvent<Any, RegistryBuilder<Any>>>

/** Mob variants (1.21.11) with baby textures from 26.1, and sound variants (26.4), for [ModernContentAdapter]. */
internal object MobVariantWriter {
    // Baby models arrived in 26.1; one probe answers for every variant builder, which gained them together.
    private val babies: Boolean by lazy { CatTypeRegistryEntry.Builder::class.java.methods.any { it.name == "babyClientTextureAsset" } }

    fun register(context: BootstrapContext, key: Key, spec: MobVariantSpec) {
        when (spec) {
            is CatVariantSpec -> context.add<Cat.Type, CatTypeRegistryEntry.Builder>(RegistryKey.CAT_VARIANT, key) { builder ->
                builder.clientTextureAsset(asset(spec.texture))
                if (babies) builder.babyClientTextureAsset(asset(spec.babyTexture))
            }

            is FrogVariantSpec -> context.add<Frog.Variant, FrogVariantRegistryEntry.Builder>(RegistryKey.FROG_VARIANT, key) { builder ->
                builder.clientTextureAsset(asset(spec.texture))
            }

            is WolfVariantSpec -> context.add<Wolf.Variant, WolfVariantRegistryEntry.Builder>(RegistryKey.WOLF_VARIANT, key) { builder ->
                builder.wildClientTextureAsset(asset(spec.wild))
                    .tameClientTextureAsset(asset(spec.tame))
                    .angryClientTextureAsset(asset(spec.angry))
                if (babies) {
                    builder.babyWildClientTextureAsset(asset(spec.babyWild))
                        .babyTameClientTextureAsset(asset(spec.babyTame))
                        .babyAngryClientTextureAsset(asset(spec.babyAngry))
                }
            }

            is PigVariantSpec -> context.add<Pig.Variant, PigVariantRegistryEntry.Builder>(RegistryKey.PIG_VARIANT, key) { builder ->
                builder.clientTextureAsset(asset(spec.texture)).model(PigVariantRegistryEntry.Model.valueOf(spec.model.name))
                if (babies) builder.babyClientTextureAsset(asset(spec.babyTexture))
            }

            is CowVariantSpec -> context.add<Cow.Variant, CowVariantRegistryEntry.Builder>(RegistryKey.COW_VARIANT, key) { builder ->
                builder.clientTextureAsset(asset(spec.texture)).model(CowVariantRegistryEntry.Model.valueOf(spec.model.name))
                if (babies) builder.babyClientTextureAsset(asset(spec.babyTexture))
            }

            is ChickenVariantSpec -> context.add<Chicken.Variant, ChickenVariantRegistryEntry.Builder>(RegistryKey.CHICKEN_VARIANT, key) {
                it.clientTextureAsset(asset(spec.texture)).model(ChickenVariantRegistryEntry.Model.valueOf(spec.model.name))
                if (babies) it.babyClientTextureAsset(asset(spec.babyTexture))
            }

            is ZombieNautilusVariantSpec ->
                context.add<ZombieNautilus.Variant, ZombieNautilusVariantRegistryEntry.Builder>(RegistryKey.ZOMBIE_NAUTILUS_VARIANT, key) {
                    it.clientTextureAsset(asset(spec.texture)).model(nautilusModel(spec.model))
                }
        }
    }

    private fun <T : Any, B : RegistryBuilder<T>> BootstrapContext.add(registry: RegistryKey<T>, key: Key, build: (B) -> Unit) {
        composeRegistry<T, B>(registry) { writable -> writable.register(TypedKey.create(registry, key)) { build(it) } }
    }

    private fun asset(texture: Key): ClientTextureAsset = ClientTextureAsset.clientTextureAsset(texture)

    private fun nautilusModel(model: VariantModel): ZombieNautilusVariantRegistryEntry.Model = when (model) {
        VariantModel.NORMAL, VariantModel.COLD -> ZombieNautilusVariantRegistryEntry.Model.NORMAL
        VariantModel.WARM -> ZombieNautilusVariantRegistryEntry.Model.WARM
    }

    /** Whether the server has Paper 26.4's builder for [spec]'s registry, and the compose event by key that reaches it. */
    fun hasSoundVariants(spec: MobSoundVariantSpec): Boolean =
        RegistryEventLookup.composeByKey != null && runCatching { builderClass(spec) }.isSuccess

    // The sound variant builders are Paper 26.4 API, newer than the anchor this adapter compiles against, so
    // they are reached reflectively through their public interfaces; the registry keys themselves exist in 26.3.
    fun register(context: BootstrapContext, key: Key, spec: MobSoundVariantSpec, sets: List<List<Key>>) {
        val registry = soundRegistry(spec)
        val compose = checkNotNull(RegistryEventLookup.composeByKey) { "sound variants need Paper's compose event by registry key" }

        // Paper's compose event for a registry key is typed by that registry.
        @Suppress("UNCHECKED_CAST")
        val event = compose.invoke(null, registry) as ComposeEventType
        val builder = builderClass(spec)
        val apply = if (spec is CowSoundVariantSpec) cowSounds(builder, sets.single()) else soundSets(builder, spec, sets)
        context.lifecycleManager.registerEventHandler(
            event.newHandler { composed -> composed.registry().register(TypedKey.create(registry, key), Consumer { apply(it) }) },
        )
    }

    // The builder is only handed back to the same registry, so its entry type can be erased.
    @Suppress("UNCHECKED_CAST")
    private fun soundRegistry(spec: MobSoundVariantSpec): RegistryKey<Any> = when (spec) {
        is WolfSoundVariantSpec -> RegistryKey.WOLF_SOUND_VARIANT
        is CatSoundVariantSpec -> RegistryKey.CAT_SOUND_VARIANT
        is PigSoundVariantSpec -> RegistryKey.PIG_SOUND_VARIANT
        is ChickenSoundVariantSpec -> RegistryKey.CHICKEN_SOUND_VARIANT
        is CowSoundVariantSpec -> RegistryKey.COW_SOUND_VARIANT
    } as RegistryKey<Any>

    private fun entryName(spec: MobSoundVariantSpec): String = when (spec) {
        is WolfSoundVariantSpec -> "WolfSoundVariantRegistryEntry"
        is CatSoundVariantSpec -> "CatSoundVariantRegistryEntry"
        is PigSoundVariantSpec -> "PigSoundVariantRegistryEntry"
        is ChickenSoundVariantSpec -> "ChickenSoundVariantRegistryEntry"
        is CowSoundVariantSpec -> "CowSoundVariantRegistryEntry"
    }

    private fun builderClass(spec: MobSoundVariantSpec): Class<*> = paperClass("${entryName(spec)}\$Builder")

    private fun paperClass(name: String): Class<*> =
        Class.forName("io.papermc.paper.registry.data.$name", false, RegistryKey::class.java.classLoader)

    private fun sound(key: Key): TypedKey<*> = TypedKey.create(RegistryKey.SOUND_EVENT, key)

    // SoundSet.of takes its sounds in the order its accessors are declared, which the specs' lists follow.
    private fun soundSets(builder: Class<*>, spec: MobSoundVariantSpec, sets: List<List<Key>>): (Any) -> Unit {
        val setClass = paperClass("${entryName(spec)}\$SoundSet")
        val (adult, baby) = sets
        val of: Method = setClass.getMethod("of", *Array(adult.size) { TypedKey::class.java })
        val adultSounds = builder.getMethod("adultSounds", setClass)
        val babySounds = builder.getMethod("babySounds", setClass)
        return { target ->
            adultSounds.invoke(target, of.invoke(null, *adult.map(::sound).toTypedArray()))
            babySounds.invoke(target, of.invoke(null, *baby.map(::sound).toTypedArray()))
        }
    }

    private fun cowSounds(builder: Class<*>, keys: List<Key>): (Any) -> Unit {
        val setters = listOf("ambientSound", "hurtSound", "deathSound", "stepSound").map { builder.getMethod(it, TypedKey::class.java) }
        return { target -> setters.zip(keys).forEach { (setter, key) -> setter.invoke(target, sound(key)) } }
    }
}
