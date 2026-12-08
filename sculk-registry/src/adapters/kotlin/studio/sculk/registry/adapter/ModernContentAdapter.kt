@file:OptIn(SculkExperimental::class)

package studio.sculk.registry.adapter

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.registry.RegistryBuilderFactory
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.InstrumentRegistryEntry
import io.papermc.paper.registry.data.SoundEventRegistryEntry
import io.papermc.paper.registry.event.RegistryEvents
import org.bukkit.JukeboxSong
import org.bukkit.MusicInstrument
import org.bukkit.Sound
import org.bukkit.inventory.meta.trim.TrimMaterial
import org.bukkit.inventory.meta.trim.TrimPattern
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.ContentAdapter
import studio.sculk.registry.InstrumentSpec
import studio.sculk.registry.JukeboxSongSpec
import studio.sculk.registry.SoundEventRef
import studio.sculk.registry.TrimMaterialSpec
import studio.sculk.registry.TrimPatternSpec
import studio.sculk.registry.composeRegistry
import java.util.function.Consumer

/**
 * Jukebox songs and instruments (1.21.11 anchor), trims (26.2) and instrument durability (26.3).
 * Instantiated by name; each method runs only where the caller probed its registry.
 */
internal class ModernContentAdapter : ContentAdapter {
    override fun jukeboxSong(context: BootstrapContext, key: TypedKey<JukeboxSong>, spec: JukeboxSongSpec) {
        context.composeRegistry(RegistryEvents.JUKEBOX_SONG) { registry ->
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
        context.composeRegistry(RegistryEvents.INSTRUMENT) { registry ->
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
        context.composeRegistry(RegistryEvents.TRIM_MATERIAL) { registry ->
            registry.register(key) { builder -> builder.paletteId(spec.palette).description(spec.description) }
        }
    }

    override fun trimPattern(context: BootstrapContext, key: TypedKey<TrimPattern>, spec: TrimPatternSpec) {
        context.composeRegistry(RegistryEvents.TRIM_PATTERN) { registry ->
            registry.register(key) { builder -> builder.assetId(spec.assetId).description(spec.description).decal(spec.decal) }
        }
    }

    private val durability: Boolean =
        InstrumentRegistryEntry.Builder::class.java.methods.any { it.name == "durabilityDamage" }

    private fun custom(sound: SoundEventRef.Custom): Consumer<RegistryBuilderFactory<Sound, out SoundEventRegistryEntry.Builder>> =
        Consumer { factory -> factory.empty().location(sound.location).fixedRange(sound.fixedRange) }
}
