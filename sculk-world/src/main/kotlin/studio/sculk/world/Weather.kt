package studio.sculk.world

import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.withGlobal
import studio.sculk.paper.withRegion
import kotlin.time.Duration

/** A world's weather, as `/weather` sets it. */
@SculkExperimental
public enum class WorldWeather {
    CLEAR,
    RAIN,
    THUNDER,
}

/**
 * A world's weather (ADR-0034's global state): writes run on the global region, which ticks it,
 * and reads on any thread. For one player's sky, see [PlayerViews.weather].
 */
@SculkExperimental
public object Weathers {
    private const val TICK_MILLIS = 50L

    /** [world]'s weather now. Any thread. */
    public fun get(world: World): WorldWeather = when {
        world.isThundering && world.hasStorm() -> WorldWeather.THUNDER
        world.hasStorm() -> WorldWeather.RAIN
        else -> WorldWeather.CLEAR
    }

    /**
     * Sets [world]'s weather from any thread of a Sculk scope, on the global region, for [duration],
     * after which Minecraft's cycle goes on, capped at the longest it counts in ticks; null lets
     * Minecraft choose how long, as `/weather` does.
     * Returns the weather afterwards, which a plugin cancelling `WeatherChangeEvent` may have kept.
     */
    public suspend fun set(world: World, weather: WorldWeather, duration: Duration? = null): SculkResult<WorldWeather> =
        withGlobal { setNow(world, weather, duration) }

    /**
     * As [set], on the calling thread, which must be the global region; anywhere else this throws
     * `WrongContextException`. [SculkFailure.InvalidInput] for a duration that is not positive.
     */
    public fun setNow(world: World, weather: WorldWeather, duration: Duration? = null): SculkResult<WorldWeather> {
        if (duration != null && !duration.isPositive()) {
            return SculkFailure.InvalidInput("weather duration", "a positive duration", duration.toString())
        }
        requireGlobal("Changing the weather")
        val ticks = duration?.let { (it.inWholeMilliseconds / TICK_MILLIS).coerceIn(1, Int.MAX_VALUE.toLong()).toInt() }
        when (weather) {
            WorldWeather.CLEAR -> {
                world.setStorm(false)
                world.isThundering = false
                ticks?.let { world.clearWeatherDuration = it }
            }

            WorldWeather.RAIN, WorldWeather.THUNDER -> {
                world.setStorm(true)
                world.isThundering = weather == WorldWeather.THUNDER
                ticks?.let {
                    world.weatherDuration = it
                    world.thunderDuration = it
                }
            }
        }
        return SculkResult.success(get(world))
    }
}

/**
 * Explosions anywhere from any thread of a Sculk scope: each runs on the region that owns its
 * location, so it is safe on Folia and Canvas without a scheduler call.
 */
@SculkExperimental
public object Explosions {
    /**
     * Explodes at [at] with [power] (TNT is 4), setting fires when [fire] and breaking blocks when
     * [breakBlocks], caused by [source] when not null, so protection plugins and death messages name
     * it. Returns false when a plugin cancelled it. Throws [IllegalArgumentException] for a location
     * without a world or a [power] that is negative or not finite.
     * Call from a coroutine on any thread: the explosion runs on the region that owns [at], and the caller
     * resumes in its own context.
     */
    public suspend fun explode(
        at: Location,
        power: Float,
        fire: Boolean = false,
        breakBlocks: Boolean = true,
        source: Entity? = null,
    ): Boolean {
        require(power.isFinite() && power >= 0f) { "An explosion's power is zero or more, but was $power." }
        val world = requireNotNull(at.world) { "An explosion needs a location in a world." }
        return withRegion(at) { world.createExplosion(at, power, fire, breakBlocks, source) }
    }
}
