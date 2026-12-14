@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text
import kotlin.time.Duration
import net.kyori.adventure.bossbar.BossBar as AdventureBossBar

/**
 * The [Countdowns] of [runtime]'s plugin: made on the first call, the same instance on every later
 * one, and closed with the runtime. Templates render with [text], `Text.DEFAULT` unless the first call
 * gave one; a later call naming a different one throws [IllegalStateException].
 */
@SculkExperimental
public fun Countdowns(runtime: PaperRuntime, text: Text? = null): Countdowns {
    val countdowns = runtime.service(PaperCountdowns::class) {
        PaperCountdowns(runtime.events, runtime.ownerTasks, text ?: Text.DEFAULT, actionBarLanes(runtime))
    }
    requireSameOption("Countdowns", "text", text, countdowns.text)
    return countdowns
}

/**
 * Visible waits: a warmup a player must stand still through before a teleport, and a countdown an
 * audience watches before a game starts. Both suspend the caller until they end and say how they
 * ended; cancelling the calling coroutine ends them too, and throws as cancellation does. What they
 * showed is taken down when they end. `FakeCountdowns` in the `testing` package runs the same timing
 * without a server.
 */
@SculkExperimental
public interface Countdowns {
    /**
     * Counts [duration] down for [player] on the player's own thread, showing the seconds left with
     * [show], and returns [WarmupResult.Completed] when it ran out or [WarmupResult.Cancelled] with the
     * first cause in [cancelOn] that happened first. Moving means stepping into another block: turning
     * the head and shifting within the block do not count. Leaving the server, a second warmup for the
     * same player and [scope] closing always end it. A duration of zero or less completes at once.
     *
     * ```kotlin
     * when (val warmup = countdowns.warmup(player, 5.seconds)) {
     *     WarmupResult.Completed -> player.teleportTo(home)
     *     is WarmupResult.Cancelled -> fail("<danger>Teleport cancelled: <cause>.", "cause" to warmup.cause.description)
     * }
     * ```
     */
    public suspend fun warmup(
        player: Player,
        duration: Duration,
        cancelOn: Set<WarmupCancel> = WarmupCancel.DEFAULT,
        show: TimerDisplay = TimerDisplay.ActionBar(),
        scope: SculkScope? = null,
    ): WarmupResult

    /**
     * Counts [duration] down to everyone [audience] returns, read again each second so players who join
     * or leave it are shown or cleared, showing the seconds left with [show] and playing [sound] each
     * second. Runs on the global thread, where [audience] and [cancelWhen] are called, and draws on
     * each player's own thread. Returns [CountdownResult.Completed] when it ran out, or
     * [CountdownResult.Cancelled] when [cancelWhen] held at a tick or [scope] closed.
     *
     * ```kotlin
     * val start = countdowns.countdown(10.seconds, cancelWhen = { arena.players.size < 2 }) { arena.players }
     * if (start == CountdownResult.Completed) arena.begin()
     * ```
     */
    public suspend fun countdown(
        duration: Duration,
        show: TimerDisplay = TimerDisplay.Title(),
        sound: Sound? = TICK_SOUND,
        cancelWhen: () -> Boolean = { false },
        scope: SculkScope? = null,
        audience: () -> Collection<Player>,
    ): CountdownResult

    @SculkExperimental
    public companion object {
        /** The tick [countdown] plays each second unless told otherwise: a note block hat. */
        public val TICK_SOUND: Sound = Sound.sound(Key.key("block.note_block.hat"), Sound.Source.MASTER, 1f, 1f)
    }
}

/**
 * What ends a warmup early. [MOVE], [DAMAGE] and [ATTACK] count only when the warmup lists them;
 * [QUIT], [REPLACED] and [SCOPE_CLOSED] always end it.
 */
@SculkExperimental
public enum class WarmupCancel(
    /** How a message says it, as in "Teleport cancelled: you moved". */
    public val description: String,
) {
    /** The player stepped into another block. */
    MOVE("you moved"),

    /** The player took damage. */
    DAMAGE("you took damage"),

    /** The player dealt damage, in melee or with a projectile they shot. */
    ATTACK("you attacked"),

    /** The player left the server. */
    QUIT("you left"),

    /** A second warmup started for the same player. */
    REPLACED("another one started"),

    /** The scope the warmup was given closed. */
    SCOPE_CLOSED("it was called off"),
    ;

    @SculkExperimental
    public companion object {
        /** What a teleport warmup usually cancels on: moving and taking damage. */
        public val DEFAULT: Set<WarmupCancel> = setOf(MOVE, DAMAGE)
    }
}

/** How a warmup ended. */
@SculkExperimental
public sealed interface WarmupResult {
    /** The whole duration ran out. */
    @SculkExperimental
    public data object Completed : WarmupResult

    /** It ended early because of [cause]. */
    @SculkExperimental
    public data class Cancelled(public val cause: WarmupCancel) : WarmupResult
}

/** What ends a countdown early. */
@SculkExperimental
public enum class CountdownCancel {
    /** Its `cancelWhen` held. */
    CONDITION,

    /** The scope it was given closed. */
    SCOPE_CLOSED,
}

/** How a countdown ended. */
@SculkExperimental
public sealed interface CountdownResult {
    /** The whole duration ran out. */
    @SculkExperimental
    public data object Completed : CountdownResult

    /** It ended early because of [cause]. */
    @SculkExperimental
    public data class Cancelled(public val cause: CountdownCancel) : CountdownResult
}

/**
 * Where a warmup or countdown shows the time left. Templates are trusted MiniMessage; `<seconds>` is
 * the whole seconds left, rounded up, and [values] enter as further placeholders, never as markup.
 */
@SculkExperimental
public sealed interface TimerDisplay {
    /** Further placeholders for the templates, such as the name of the home being teleported to. */
    public val values: Map<String, Any?>

    /** Shows nothing. */
    @SculkExperimental
    public data object None : TimerDisplay {
        override val values: Map<String, Any?> get() = emptyMap()
    }

    /** [text] in the action bar, redrawn each second. */
    @SculkExperimental
    public data class ActionBar(
        public val text: String = "<muted>Hold still: <primary><seconds>s",
        override val values: Map<String, Any?> = emptyMap(),
    ) : TimerDisplay

    /** A boss bar titled [text] that empties as the time runs out. */
    @SculkExperimental
    public data class BossBar(
        public val text: String = "<muted>Hold still: <primary><seconds>s",
        public val color: AdventureBossBar.Color = AdventureBossBar.Color.WHITE,
        public val overlay: AdventureBossBar.Overlay = AdventureBossBar.Overlay.PROGRESS,
        override val values: Map<String, Any?> = emptyMap(),
    ) : TimerDisplay

    /** [title] and [subtitle] in the middle of the screen, shown afresh each second. */
    @SculkExperimental
    public data class Title(
        public val title: String = "<primary><seconds>",
        public val subtitle: String = "",
        override val values: Map<String, Any?> = emptyMap(),
    ) : TimerDisplay
}
