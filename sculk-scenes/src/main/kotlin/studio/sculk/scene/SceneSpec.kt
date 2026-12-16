package studio.sculk.scene

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import org.bukkit.Color
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.text.TagNames
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * How any display draws, whatever it shows. [interpolationTicks] is how long the client takes to
 * slide to a new [transform], starting [interpolationDelayTicks] after it arrives; zero snaps.
 * [viewRange] scales the distance the display is drawn from, 1 being Minecraft's default.
 * [shadowRadius] is the shadow's radius in blocks (0, the default, draws none, at most 64) and
 * [shadowStrength] its opacity from 0 to 1. A [glowColor] makes the display glow with that outline
 * colour instead of its team's; null draws no glow.
 */
@SculkExperimental
public data class DisplayOptions(
    public val transform: Transform = Transform.IDENTITY,
    public val billboard: Display.Billboard = Display.Billboard.FIXED,
    /** Block and sky light, each 0 to 15; null lights the display from the world around it. */
    public val brightness: Display.Brightness? = null,
    public val viewRange: Float = 1f,
    public val interpolationTicks: Int = 0,
    public val interpolationDelayTicks: Int = 0,
    public val shadowRadius: Float = 0f,
    public val shadowStrength: Float = 1f,
    public val glowColor: Color? = null,
) {
    init {
        require(shadowRadius.isFinite() && shadowRadius in 0f..MAX_SHADOW_RADIUS) { "a shadow radius is 0 to 64, not $shadowRadius" }
        require(shadowStrength.isFinite() && shadowStrength in 0f..1f) { "a shadow strength is 0 to 1, not $shadowStrength" }
        require(viewRange.isFinite() && viewRange >= 0f) { "a view range is zero or more, not $viewRange" }
        require(interpolationTicks >= 0) { "interpolation lasts zero ticks or more, not $interpolationTicks" }
        require(interpolationDelayTicks >= 0) { "an interpolation delay is zero ticks or more, not $interpolationDelayTicks" }
    }

    private companion object {
        // Minecraft clamps a display's shadow radius to 64 blocks.
        const val MAX_SHADOW_RADIUS = 64f
    }
}

/**
 * How a text display draws its text. A null [background] is Minecraft's translucent default; a
 * colour with zero alpha removes it. [lineWidth] is in pixels, after which the client wraps.
 */
@SculkExperimental
public data class TextStyle(
    public val background: Color? = null,
    public val shadow: Boolean = false,
    public val seeThrough: Boolean = false,
    public val alignment: TextDisplay.TextAlignment = TextDisplay.TextAlignment.CENTER,
    public val lineWidth: Int = DEFAULT_LINE_WIDTH,
) {
    init {
        require(lineWidth > 0) { "a line is at least one pixel wide, not $lineWidth" }
    }

    @SculkExperimental
    public companion object {
        /** Minecraft's default wrap width. */
        public const val DEFAULT_LINE_WIDTH: Int = 200
    }
}

/**
 * One display in a scene, told apart from the others by [id]: lower-case letters, digits, `_`, `-`
 * and `.`, at most 64 characters. A node with the same id in a later spec is the same display.
 */
@SculkExperimental
public sealed class SceneNode {
    public abstract val id: String
    public abstract val display: DisplayOptions

    internal abstract fun withDisplay(display: DisplayOptions): SceneNode

    internal companion object {
        private val ID = Regex("[a-z0-9_.-]{1,64}")

        fun requireId(id: String) {
            require(ID.matches(id)) { "a node id is 1 to 64 of a-z, 0-9, '_', '-' and '.', not '$id'" }
        }
    }
}

/**
 * A text display. [text] is a trusted MiniMessage template; values reach it only as placeholders: this node's own
 * [values], which `<key>` shows as built and which win over a placeholder of the same name, and the scenes' placeholders.
 * Shared text is rendered once for every viewer; with [perViewer] each viewer gets their own
 * rendering: one entity per chosen viewer for `Visibility.only`, or for everyone one shared entity
 * whose text is rewritten per viewer by a [ViewerTexts] such as `sculk-scenes-packets`.
 */
@SculkExperimental
public data class TextNode(
    override val id: String,
    public val text: String,
    public val style: TextStyle = TextStyle(),
    override val display: DisplayOptions = DisplayOptions(billboard = Display.Billboard.CENTER),
    public val perViewer: Boolean = false,
    public val values: Map<String, Component> = emptyMap(),
) : SceneNode() {
    init {
        SceneNode.requireId(id)
        values.keys.forEach { TagNames.requireValid(it, "A text value's key") }
    }

    override fun withDisplay(display: DisplayOptions): SceneNode = copy(display = display)
}

/** An item display showing [item], posed as [itemTransform] says an item is held or placed. */
@SculkExperimental
public data class ItemNode(
    override val id: String,
    public val item: ItemSpec,
    public val itemTransform: ItemDisplay.ItemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE,
    override val display: DisplayOptions = DisplayOptions(),
) : SceneNode() {
    init {
        SceneNode.requireId(id)
    }

    override fun withDisplay(display: DisplayOptions): SceneNode = copy(display = display)
}

/**
 * A block display. The block is kept as its [state] string, such as `minecraft:oak_stairs[facing=east]`,
 * so the node stays immutable however the [BlockData] it was made from changes afterwards.
 */
@SculkExperimental
public class BlockNode private constructor(override val id: String, public val state: String, override val display: DisplayOptions) :
    SceneNode() {
    public constructor(id: String, block: BlockData, display: DisplayOptions = DisplayOptions()) : this(id, block.asString, display)

    init {
        SceneNode.requireId(id)
    }

    /** This node with another [id] or [display]; the block stays. */
    public fun copy(id: String = this.id, display: DisplayOptions = this.display): BlockNode = BlockNode(id, state, display)

    /** This node showing [block] instead. */
    public fun withBlock(block: BlockData): BlockNode = BlockNode(id, block.asString, display)

    override fun withDisplay(display: DisplayOptions): SceneNode = copy(display = display)

    override fun equals(other: Any?): Boolean = other is BlockNode && other.id == id && other.state == state && other.display == display

    override fun hashCode(): Int = (id.hashCode() * 31 + state.hashCode()) * 31 + display.hashCode()

    override fun toString(): String = "BlockNode($id, $state, $display)"
}

/**
 * An invisible box players can hit or use: an interaction entity [width] blocks wide and [height]
 * tall, its base [offset] blocks from the scene's anchor in world axes. Clicks reach the handler set
 * with `Scene.onClick`. [responsive] makes the client answer a hit with the arm swing and sound of
 * hitting a mob. An interaction cannot turn or scale, so only a transform's translation applies, as
 * the [offset]; it is never animated.
 *
 * A player's clicks of one kind, hits or uses, reach the handler at most once per [clickCooldown],
 * whichever hand made them; one tick is the least it can be. Only players who see the scene click it.
 */
@SculkExperimental
public data class InteractionNode(
    override val id: String,
    public val width: Float = 1f,
    public val height: Float = 1f,
    public val responsive: Boolean = false,
    public val offset: Vec3 = Vec3.ZERO,
    public val clickCooldown: Duration = DEFAULT_CLICK_COOLDOWN,
) : SceneNode() {
    init {
        SceneNode.requireId(id)
        require(width.isFinite() && width >= 0f && height.isFinite() && height >= 0f) {
            "an interaction is zero blocks or more wide and tall, not $width by $height"
        }
        require(!clickCooldown.isNegative() && clickCooldown.isFinite()) {
            "a click cooldown is zero or more and finite, not $clickCooldown"
        }
    }

    @SculkExperimental
    public companion object {
        /** How often a player's clicks reach the handler unless the node says otherwise. */
        public val DEFAULT_CLICK_COOLDOWN: Duration = 200.milliseconds
    }

    override val display: DisplayOptions get() = DisplayOptions(transform = Transform(translation = offset))

    override fun withDisplay(display: DisplayOptions): SceneNode = copy(offset = display.transform.translation)
}

/**
 * What a scene shows: its [nodes] in order, each a display at the scene's anchor offset by its own
 * transform. [teleportTicks], 0 to 59, is how long the client takes to glide each display to a new
 * position when the scene moves; zero jumps.
 *
 * ```kotlin
 * val board = scene {
 *     text("title", "<primary>Daily rewards") { transform = Transform(translation = Vec3(0f, 0.6f, 0f)) }
 *     text("streak", "<muted>Streak: <value><rewards_streak>", perViewer = true)
 *     item("icon", item(Material.CHEST)) { transform = Transform(scale = Vec3.of(0.5f)) }
 * }
 * ```
 */
@SculkExperimental
public class SceneSpec internal constructor(nodes: Collection<SceneNode>, public val teleportTicks: Int) {
    public val nodes: List<SceneNode> = nodes.toList()

    init {
        require(this.nodes.size <= MAX_NODES) { "a scene has at most $MAX_NODES nodes, not ${this.nodes.size}" }
        val ids = this.nodes.map { it.id }
        require(ids.distinct().size == ids.size) {
            "node ids in a scene must differ: ${ids.groupBy { it }.filterValues { it.size > 1 }.keys}"
        }
        require(teleportTicks in 0..MAX_TELEPORT_TICKS) { "teleportTicks is 0 to $MAX_TELEPORT_TICKS, not $teleportTicks" }
    }

    /** The node with [id], or null. */
    public fun node(id: String): SceneNode? = nodes.firstOrNull { it.id == id }

    /** A copy with [change] applied: nodes added under an existing id replace it in place. */
    public fun with(change: SceneBuilder.() -> Unit): SceneSpec = SceneBuilder(nodes, teleportTicks).apply(change).build()

    /** A copy whose text node [id] shows [text], with the node's own values kept. Throws when there is no text node [id]. */
    public fun withText(id: String, text: String): SceneSpec = change<TextNode>(id) { it.copy(text = text) }

    /** A copy whose node [id] is drawn with [transform]. Throws when there is no node [id]. */
    public fun withTransform(id: String, transform: Transform): SceneSpec {
        val current = requireNode(id)
        val changed = current.withDisplay(current.display.copy(transform = transform))
        return with { node(changed) }
    }

    /** A copy whose node [id], which must be a [T], is replaced by [change] of it under the same id. */
    public inline fun <reified T : SceneNode> change(id: String, change: (T) -> T): SceneSpec {
        val current = requireNode(id)
        require(current is T) { "node '$id' is a ${current::class.simpleName}, not a ${T::class.simpleName}" }
        val changed = change(current)
        require(changed.id == id) { "a changed node keeps its id '$id', not '${changed.id}'" }
        return with { node(changed) }
    }

    /** The node with [id]; throws [IllegalArgumentException] when there is none. */
    public fun requireNode(id: String): SceneNode = requireNotNull(node(id)) { "this scene has no node '$id'" }

    override fun equals(other: Any?): Boolean = other is SceneSpec && other.teleportTicks == teleportTicks && other.nodes == nodes

    override fun hashCode(): Int = nodes.hashCode() * 31 + teleportTicks

    override fun toString(): String = "SceneSpec(${nodes.joinToString { it.id }}, teleportTicks=$teleportTicks)"

    @SculkExperimental
    public companion object {
        public const val MAX_NODES: Int = 256

        /** The longest position interpolation Minecraft accepts. */
        public const val MAX_TELEPORT_TICKS: Int = 59

        /** A scene with nothing in it. */
        public val EMPTY: SceneSpec = SceneSpec(emptyList(), 0)
    }
}

/** Marks the scene DSL so a node block cannot reach the scene builder by accident. */
@SculkExperimental
@DslMarker
public annotation class SceneDsl

/** Builds a [SceneSpec]; see [scene]. Nodes keep the order they were first added in. */
@SculkExperimental
@SceneDsl
public class SceneBuilder internal constructor(nodes: List<SceneNode>, teleportTicks: Int) {
    private val nodes = LinkedHashMap<String, SceneNode>().apply { nodes.forEach { put(it.id, it) } }

    /** See [SceneSpec.teleportTicks]. */
    public var teleportTicks: Int = teleportTicks

    /** Adds [node], or replaces the node with its id where it stands. */
    public fun node(node: SceneNode) {
        // Other threads draw what a spec holds, so a map the caller can still change stays out of it.
        nodes[node.id] = if (node is TextNode) node.copy(values = node.values.toMap()) else node
    }

    /** Removes the node [id], if there is one. */
    public fun remove(id: String) {
        nodes.remove(id)
    }

    /** Adds a text node; see [TextNode]. */
    public fun text(id: String, text: String, perViewer: Boolean = false, configure: TextNodeBuilder.() -> Unit = {}) {
        node(TextNodeBuilder().apply(configure).build(id, text, perViewer))
    }

    /** Adds an item node; see [ItemNode]. */
    public fun item(id: String, item: ItemSpec, configure: ItemNodeBuilder.() -> Unit = {}) {
        node(ItemNodeBuilder().apply(configure).build(id, item))
    }

    /** Adds a block node; see [BlockNode]. */
    public fun block(id: String, block: BlockData, configure: BlockNodeBuilder.() -> Unit = {}) {
        node(BlockNodeBuilder().apply(configure).build(id, block))
    }

    /** Adds an interaction node; see [InteractionNode]. */
    public fun interaction(id: String, width: Float = 1f, height: Float = 1f, offset: Vec3 = Vec3.ZERO, responsive: Boolean = false) {
        node(InteractionNode(id, width, height, responsive, offset))
    }

    /** Adds an interaction node whose clicks reach the handler at most once per [clickCooldown]; see [InteractionNode]. */
    public fun interaction(
        id: String,
        clickCooldown: Duration,
        width: Float = 1f,
        height: Float = 1f,
        offset: Vec3 = Vec3.ZERO,
        responsive: Boolean = false,
    ) {
        node(InteractionNode(id, width, height, responsive, offset, clickCooldown))
    }

    /**
     * Stacks [lines] as text nodes `id.0`, `id.1` and so on, the first at [top] and each next one [spacing]
     * blocks lower, as a hologram's lines; [configure] styles every line, its transform added to each line's
     * place. Lines left from a longer stack of the same [id] are removed, so calling it again in [SceneSpec.with]
     * with fewer lines shrinks the stack, and only the lines whose text changed are sent. Throws
     * [IllegalArgumentException] when [spacing] is not positive.
     */
    public fun lines(
        id: String,
        lines: List<String>,
        top: Vec3 = Vec3.ZERO,
        spacing: Float = LINE_SPACING,
        perViewer: Boolean = false,
        configure: TextNodeBuilder.() -> Unit = {},
    ) {
        require(spacing > 0f && spacing.isFinite()) { "lines are a positive distance apart, not $spacing" }
        lines.forEachIndexed { index, line ->
            val builder = TextNodeBuilder().apply(configure)
            val place = top.plus(Vec3(0f, -spacing * index, 0f))
            builder.transform = builder.transform.copy(translation = builder.transform.translation.plus(place))
            node(builder.build("$id.$index", line, perViewer))
        }
        var stale = lines.size
        while (nodes.remove("$id.$stale") != null) stale++
    }

    /**
     * Shows page [page] of [pages] as [lines] under [id], counting round so a page past the last is the first
     * again; a click handler that adds one to the page turns it. Throws [IllegalArgumentException] when
     * there are no pages.
     */
    public fun page(
        id: String,
        pages: List<List<String>>,
        page: Int,
        top: Vec3 = Vec3.ZERO,
        spacing: Float = LINE_SPACING,
        configure: TextNodeBuilder.() -> Unit = {},
    ) {
        require(pages.isNotEmpty()) { "a paged stack needs at least one page" }
        lines(id, pages[Math.floorMod(page, pages.size)], top, spacing, configure = configure)
    }

    internal fun build(): SceneSpec = SceneSpec(nodes.values, teleportTicks)

    @SculkExperimental
    public companion object {
        /** The distance between stacked lines: one line of text at the default scale, with a little air. */
        public const val LINE_SPACING: Float = 0.28f
    }
}

/** What every node builder sets; see [DisplayOptions]. */
@SculkExperimental
@SceneDsl
public abstract class DisplayBuilder internal constructor(billboard: Display.Billboard) {
    public var transform: Transform = Transform.IDENTITY
    public var billboard: Display.Billboard = billboard
    public var brightness: Display.Brightness? = null
    public var viewRange: Float = 1f
    public var interpolationTicks: Int = 0
    public var interpolationDelayTicks: Int = 0
    public var shadowRadius: Float = 0f
    public var shadowStrength: Float = 1f
    public var glowColor: Color? = null

    internal fun options(): DisplayOptions = DisplayOptions(
        transform,
        billboard,
        brightness,
        viewRange,
        interpolationTicks,
        interpolationDelayTicks,
        shadowRadius,
        shadowStrength,
        glowColor,
    )
}

/** Builds a [TextNode]; billboarded to face the viewer unless told otherwise. */
@SculkExperimental
public class TextNodeBuilder internal constructor() : DisplayBuilder(Display.Billboard.CENTER) {
    public var background: Color? = null
    public var shadow: Boolean = false
    public var seeThrough: Boolean = false
    public var alignment: TextDisplay.TextAlignment = TextDisplay.TextAlignment.CENTER
    public var lineWidth: Int = TextStyle.DEFAULT_LINE_WIDTH

    private val values = LinkedHashMap<String, Component>()

    /**
     * Gives the template `<key>` as [value]'s text, unparsed, so a player's name or a number can appear in it
     * without becoming markup: `text("title", "<primary><owner>'s shop") { value("owner", owner.name) }`. A
     * [ComponentLike], such as an item's name, is inserted as built. The last value given for a [key] counts, and it
     * wins over a placeholder of the same name.
     */
    public fun value(key: String, value: Any) {
        values[key] = if (value is ComponentLike) value.asComponent() else Component.text(value.toString())
    }

    internal fun build(id: String, text: String, perViewer: Boolean): TextNode =
        TextNode(id, text, TextStyle(background, shadow, seeThrough, alignment, lineWidth), options(), perViewer, values)
}

/** Builds an [ItemNode]. */
@SculkExperimental
public class ItemNodeBuilder internal constructor() : DisplayBuilder(Display.Billboard.FIXED) {
    public var itemTransform: ItemDisplay.ItemDisplayTransform = ItemDisplay.ItemDisplayTransform.NONE

    internal fun build(id: String, item: ItemSpec): ItemNode = ItemNode(id, item, itemTransform, options())
}

/** Builds a [BlockNode]. */
@SculkExperimental
public class BlockNodeBuilder internal constructor() : DisplayBuilder(Display.Billboard.FIXED) {
    internal fun build(id: String, block: BlockData): BlockNode = BlockNode(id, block, options())
}

/** Declares a [SceneSpec]. */
@SculkExperimental
public fun scene(build: SceneBuilder.() -> Unit): SceneSpec = SceneBuilder(emptyList(), 0).apply(build).build()
