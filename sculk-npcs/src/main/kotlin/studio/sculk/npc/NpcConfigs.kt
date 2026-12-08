package studio.sculk.npc

import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.bukkit.inventory.MainHand
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

/**
 * An NPC's look as an operator writes it in a configuration file: name, description, skin, pose, equipment and
 * behaviour flags, with the names of the actions its clicks run. Behaviour stays in code: [npcFrom] binds each
 * action name to a handler and refuses a file that names one the plugin does not have.
 *
 * ```yaml
 * guide:
 *   name: "<primary>Guide"
 *   description: "<muted>Right-click me"
 *   skin: { player: 069a79f4-44e9-4726-a5be-fca90e38aaf5 }
 *   pose: standing
 *   equipment:
 *     main-hand: { material: compass, glint: true }
 *   look-range: 8
 *   right-click: open-guide
 * ```
 */
@SculkExperimental
@Serializable
public data class NpcConfig(
    /** The name over the NPC's head, a trusted template; none when null. */
    val name: String? = null,
    /** The line under the name, a trusted template; none when null. */
    val description: String? = null,
    val skin: NpcSkinConfig = NpcSkinConfig(),
    /** `standing`, `sneaking`, `swimming`, `gliding` or `sleeping`, as [NpcPose] names them. */
    val pose: String = "standing",
    /** `right` or `left`. */
    val mainHand: String = "right",
    /** What the NPC wears and holds, by slot: `main-hand`, `off-hand`, `head`, `chest`, `legs` or `feet`. */
    val equipment: Map<String, NpcItemConfig> = emptyMap(),
    /** How far, in blocks, the NPC turns its head to follow the nearest player; never when null. */
    val lookRange: Double? = null,
    val collidable: Boolean = false,
    val invulnerable: Boolean = true,
    val silent: Boolean = true,
    val immovable: Boolean = true,
    /** The least time between one player's clicks that reach an action. */
    val clickCooldownMillis: Long = 200,
    /** The name of the action a left click runs; null for none. */
    val leftClick: String? = null,
    /** The name of the action a right click runs; null for none. */
    val rightClick: String? = null,
) {
    @SculkExperimental
    public companion object
}

/** Which skin an [NpcConfig] wears: a [player]'s, by UUID, Base64 [textures] with their [signature], or the default when neither is set. */
@SculkExperimental
@Serializable
public data class NpcSkinConfig(val player: String? = null, val textures: String? = null, val signature: String? = null) {
    @SculkExperimental
    public companion object
}

/** One item an [NpcConfig] wears or holds: a material and its look. */
@SculkExperimental
@Serializable
public data class NpcItemConfig(
    /** The material, as its key: `diamond_sword` or `minecraft:diamond_sword`. */
    val material: String = "stone",
    val name: String? = null,
    val glint: Boolean? = null,
    /** An item model key, such as `myplugin:staff`. */
    val model: String? = null,
) {
    @SculkExperimental
    public companion object
}

/** Binds an [NpcConfig] to code; see [npcFrom]. */
@SculkExperimental
@NpcDsl
public class ConfigNpcBuilder internal constructor() {
    internal val actions = linkedMapOf<String, (NpcClick) -> Unit>()
    internal var extra: NpcBuilder.() -> Unit = {}

    /** Runs [handler] on the player's thread for a click the configuration names [name]. */
    public fun action(name: String, handler: (NpcClick) -> Unit) {
        require(name.isNotBlank()) { "an action needs a name" }
        actions[name] = handler
    }

    /** Everything else the NPC does, as in [npc], applied over the configuration: a per-viewer name, for one. */
    public fun npc(build: NpcBuilder.() -> Unit) {
        extra = build
    }
}

/**
 * The NPC [config] describes, with each action name bound by [build]. Fails with [SculkFailure.InvalidInput],
 * naming what an operator must fix, for an unknown pose, hand, slot or material, a skin that is not a UUID or
 * Base64 textures, a look range or click cooldown out of bounds, an item a client would refuse, or an action no
 * handler is bound to. Throws only for a mistake in [build] itself.
 *
 * ```kotlin
 * val guide = npcFrom(settings.guide) {
 *     action("open-guide") { click -> guideMenu.open(click.player) }
 * }.getOrElse { failure -> logger.warning(failure.message); return }
 * ```
 */
@SculkExperimental
public fun npcFrom(config: NpcConfig, build: ConfigNpcBuilder.() -> Unit = {}): SculkResult<NpcSpec> =
    npcFrom(config, { it.isItem }, { it.check() }, build)

// Whether a material is an item, and the rest of ItemSpec.check, are registry lookups: unit tests pass their own.
internal fun npcFrom(
    config: NpcConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
    build: ConfigNpcBuilder.() -> Unit,
): SculkResult<NpcSpec> {
    val bound = ConfigNpcBuilder().apply(build)
    val pose = NpcPose.entries.firstOrNull { it.name == constant(config.pose) }
        ?: return invalid("pose", NpcPose.entries.joinToString { it.name.lowercase().replace('_', '-') }, config.pose)
    val hand =
        MainHand.entries.firstOrNull { it.name == constant(config.mainHand) }
            ?: return invalid("main-hand", "right or left", config.mainHand)
    val skin = when (val made = skin(config.skin)) {
        is SculkResult.Success -> made.value
        is SculkFailure -> return made
    }
    val equipment = LinkedHashMap<NpcSlot, ItemSpec>()
    for ((name, item) in config.equipment) {
        val slot = NpcSlot.entries.firstOrNull { it.name == constant(name) }
            ?: return invalid("equipment", NpcSlot.entries.joinToString { it.name.lowercase().replace('_', '-') }, name)
        equipment[slot] = when (val made = spec(name, item, isItem, check)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return made
        }
    }
    config.lookRange?.let { range ->
        if (!range.isFinite() || range <= 0 ||
            range > LookAt.MAX_RANGE
        ) {
            return invalid("look-range", "more than 0 and at most ${LookAt.MAX_RANGE}", "$range")
        }
    }
    val cooldown = config.clickCooldownMillis.milliseconds
    if (config.clickCooldownMillis < 0 || cooldown > NpcSpec.MAX_COOLDOWN) {
        return invalid("click-cooldown-millis", "0 to ${NpcSpec.MAX_COOLDOWN.inWholeMilliseconds}", "${config.clickCooldownMillis}")
    }
    val left = config.leftClick?.let { name -> bound.actions[name] ?: return unbound("left-click", name, bound) }
    val right = config.rightClick?.let { name -> bound.actions[name] ?: return unbound("right-click", name, bound) }
    return try {
        SculkResult.success(
            npc {
                config.name?.let { name(it) }
                config.description?.let { description(it) }
                this.skin = skin
                this.pose = pose
                mainHand = hand
                equipment.forEach { (slot, item) -> equip(slot, item) }
                config.lookRange?.let { lookAtPlayers(range = it) }
                collidable = config.collidable
                invulnerable = config.invulnerable
                silent = config.silent
                immovable = config.immovable
                clickCooldown = cooldown
                left?.let { onLeftClick(it) }
                right?.let { onRightClick(it) }
                bound.extra(this)
            },
        )
    } catch (problem: IllegalArgumentException) {
        invalid("npc", "an NPC the configuration and the code agree on", problem.message.orEmpty())
    }
}

private fun skin(config: NpcSkinConfig): SculkResult<Skin> = when {
    config.player != null && config.textures != null -> invalid("skin", "a player or textures, not both", "both")

    config.player != null -> try {
        SculkResult.success(Skin.player(UUID.fromString(config.player)))
    } catch (problem: IllegalArgumentException) {
        invalid("skin.player", "a player's UUID", config.player)
    }

    config.textures != null -> Skin.parse(config.textures, config.signature)

    else -> SculkResult.success(Skin.Default)
}

private fun spec(
    slot: String,
    config: NpcItemConfig,
    isItem: (Material) -> Boolean,
    check: (ItemSpec) -> SculkResult<ItemSpec>,
): SculkResult<ItemSpec> {
    val material = Material.matchMaterial(config.material)
    if (material == null || material in AIR ||
        !isItem(material)
    ) {
        return invalid("equipment.$slot.material", "an item material", config.material)
    }
    val model = config.model?.let { text ->
        if (!Key.parseable(text)) return invalid("equipment.$slot.model", "a key such as myplugin:staff", text)
        Key.key(text)
    }
    return try {
        check(
            item(material) {
                name = config.name
                glint = config.glint
                this.model = model
            },
        )
    } catch (problem: IllegalArgumentException) {
        invalid("equipment.$slot", "an item a client accepts", problem.message.orEmpty())
    }
}

// Configuration files write names in kebab case; enum constants are upper snake case.
private fun constant(name: String): String = name.trim().uppercase().replace('-', '_')

private fun <T> unbound(field: String, name: String, bound: ConfigNpcBuilder): SculkResult<T> =
    invalid(field, "one of ${bound.actions.keys.ifEmpty { listOf("no actions") }}", name)

private val AIR = setOf(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR)

private fun <T> invalid(field: String, expected: String, received: String): SculkResult<T> =
    SculkFailure.InvalidInput("npc config $field", expected, received)
