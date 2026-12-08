@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import org.bukkit.entity.LivingEntity
import org.bukkit.potion.PotionEffect
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.registry.Registries
import studio.sculk.registry.RegistryNames
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * [StatusEffect]s as configuration writes them: `speed 30s 2`, `INCREASE_DAMAGE, 60, 1`,
 * `night_vision infinite hidden`. A name, a duration, then optionally a level and flags.
 *
 * The duration is `30s`, `2m`, `1h`, `100t` (ticks) or `infinite`; a bare number is seconds, as
 * XSeries' XPotion reads it. The level counts from 1, as players see it (`2` or `II` is Speed II,
 * amplifier 1). Flags: `ambient` (a beacon's fainter particles), `hidden` (no particles) and
 * `no-icon`. Tokens are separated by spaces or commas.
 */
@SculkExperimental
public object StatusEffects {
    private val ROMAN = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

    /**
     * The effect [text] describes, or an [SculkFailure.InvalidInput] naming the part that is wrong.
     * Names go through `Registries.parse`, so Bukkit's `INCREASE_DAMAGE` and `SLOW` and close
     * misspellings with a suggestion all work; it reads the server's registry, so a server must be running.
     */
    public fun parse(text: String): SculkResult<StatusEffect> = parse(text) { Registries.names(RegistryKey.MOB_EFFECT) }

    internal fun parse(text: String, names: () -> RegistryNames): SculkResult<StatusEffect> {
        val tokens = text.split(',', ' ', '\t').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return invalid(text, "an effect such as speed", "nothing")
        val type = when (val resolved = names().resolve(tokens.first())) {
            is SculkResult.Success -> resolved.value
            is SculkFailure -> return resolved
        }
        val rest = tokens.drop(1)
        val duration =
            rest.firstOrNull()?.let(::duration)
                ?: return invalid(text, "a duration such as 30s, 2m, 100t or infinite", rest.firstOrNull() ?: "nothing")
        var level = 1
        var ambient = false
        var particles = true
        var icon = true
        rest.drop(1).forEachIndexed { index, token ->
            val lower = token.lowercase(Locale.ROOT)
            when {
                lower == "ambient" -> ambient = true

                lower == "hidden" || lower == "no-particles" -> particles = false

                lower == "no-icon" -> icon = false

                index == 0 ->
                    level =
                        level(token) ?: return invalid(text, "a level from 1 to 256, or ambient, hidden or no-icon", "'$token'")

                else -> return invalid(text, "ambient, hidden or no-icon", "'$token'")
            }
        }
        return SculkResult.success(StatusEffect(type, duration, level - 1, ambient, particles, icon))
    }

    /** [effect] as [parse] reads it back, such as `minecraft:speed 30s 2 hidden`. */
    public fun write(effect: StatusEffect): String = buildString {
        append(effect.type.asString()).append(' ')
        val ticks = effect.ticks
        append(
            when {
                ticks < 0 -> "infinite"
                ticks % TICKS_PER_SECOND == 0 -> "${ticks / TICKS_PER_SECOND}s"
                else -> "${ticks}t"
            },
        )
        if (effect.amplifier > 0) append(' ').append(effect.amplifier + 1)
        if (effect.ambient) append(" ambient")
        if (!effect.particles) append(" hidden")
        if (!effect.icon) append(" no-icon")
    }

    /**
     * Gives [effect] to [entity], replacing an effect of the same type, as `/effect give` does. Call on
     * the thread that owns [entity]: its region thread on Folia, the main thread on Paper. An
     * [SculkFailure.InvalidInput] when this server has no effect of that type.
     */
    public fun give(entity: LivingEntity, effect: StatusEffect): SculkResult<Unit> {
        val potion = toPotionEffect(effect) ?: return SculkFailure.InvalidInput(
            "status effect",
            "an effect this server has",
            "'${effect.type.asString()}'",
            hint = "Effects added in a newer Minecraft version are missing on older servers.",
        )
        entity.addPotionEffect(potion)
        return SculkResult.success(Unit)
    }

    /** [effect] as Bukkit's potion effect, or null when this server has no effect of its type. */
    internal fun toPotionEffect(effect: StatusEffect): PotionEffect? {
        val type = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(effect.type) ?: return null
        return PotionEffect(type, effect.ticks, effect.amplifier, effect.ambient, effect.particles, effect.icon)
    }

    private fun duration(token: String): Duration? {
        val lower = token.lowercase(Locale.ROOT)
        if (lower == "infinite" || lower == "inf" || lower == "forever") return Duration.INFINITE
        val number = lower.trimEnd('s', 'm', 'h', 't').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
        val duration = when (lower.last()) {
            't' -> (number * StatusEffect.TICK_MS).milliseconds
            'm' -> number.minutes
            'h' -> number.hours
            else -> number.seconds
        }
        return duration.takeIf {
            it.inWholeMilliseconds >= StatusEffect.TICK_MS &&
                it.inWholeMilliseconds / StatusEffect.TICK_MS <= Int.MAX_VALUE
        }
    }

    private fun level(token: String): Int? {
        val level = token.toIntOrNull() ?: (ROMAN.indexOf(token.uppercase(Locale.ROOT)) + 1).takeIf { it > 0 }
        return level?.takeIf { it in 1..StatusEffect.MAX_AMPLIFIER + 1 }
    }

    private fun invalid(text: String, expected: String, received: String): SculkFailure =
        SculkFailure.InvalidInput("status effect '${text.trim()}'", expected, received)

    private const val TICKS_PER_SECOND = 20
}

/** Gives [effect] to this entity; see [StatusEffects.give]. Call on the thread that owns this entity. */
@SculkExperimental
public fun LivingEntity.give(effect: StatusEffect): SculkResult<Unit> = StatusEffects.give(this, effect)
