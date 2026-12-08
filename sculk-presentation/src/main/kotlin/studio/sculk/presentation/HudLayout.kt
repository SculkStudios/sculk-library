@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.format.Style
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable

/**
 * When a surface renders again. Every surface also renders when it first shows and when its
 * condition shows it again, and nothing is sent when a render comes out the same as what was sent.
 */
@SculkStable
public sealed class Update {
    /**
     * When a placeholder the surface used signals a change (ADR-0026), never on a timer of its own;
     * an action bar also renders each time it is resent, every two seconds, as the client fades it.
     */
    @SculkStable
    public data object OnChange : Update()

    /** Every [ticks] ticks, and on placeholder changes too. */
    @SculkStable
    public class Every(public val ticks: Long) : Update() {
        init {
            require(ticks > 0) { "an update interval is at least one tick" }
        }

        override fun equals(other: Any?): Boolean = other is Every && other.ticks == ticks

        override fun hashCode(): Int = ticks.hashCode()

        override fun toString(): String = "Every($ticks ticks)"
    }

    /**
     * Only when the plugin calls `PlayerHud.refresh`; placeholder changes do not redraw it, and an
     * action bar is resent as it was last rendered.
     */
    @SculkStable
    public data object Manual : Update()
}

/**
 * One part of a HUD. Templates are MiniMessage rendered with the `Huds` theme and placeholders;
 * [showWhen], if set, is checked on the player's thread at least once a second and hides the
 * surface while it is false.
 */
@SculkStable
public sealed class Surface(public val update: Update, internal val showWhen: ((Player) -> Boolean)?) {
    /** The line above the hotbar. Resent every two seconds while shown, because the client fades it. */
    @SculkStable
    public class ActionBar(public val text: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) :
        Surface(update, showWhen)

    /** A boss bar; [id] tells a HUD's bars apart. [progress], from 0 to 1, is read on each render. */
    @SculkStable
    public class Bar(
        public val id: String,
        public val title: String,
        public val color: BossBar.Color = BossBar.Color.PURPLE,
        public val overlay: BossBar.Overlay = BossBar.Overlay.PROGRESS,
        internal val progress: ((Player) -> Float)? = null,
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) : Surface(update, showWhen)

    /** The tab list's header and footer. */
    @SculkStable
    public class TabList(
        public val header: String,
        public val footer: String,
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) : Surface(update, showWhen)

    /**
     * The scoreboard sidebar: a [title] and up to fifteen [lines], top first, without score numbers.
     * It needs the player's scoreboard, which Folia does not offer (ADR-0023).
     */
    @SculkStable
    public class Sidebar private constructor(
        public val title: String,
        lines: List<String>,
        numbers: List<String?>,
        /** The style of the score numbers, counting down to 1 at the bottom line, or null for none. */
        @property:SculkExperimental
        public val numberStyle: Style?,
        /** How the lines line up with each other. */
        @property:SculkExperimental
        public val align: SidebarAlign,
        update: Update,
        showWhen: ((Player) -> Boolean)?,
        @Suppress("UNUSED_PARAMETER") primary: Unit,
    ) : Surface(update, showWhen) {
        public constructor(
            title: String,
            lines: List<String>,
            update: Update = Update.OnChange,
            showWhen: ((Player) -> Boolean)? = null,
        ) : this(title, lines, emptyList(), null, SidebarAlign.LEFT, update, showWhen, Unit)

        /**
         * A sidebar of [lines], each with the text at its right, if any, in place of its score number; a line
         * without one shows its score number in [numberStyle], or nothing when that is null. Number formats need a
         * 1.20.3 or later client; an older one shows every line's plain score number.
         */
        @SculkExperimental
        public constructor(
            title: String,
            lines: List<SidebarLine>,
            numberStyle: Style?,
            align: SidebarAlign,
            update: Update = Update.OnChange,
            showWhen: ((Player) -> Boolean)? = null,
        ) : this(title, lines.map { it.text }, lines.map { it.number }, numberStyle, align, update, showWhen, Unit)

        public val lines: List<String> = lines.toList()

        /** The template at the right of each line, top first, or null where the line shows its score number. */
        @SculkExperimental
        public val numbers: List<String?> = numbers.toList()

        init {
            require(lines.size <= MAX_LINES) { "a sidebar shows at most $MAX_LINES lines, not ${lines.size}" }
        }

        @SculkStable
        public companion object {
            public const val MAX_LINES: Int = 15
        }
    }

    /**
     * What every other player sees before and after this player's name, above their head and in
     * the tab list. Rendered for this player, so with the server's scoreboards all viewers see the
     * same text; with `HudBoards` that draw per viewer, relational placeholders render for each
     * viewer. Yields while another plugin has this player in a team; without boards, needs
     * scoreboards, which Folia does not offer.
     */
    @SculkStable
    public class Nametag(
        public val prefix: String = "",
        public val suffix: String = "",
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) : Surface(update, showWhen)

    /**
     * The line every other player sees under this player's name. Rendered for this player, or per
     * viewer as for [Nametag]; yields while another plugin's objective holds the below-name slot;
     * without boards, needs scoreboards.
     */
    @SculkStable
    public class BelowName(public val text: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) :
        Surface(update, showWhen)
}

/** One sidebar line: [text], and [number], a template shown at the line's right in place of its score number. */
@SculkExperimental
public data class SidebarLine(public val text: String, public val number: String? = null)

/**
 * How sidebar lines line up. The client draws every line from the left edge, so [CENTER] and [RIGHT] pad each
 * line with spaces measured in the default font's widths; a line in another font, or with characters outside
 * Latin-1, lines up only roughly.
 */
@SculkExperimental
public enum class SidebarAlign { LEFT, CENTER, RIGHT }

/**
 * What a player's HUD shows: at most one action bar, tab list, sidebar, nametag and below-name line,
 * and any number of boss bars with distinct ids.
 *
 * ```kotlin
 * val layout = hud {
 *     actionBar("<muted>Balance: <value><economy_balance>")
 *     sidebar("<primary>Sculk Network", "Online: <server_online>", "Rank: <player_rank>")
 *     tabList(header = "<primary>Sculk Network", footer = "<muted>play.sculk.studio")
 *     bar("event", "<warning>Event ends in <event_left>", progress = { event.progress() }, update = Update.Every(20))
 * }
 * huds.show(player, layout)
 * ```
 */
@SculkStable
public class HudLayout internal constructor(
    surfaces: List<Surface>,
    /** The animations a template shows as `<name>`, by name. */
    @property:SculkExperimental
    public val animations: Map<String, HudAnimation> = emptyMap(),
) {
    public val surfaces: List<Surface> = surfaces.toList()

    init {
        listOf(
            Surface.ActionBar::class,
            Surface.TabList::class,
            Surface.Sidebar::class,
            Surface.Nametag::class,
            Surface.BelowName::class,
        ).forEach { kind ->
            require(surfaces.count { kind.isInstance(it) } <= 1) { "a HUD shows one ${kind.simpleName} at most" }
        }
        val bars = surfaces.filterIsInstance<Surface.Bar>().map { it.id }
        require(bars.distinct().size == bars.size) { "boss bar ids must differ" }
    }
}

/** Builds a [HudLayout]; see [hud]. */
@SculkStable
public class HudBuilder internal constructor() {
    private val surfaces = mutableListOf<Surface>()
    private val animations = linkedMapOf<String, HudAnimation>()

    /**
     * Shows [frames] in turn wherever a template of this HUD has `<name>`, each for [everyTicks] ticks:
     * a spinner, a scrolling title or a colour cycle. Throws [IllegalArgumentException] for a name that
     * is not lower-case letters, digits and underscores, or one already declared.
     */
    @SculkExperimental
    public fun animation(name: String, everyTicks: Long, vararg frames: String) {
        require(ANIMATION_NAME.matches(name)) { "an animation name is lower-case letters, digits and underscores, not '$name'" }
        require(name !in animations) { "the animation '$name' is declared twice" }
        animations[name] = HudAnimation(frames.toList(), everyTicks)
    }

    /** Adds [surface] as built. */
    public fun surface(surface: Surface) {
        surfaces += surface
    }

    /** Adds the line above the hotbar; see [Surface.ActionBar]. */
    public fun actionBar(text: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) {
        surface(Surface.ActionBar(text, update, showWhen))
    }

    /** Adds a boss bar, told apart from the HUD's others by [id]; see [Surface.Bar]. */
    public fun bar(
        id: String,
        title: String,
        color: BossBar.Color = BossBar.Color.PURPLE,
        overlay: BossBar.Overlay = BossBar.Overlay.PROGRESS,
        progress: ((Player) -> Float)? = null,
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) {
        surface(Surface.Bar(id, title, color, overlay, progress, update, showWhen))
    }

    /** Adds the tab list's header and footer; see [Surface.TabList]. */
    public fun tabList(header: String, footer: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) {
        surface(Surface.TabList(header, footer, update, showWhen))
    }

    /** Adds the scoreboard sidebar, [lines] top first; see [Surface.Sidebar]. */
    public fun sidebar(title: String, vararg lines: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) {
        surface(Surface.Sidebar(title, lines.toList(), update, showWhen))
    }

    /**
     * Adds the scoreboard sidebar, [lines] top first, each with the text at its right in place of its score
     * number, and the score numbers of the others in [numberStyle], or none; see [Surface.Sidebar].
     *
     * ```kotlin
     * sidebar(
     *     "<primary>Sculk",
     *     listOf(SidebarLine("Kills", "<value><player_kills>"), SidebarLine("Deaths", "<value><player_deaths>")),
     *     align = SidebarAlign.CENTER,
     * )
     * ```
     */
    @SculkExperimental
    public fun sidebar(
        title: String,
        lines: List<SidebarLine>,
        numberStyle: Style? = null,
        align: SidebarAlign = SidebarAlign.LEFT,
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) {
        surface(Surface.Sidebar(title, lines, numberStyle, align, update, showWhen))
    }

    /** Adds what others see around this player's name; see [Surface.Nametag]. */
    public fun nametag(
        prefix: String = "",
        suffix: String = "",
        update: Update = Update.OnChange,
        showWhen: ((Player) -> Boolean)? = null,
    ) {
        surface(Surface.Nametag(prefix, suffix, update, showWhen))
    }

    /** Adds the line others see under this player's name; see [Surface.BelowName]. */
    public fun belowName(text: String, update: Update = Update.OnChange, showWhen: ((Player) -> Boolean)? = null) {
        surface(Surface.BelowName(text, update, showWhen))
    }

    internal fun build(): HudLayout = HudLayout(surfaces, animations.toMap())

    private companion object {
        val ANIMATION_NAME = Regex("[a-z0-9_]{1,32}")
    }
}

/** Declares a [HudLayout]. */
@SculkStable
public fun hud(build: HudBuilder.() -> Unit): HudLayout = HudBuilder().apply(build).build()
