package studio.sculk.scene

import kotlinx.serialization.Serializable
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Display
import org.bukkit.entity.TextDisplay
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import kotlin.time.Duration.Companion.milliseconds

/**
 * A scene's look as an operator writes it in a configuration file: its nodes, each a text, a stack of lines, an
 * item, a block or an interaction box, placed and styled, with the name of the action a click on a box runs.
 * Behaviour stays in code: [sceneFrom] binds each action name to a handler and refuses a file that names one the
 * plugin does not have.
 *
 * ```yaml
 * rewards:
 *   nodes:
 *     - { id: title, type: text, text: "<primary>Daily rewards", offset: [0, 0.6, 0] }
 *     - { id: info, type: lines, lines: ["<muted>Streak: <value><rewards_streak>", "<muted>Click to claim"], per-viewer: true }
 *     - { id: chest, type: item, material: chest, scale: [0.5] }
 *     - { id: claim, type: interaction, width: 1, height: 1.2, action: claim }
 * ```
 */
@SculkExperimental
@Serializable
public data class SceneConfig(
    /** Ticks, 0 to 59, the client glides each display over when the scene moves. */
    val teleportTicks: Int = 0,
    val nodes: List<SceneNodeConfig> = emptyList(),
) {
    @SculkExperimental
    public companion object
}

/**
 * One node of a [SceneConfig]. [type] decides which fields count: `text` uses [text] and the text style, `lines`
 * stacks [lines] [spacing] blocks apart as `id.0`, `id.1` and so on, `item` shows [material], `block` shows the
 * block [state], and `interaction` is a [width] by [height] box whose clicks run [action]. Placement is [offset],
 * three numbers, [scale], one or three, and [yaw] and [pitch] in degrees; an interaction uses only its offset.
 */
@SculkExperimental
@Serializable
public data class SceneNodeConfig(
    val id: String = "",
    /** `text`, `lines`, `item`, `block` or `interaction`. */
    val type: String = "text",
    /** A trusted template; code passes its values through placeholders. */
    val text: String = "",
    val lines: List<String> = emptyList(),
    val spacing: Float = SceneBuilder.LINE_SPACING,
    /** Renders the text for each viewer, with their own placeholders. */
    val perViewer: Boolean = false,
    /** The item's material, as its key: `chest` or `minecraft:chest`. */
    val material: String? = null,
    /** The block's state, such as `minecraft:oak_stairs[facing=east]`. */
    val state: String? = null,
    val offset: List<Float> = emptyList(),
    val scale: List<Float> = emptyList(),
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    /** `fixed`, `vertical`, `horizontal` or `center`; a text faces the viewer and anything else is fixed unless set. */
    val billboard: String? = null,
    /** A text's background as `#AARRGGBB` or `#RRGGBB`; the client's default when null. */
    val background: String? = null,
    val shadow: Boolean = false,
    val seeThrough: Boolean = false,
    /** `center`, `left` or `right`. */
    val alignment: String = "center",
    val lineWidth: Int = TextStyle.DEFAULT_LINE_WIDTH,
    val width: Float = 1f,
    val height: Float = 1f,
    /** Makes the client answer a hit on an interaction with the arm swing and sound of hitting a mob. */
    val responsive: Boolean = false,
    /** The least time between one player's clicks of one kind that reach the action. */
    val clickCooldownMillis: Long = InteractionNode.DEFAULT_CLICK_COOLDOWN.inWholeMilliseconds,
    /** The name of the action a click on an interaction runs; null for none. */
    val action: String? = null,
) {
    @SculkExperimental
    public companion object
}

/** A [SceneSpec] read from a [SceneConfig], with the click handlers its actions bound; [bind] attaches them to a scene. */
@SculkExperimental
public class ConfiguredScene internal constructor(public val spec: SceneSpec, private val clicks: Map<String, (SceneClick) -> Unit>) {
    /** The interaction nodes that run an action, by id. */
    public val actionNodes: Set<String> get() = clicks.keys

    /** Sets the bound handler of every interaction node with an action on [scene], which shows [spec] or a spec with those nodes. */
    public fun bind(scene: Scene) {
        clicks.forEach { (node, handler) -> scene.onClick(node, handler) }
    }
}

/** Binds a [SceneConfig] to code; see [sceneFrom]. */
@SculkExperimental
@SceneDsl
public class ConfigSceneBuilder internal constructor() {
    internal val actions = linkedMapOf<String, (SceneClick) -> Unit>()
    internal var extra: SceneBuilder.() -> Unit = {}

    /** Runs [handler] on the clicking player's thread for a click on any interaction whose `action` is [name]. */
    public fun action(name: String, handler: (SceneClick) -> Unit) {
        require(name.isNotBlank()) { "an action needs a name" }
        actions[name] = handler
    }

    /** Everything else the scene shows, as in [scene], added after the configured nodes. */
    public fun scene(build: SceneBuilder.() -> Unit) {
        extra = build
    }
}

/**
 * The scene [config] describes, with each action name bound by [build]. Fails with [SculkFailure.InvalidInput],
 * naming what an operator must fix, for a node without an id or with one used twice, an unknown type, billboard,
 * alignment, material or block state, an offset or scale of the wrong length, a colour that is not hex, an action
 * on anything but an interaction or one no handler is bound to, or values a node refuses. Throws only for a mistake
 * in [build] itself.
 *
 * ```kotlin
 * val rewards = sceneFrom(settings.rewards) {
 *     action("claim") { click -> claims.claim(click.player) }
 * }.getOrElse { failure -> logger.warning(failure.message); return }
 * val shown = scenes.spawn(rewards.spec, Anchor.at(spot)).getOrThrow()
 * rewards.bind(shown)
 * ```
 */
@SculkExperimental
public fun sceneFrom(config: SceneConfig, build: ConfigSceneBuilder.() -> Unit = {}): SculkResult<ConfiguredScene> =
    sceneFrom(config, { it.isItem }, { it.check() }, { runCatching { Bukkit.createBlockData(it) }.getOrNull() }, build)

// Items and block states are registry lookups: unit tests pass their own.
internal fun sceneFrom(
    config: SceneConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
    block: (String) -> BlockData?,
    build: ConfigSceneBuilder.() -> Unit,
): SculkResult<ConfiguredScene> {
    val bound = ConfigSceneBuilder().apply(build)
    if (config.teleportTicks !in
        0..MAX_TELEPORT_TICKS
    ) {
        return invalid("teleport-ticks", "0 to $MAX_TELEPORT_TICKS", "${config.teleportTicks}")
    }
    val clicks = linkedMapOf<String, (SceneClick) -> Unit>()
    val ids = HashSet<String>()
    val adds = ArrayList<SceneBuilder.() -> Unit>()
    for ((index, node) in config.nodes.withIndex()) {
        val at = node.id.ifBlank { "#$index" }
        if (node.id.isBlank()) return invalid("nodes[$index].id", "an id", "none")
        if (!ids.add(node.id)) return invalid("nodes.$at.id", "an id no other node has", node.id)
        val add = when (val made = node(at, node, isItem, check, block)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return made
        }
        node.action?.let { name ->
            if (node.type.lowercase() != "interaction") return invalid("nodes.$at.action", "an action on an interaction only", name)
            clicks[node.id] = bound.actions[name]
                ?: return invalid("nodes.$at.action", "one of ${bound.actions.keys.ifEmpty { listOf("no actions") }}", name)
        }
        adds += add
    }
    return try {
        val spec = scene {
            teleportTicks = config.teleportTicks
            adds.forEach { it() }
            bound.extra(this)
        }
        SculkResult.success(ConfiguredScene(spec, clicks))
    } catch (problem: IllegalArgumentException) {
        invalid("scene", "a scene the configuration and the code agree on", problem.message.orEmpty())
    }
}

private fun node(
    at: String,
    node: SceneNodeConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
    block: (String) -> BlockData?,
): SculkResult<SceneBuilder.() -> Unit> {
    val offset = when (node.offset.size) {
        0 -> Vec3.ZERO
        3 -> Vec3(node.offset[0], node.offset[1], node.offset[2])
        else -> return invalid("nodes.$at.offset", "three numbers, x, y and z", "${node.offset}")
    }
    val scale = when (node.scale.size) {
        0 -> Vec3.ONE
        1 -> Vec3.of(node.scale[0])
        3 -> Vec3(node.scale[0], node.scale[1], node.scale[2])
        else -> return invalid("nodes.$at.scale", "one number, or three for x, y and z", "${node.scale}")
    }
    val transform = Transform(offset, scale, Rotation.y(-node.yaw).then(Rotation.x(node.pitch)))
    val billboard = node.billboard?.let { name ->
        Display.Billboard.entries.firstOrNull { it.name == name.trim().uppercase() }
            ?: return invalid("nodes.$at.billboard", "fixed, vertical, horizontal or center", name)
    }
    fun DisplayBuilder.place() {
        this.transform = transform
        billboard?.let { this.billboard = it }
    }
    return when (node.type.lowercase()) {
        "text", "lines" -> {
            val alignment = TextDisplay.TextAlignment.entries.firstOrNull { it.name == node.alignment.trim().uppercase() }
                ?: return invalid("nodes.$at.alignment", "center, left or right", node.alignment)
            val background = node.background?.let { hex ->
                color(hex) ?: return invalid("nodes.$at.background", "#AARRGGBB or #RRGGBB", hex)
            }
            val style: TextNodeBuilder.() -> Unit = {
                place()
                this.background = background
                shadow = node.shadow
                seeThrough = node.seeThrough
                this.alignment = alignment
                lineWidth = node.lineWidth
            }
            if (node.type.lowercase() == "text") {
                SculkResult.success { text(node.id, node.text, node.perViewer, style) }
            } else {
                if (node.lines.isEmpty()) return invalid("nodes.$at.lines", "at least one line", "none")
                // The stack's own transform places its top line; each line's style keeps only the rest of it.
                SculkResult.success {
                    lines(node.id, node.lines, offset, node.spacing, node.perViewer) {
                        style()
                        this.transform = transform.copy(translation = Vec3.ZERO)
                    }
                }
            }
        }

        "item" -> {
            val name = node.material ?: return invalid("nodes.$at.material", "an item material", "none")
            val material = Material.matchMaterial(name)
            if (material == null || material in AIR || !isItem(material)) return invalid("nodes.$at.material", "an item material", name)
            val spec = when (val checked = check(item(material))) {
                is SculkResult.Success -> checked.value
                is SculkFailure -> return checked
            }
            SculkResult.success { item(node.id, spec) { place() } }
        }

        "block" -> {
            val state = node.state ?: return invalid("nodes.$at.state", "a block state", "none")
            val data = block(state) ?: return invalid("nodes.$at.state", "a block state such as minecraft:oak_stairs[facing=east]", state)
            SculkResult.success { block(node.id, data) { place() } }
        }

        "interaction" -> {
            if (node.clickCooldownMillis < 0) return invalid("nodes.$at.click-cooldown-millis", "0 or more", "${node.clickCooldownMillis}")
            SculkResult.success {
                interaction(node.id, node.clickCooldownMillis.milliseconds, node.width, node.height, offset, node.responsive)
            }
        }

        else -> invalid("nodes.$at.type", "text, lines, item, block or interaction", node.type)
    }
}

private fun color(hex: String): Color? {
    val digits = hex.removePrefix("#")
    val value = digits.toLongOrNull(HEX) ?: return null
    return when (digits.length) {
        6 -> Color.fromRGB(value.toInt())
        8 -> Color.fromARGB(value.toInt())
        else -> null
    }
}

private const val HEX = 16
private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)
private const val MAX_TELEPORT_TICKS = 59

private fun <T> invalid(field: String, expected: String, received: String): SculkResult<T> =
    SculkFailure.InvalidInput("scene config $field", expected, received)
