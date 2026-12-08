@file:OptIn(SculkExperimental::class)

package studio.sculk.effect

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.Location
import org.bukkit.SoundCategory
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/**
 * Sends a [SoundStep] to one listener, on the thread that owns the listener. A step without a range
 * goes through Adventure. A ranged one is an inline sound event carrying the range on Paper 26.4
 * (`Sound.create`, by reflection as main code compiles against 1.21.4), and elsewhere an Adventure
 * sound at the volume that reaches as far, since the client clamps loudness to 1.
 */
internal object RangedSounds {
    // Sound.create(Key, Float) exists from Paper 26.4.
    private val create: MethodHandle? by lazy {
        runCatching {
            MethodHandles.publicLookup().findStatic(
                org.bukkit.Sound::class.java,
                "create",
                MethodType.methodType(org.bukkit.Sound::class.java, Key::class.java, Float::class.javaObjectType),
            )
        }.getOrNull()
    }

    fun at(listener: Player, step: SoundStep, at: Location) {
        val range = step.range
        val inline = range?.let { inline(step, it) }
        when {
            inline != null -> listener.playSound(at, inline, category(step.sound), step.sound.volume(), step.sound.pitch())
            range != null -> listener.playSound(carrying(step.sound, range), at.x, at.y, at.z)
            else -> listener.playSound(step.sound, at.x, at.y, at.z)
        }
    }

    fun following(listener: Player, step: SoundStep, entity: Entity) {
        val range = step.range
        val inline = range?.let { inline(step, it) }
        val sound = if (range != null) carrying(step.sound, range) else step.sound
        when {
            inline != null -> listener.playSound(entity, inline, category(step.sound), step.sound.volume(), step.sound.pitch())
            listener === entity -> listener.playSound(sound, Sound.Emitter.self())
            else -> listener.playSound(sound, entity)
        }
    }

    private fun inline(step: SoundStep, range: Float): org.bukkit.Sound? =
        create?.invokeWithArguments(step.sound.name(), range) as org.bukkit.Sound?

    private fun carrying(sound: Sound, range: Float): Sound =
        Sound.sound(sound).volume(maxOf(sound.volume(), range / SoundStep.AUDIBLE_BLOCKS.toFloat())).build()

    // Bukkit names three sources in the plural: RECORDS, BLOCKS and PLAYERS.
    private fun category(sound: Sound): SoundCategory = SoundCategory.entries.firstOrNull {
        it.name == sound.source().name || it.name == sound.source().name + "S"
    } ?: SoundCategory.MASTER
}
