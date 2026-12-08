@file:OptIn(SculkExperimental::class)

package studio.sculk.registry.adapter

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.registry.RegistryBuilderFactory
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.InstrumentRegistryEntry
import io.papermc.paper.registry.data.JukeboxSongRegistryEntry
import io.papermc.paper.registry.data.SoundEventRegistryEntry
import io.papermc.paper.registry.data.TimelineRegistryEntry
import io.papermc.paper.registry.data.TrimMaterialRegistryEntry
import io.papermc.paper.registry.data.TrimPatternRegistryEntry
import io.papermc.paper.registry.data.WorldClockRegistryEntry
import io.papermc.paper.world.Timeline
import io.papermc.paper.world.WorldClock
import net.kyori.adventure.key.Key
import org.bukkit.JukeboxSong
import org.bukkit.MusicInstrument
import org.bukkit.Sound
import org.bukkit.inventory.meta.trim.TrimMaterial
import org.bukkit.inventory.meta.trim.TrimPattern
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.ContentAdapter
import studio.sculk.registry.InstrumentSpec
import studio.sculk.registry.JukeboxSongSpec
import studio.sculk.registry.MobSoundVariantSpec
import studio.sculk.registry.MobVariantSpec
import studio.sculk.registry.SoundEventRef
import studio.sculk.registry.TimelineSpec
import studio.sculk.registry.TrimMaterialSpec
import studio.sculk.registry.TrimPatternSpec
import studio.sculk.registry.composeRegistry
import java.lang.reflect.Method
import java.util.function.Consumer

/**
 * Jukebox songs and instruments (1.21.11 anchor), trims (26.2), instrument durability, clocks and timelines (26.3).
 * Instantiated by name; each method runs only where the caller probed its registry.
 */
internal class ModernContentAdapter : ContentAdapter {
    override fun jukeboxSong(context: BootstrapContext, key: TypedKey<JukeboxSong>, spec: JukeboxSongSpec) {
        context.composeRegistry<JukeboxSong, JukeboxSongRegistryEntry.Builder>(RegistryKey.JUKEBOX_SONG) { registry ->
            registry.register(key) { builder ->
                when (val sound = spec.sound) {
                    is SoundEventRef.Registered -> builder.soundEvent(TypedKey.create(RegistryKey.SOUND_EVENT, sound.key))
                    is SoundEventRef.Custom -> builder.soundEvent(custom(sound))
                }
                builder.description(spec.description).lengthInSeconds(spec.lengthSeconds).comparatorOutput(spec.comparatorOutput)
            }
        }
    }

    override fun instrument(context: BootstrapContext, key: TypedKey<MusicInstrument>, spec: InstrumentSpec) {
        context.composeRegistry<MusicInstrument, InstrumentRegistryEntry.Builder>(RegistryKey.INSTRUMENT) { registry ->
            registry.register(key) { builder ->
                when (val sound = spec.sound) {
                    is SoundEventRef.Registered -> builder.soundEvent(TypedKey.create(RegistryKey.SOUND_EVENT, sound.key))
                    is SoundEventRef.Custom -> builder.soundEvent(custom(sound))
                }
                builder.description(spec.description).duration(spec.durationSeconds).range(spec.range)
                // durabilityDamage exists from 26.3 only, where it is set so the entry is complete; older servers refuse a value earlier.
                if (durability) builder.durabilityDamage(spec.durabilityDamage ?: 0)
            }
        }
    }

    override fun trimMaterial(context: BootstrapContext, key: TypedKey<TrimMaterial>, spec: TrimMaterialSpec) {
        context.composeRegistry<TrimMaterial, TrimMaterialRegistryEntry.Builder>(RegistryKey.TRIM_MATERIAL) { registry ->
            registry.register(key) { builder ->
                val legacyPalette = baseAssetPath
                if (legacyPalette == null) builder.paletteId(spec.palette) else legacyPalette.invoke(builder, spec.palette.value())
                builder.description(spec.description)
            }
        }
    }

    override fun trimPattern(context: BootstrapContext, key: TypedKey<TrimPattern>, spec: TrimPatternSpec) {
        context.composeRegistry<TrimPattern, TrimPatternRegistryEntry.Builder>(RegistryKey.TRIM_PATTERN) { registry ->
            registry.register(key) { builder -> builder.assetId(spec.assetId).description(spec.description).decal(spec.decal) }
        }
    }

    override fun worldClock(context: BootstrapContext, key: Key) {
        context.composeRegistry<WorldClock, WorldClockRegistryEntry.Builder>(RegistryKey.WORLD_CLOCK) { registry ->
            registry.register(TypedKey.create(RegistryKey.WORLD_CLOCK, key)) { }
        }
    }

    override fun timeline(context: BootstrapContext, key: Key, spec: TimelineSpec) {
        context.composeRegistry<Timeline, TimelineRegistryEntry.Builder>(RegistryKey.TIMELINE) { registry ->
            registry.register(TypedKey.create(RegistryKey.TIMELINE, key)) { builder ->
                builder.clock(TypedKey.create(RegistryKey.WORLD_CLOCK, spec.clock))
                spec.periodTicks?.let(builder::periodTicks)
                spec.markers.forEach { (name, marker) -> builder.addTimeMarker(name, marker.ticks, marker.showInCommands) }
            }
        }
    }

    override fun mobVariant(context: BootstrapContext, key: Key, spec: MobVariantSpec) {
        MobVariantWriter.register(context, key, spec)
    }

    override fun hasSoundVariants(spec: MobSoundVariantSpec): Boolean = MobVariantWriter.hasSoundVariants(spec)

    override fun mobSoundVariant(context: BootstrapContext, key: Key, spec: MobSoundVariantSpec, sets: List<List<Key>>) {
        MobVariantWriter.register(context, key, spec, sets)
    }

    // Paper 26.2 names the palette by a namespace-less asset suffix; 26.3 replaced it with paletteId(Key).
    // Lazy: the builder class is missing before 26.2, where this adapter still loads for songs and instruments.
    private val baseAssetPath: Method? by lazy {
        TrimMaterialRegistryEntry.Builder::class.java.methods.firstOrNull { it.name == "baseAssetPath" && it.parameterCount == 1 }
    }

    private val durability: Boolean =
        InstrumentRegistryEntry.Builder::class.java.methods.any { it.name == "durabilityDamage" }

    private fun custom(sound: SoundEventRef.Custom): Consumer<RegistryBuilderFactory<Sound, out SoundEventRegistryEntry.Builder>> =
        Consumer { factory -> factory.empty().location(sound.location).fixedRange(sound.fixedRange) }
}
