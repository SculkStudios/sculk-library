@file:OptIn(SculkExperimental::class)

package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import net.kyori.adventure.key.Key
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * Registers the world clock [key] while the server starts, from a `PluginBootstrap` as
 * [registerEnchantment] describes: a tick counter every world keeps for itself, saved with the world,
 * which `WorldTime` in `sculk-world` reads, pauses, speeds up and sets once the world loads. No
 * dimension follows it, so it changes nothing in the world unless a timeline drives something by it.
 *
 * Servers whose API has no clocks (before Paper 26.3, and Folia 26.3) return
 * [SculkFailure.UnsupportedCapability]; [SculkFailure.InvalidInput] for a key in the `minecraft`
 * namespace. Throws [IllegalArgumentException] when this plugin already registered [key].
 */
@SculkExperimental
public fun BootstrapContext.registerWorldClock(key: Key): SculkResult<Key> {
    val adapter = RegistryContent.modern("WORLD_CLOCK") ?: return RegistryContent.unsupported("Custom world clocks")
    return RegistryContent.claim(this, Key.key(Key.MINECRAFT_NAMESPACE, "world_clock"), key) { key.also { adapter.worldClock(this, it) } }
}

/**
 * Registers [spec] as the timeline [key]; see [registerWorldClock] for when and how. Its markers name
 * moments of its clock, which `/time set` accepts by key where [TimeMarker.showInCommands] is set.
 * Paper's builder has no attribute tracks, so a registered timeline changes no sky, spawning or
 * schedule: those still come from datapacks.
 */
@SculkExperimental
public fun BootstrapContext.registerTimeline(key: Key, spec: TimelineSpec): SculkResult<Key> {
    val adapter = RegistryContent.modern("TIMELINE") ?: return RegistryContent.unsupported("Custom timelines")
    return RegistryContent.claim(this, Key.key(Key.MINECRAFT_NAMESPACE, "timeline"), key) { key.also { adapter.timeline(this, it, spec) } }
}

/** A named moment [ticks] into a timeline's period; [showInCommands] offers it to `/time set`. */
@SculkExperimental
public class TimeMarker(public val ticks: Int, public val showInCommands: Boolean = true) {
    init {
        require(ticks >= 0) { "A time marker is never before the start of its period, but was $ticks." }
    }

    override fun equals(other: Any?): Boolean = other is TimeMarker && other.ticks == ticks && other.showInCommands == showInCommands

    override fun hashCode(): Int = ticks * 31 + showInCommands.hashCode()

    override fun toString(): String = "TimeMarker($ticks, showInCommands=$showInCommands)"
}

/**
 * A timeline registered with [registerTimeline]: it follows [clock], a vanilla clock or one
 * registered with [registerWorldClock], and repeats every [periodTicks], or never when that is null.
 * Every marker falls inside the period.
 */
@SculkExperimental
public class TimelineSpec(
    public val clock: Key,
    public val periodTicks: Int? = null,
    public val markers: Map<Key, TimeMarker> = emptyMap(),
) {
    init {
        require(periodTicks == null || periodTicks > 0) { "A timeline's period is positive, but was $periodTicks." }
        val outside = periodTicks?.let { period -> markers.filterValues { it.ticks >= period }.keys }.orEmpty()
        require(outside.isEmpty()) { "Time markers ${outside.map(Key::asString)} fall outside the $periodTicks tick period." }
    }

    override fun equals(other: Any?): Boolean =
        other is TimelineSpec && other.clock == clock && other.periodTicks == periodTicks && other.markers == markers

    override fun hashCode(): Int = (clock.hashCode() * 31 + (periodTicks ?: 0)) * 31 + markers.hashCode()

    override fun toString(): String = "TimelineSpec(clock=${clock.asString()}, period=${periodTicks ?: "none"}, markers=$markers)"
}
