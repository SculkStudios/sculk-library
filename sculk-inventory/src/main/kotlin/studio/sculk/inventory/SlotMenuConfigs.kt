@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.CustomItems
import studio.sculk.item.ItemSpec
import studio.sculk.text.Text

/**
 * A menu of named buttons an operator places by slot, as plugins with a fixed set of buttons configure them: each
 * button can be moved, turned off, restyled, given a quieter look for when it cannot act, and a sound. Behaviour
 * stays in code: [menuFrom] binds each button name and refuses a file naming one the plugin does not have.
 *
 * ```yaml
 * vote:
 *   title: "<primary>Vote"
 *   rows: 3
 *   buttons:
 *     wheel:
 *       slot: 13
 *       item: { material: "nexo:wheel_icon", name: "&dSpin the wheel", lore: ["<muted>Spins left: <spins>"] }
 *       inactive-item: { material: gray_dye, name: "<muted>No spins left" }
 *       sound: { sound: ui.button.click, volume: 0.5, pitch: 1.2 }
 *     close: { slot: 22, item: { material: barrier, name: "<danger>Close" } }
 * ```
 */
@SculkExperimental
@Serializable
public data class SlotMenuConfig(
    /** The title, a trusted template; code passes its values. */
    val title: String = "",
    /** Rows of the chest, 1 to 6. */
    val rows: Int = 3,
    /** Each button by the name code binds it under. */
    val buttons: Map<String, ButtonConfig> = emptyMap(),
) {
    @SculkExperimental
    public companion object
}

/** One button of a [SlotMenuConfig]. */
@SculkExperimental
@Serializable
public data class ButtonConfig(
    /** The slot, from zero; -1 leaves the button out. */
    val slot: Int = -1,
    /** False leaves the button out. */
    val enabled: Boolean = true,
    /** What the button shows. */
    val item: MenuItemConfig = MenuItemConfig(),
    /** What it shows while the code says it cannot act, such as no spins left; [item] when unset. Written `inactive-item`. */
    val inactiveItem: MenuItemConfig? = null,
    /** Played to the player when they click it; none when unset. */
    val sound: SoundConfig? = null,
) {
    @SculkExperimental
    public companion object
}

/** A sound as an operator writes it: its key, such as `ui.button.click`, a volume from 0 and a pitch from 0.5 to 2. */
@SculkExperimental
@Serializable
public data class SoundConfig(val sound: String = "", val volume: Float = 1f, val pitch: Float = 1f) {
    /** The sound to play, or [SculkFailure.InvalidInput] naming what to fix; an empty key is no sound, and null. */
    public fun toSound(): SculkResult<Sound?> {
        if (sound.isBlank()) return SculkResult.success(null)
        if (!Key.parseable(sound.trim())) return SculkFailure.InvalidInput("sound", "a sound key such as ui.button.click", sound)
        if (volume < 0f) return SculkFailure.InvalidInput("sound volume", "0 or more", volume.toString())
        if (pitch !in MIN_PITCH..MAX_PITCH) return SculkFailure.InvalidInput("sound pitch", "$MIN_PITCH to $MAX_PITCH", pitch.toString())
        return SculkResult.success(Sound.sound(Key.key(sound.trim()), Sound.Source.MASTER, volume, pitch))
    }

    @SculkExperimental
    public companion object {
        private const val MIN_PITCH = 0.5f
        private const val MAX_PITCH = 2f
    }
}

/** Binds a [SlotMenuConfig] to code; see [menuFrom]. */
@SculkExperimental
@MenuDsl
public class SlotMenuBuilder<S : Any> internal constructor() {
    internal val buttons = linkedMapOf<String, BoundButton<S>>()
    internal var titleValues: (S) -> Map<String, Any?> = { emptyMap() }
    internal var extra: MenuBuilder<S>.() -> Unit = {}

    /** Renders the title and item templates. */
    public var text: Text = Text.DEFAULT

    /**
     * Binds the button the configuration names [name]: it shows its `item` while [active] is true for the state and
     * its `inactive-item` otherwise, with [values] from the state as placeholders, never parsed as markup. A click
     * plays its sound and runs [onClick]; a button without [onClick] only shows. A button the file leaves out, turns
     * off or gives slot -1 is not shown.
     */
    public fun button(
        name: String,
        active: (state: S) -> Boolean = { true },
        values: (state: S) -> Map<String, Any?> = { emptyMap() },
        onClick: (MenuClick<S>.() -> Unit)? = null,
    ) {
        require(name.isNotBlank()) { "a button needs a name" }
        require(name !in buttons) { "button '$name' is bound twice" }
        buttons[name] = BoundButton(active, values, onClick)
    }

    /** The title's placeholders, read from the state and never parsed as markup. */
    public fun title(values: (S) -> Map<String, Any?>) {
        titleValues = values
    }

    /** Everything else the menu does, as in [menu]: a render drawing over the buttons, ticking, close and leave handlers. */
    public fun menu(build: MenuBuilder<S>.() -> Unit) {
        extra = build
    }
}

internal class BoundButton<S : Any>(
    val active: (S) -> Boolean,
    val values: (S) -> Map<String, Any?>,
    val onClick: (MenuClick<S>.() -> Unit)?,
)

private class PlacedButton<S : Any>(
    val slot: Int,
    val item: ItemSpec,
    val inactive: ItemSpec,
    val sound: Sound?,
    val bound: BoundButton<S>,
)

/**
 * The menu [config] describes, each button name bound by [build]. An item that cannot be made shows [onBroken]'s
 * marker, reported once, rather than failing the menu; custom item ids resolve through [resolver] when given. Fails
 * with [SculkFailure.InvalidInput], naming what an operator must fix, for rows outside 1 to 6, a button the code does
 * not bind, a slot outside the chest, two buttons on one slot, or a sound that cannot play. Throws only for a mistake in
 * [build] itself. Builds every item now: call it once per configuration load, once the server has started.
 *
 * ```kotlin
 * val vote = menuFrom<VoteState>(settings.vote, CustomItems(runtime), broken) {
 *     title { mapOf("player" to it.name) }
 *     button("wheel", active = { it.spins > 0 }, values = { mapOf("spins" to it.spins) }) {
 *         launchExclusive { wheel.spin(player)?.let { won -> update { it.spun(won) } } }
 *     }
 *     button("close") { close() }
 * }.getOrElse { failure -> logger.warning(failure.message); return }
 * ```
 */
@SculkExperimental
public fun <S : Any> menuFrom(
    config: SlotMenuConfig,
    resolver: CustomItems?,
    onBroken: BrokenItems,
    build: SlotMenuBuilder<S>.() -> Unit,
): SculkResult<MenuSpec<S>> = menuFrom(config, build) { item, where ->
    item.toSpec(resolver, onBroken, where)
}

// Items are made through [make], so unit tests can make them without a server.
internal fun <S : Any> menuFrom(
    config: SlotMenuConfig,
    build: SlotMenuBuilder<S>.() -> Unit,
    make: (MenuItemConfig, String) -> ItemSpec,
): SculkResult<MenuSpec<S>> {
    val bound = SlotMenuBuilder<S>().apply(build)
    if (config.rows !in 1..MAX_ROWS) return invalidSlotMenu("rows", "1 to $MAX_ROWS", "${config.rows}")
    val size = config.rows * COLUMNS
    val placed = mutableListOf<PlacedButton<S>>()
    for ((name, button) in config.buttons) {
        val binding = bound.buttons[name]
            ?: return invalidSlotMenu("buttons.$name", "one of ${bound.buttons.keys.ifEmpty { listOf("no buttons") }}", name)
        if (!button.enabled || button.slot == ABSENT) continue
        if (button.slot !in 0 until size) {
            return invalidSlotMenu("buttons.$name.slot", "0 to ${size - 1}, or -1 to leave it out", "${button.slot}")
        }
        placed.firstOrNull { it.slot == button.slot }?.let {
            return invalidSlotMenu("buttons.$name.slot", "a slot no other button takes", "${button.slot}")
        }
        val sound = when (val made = button.sound?.toSound() ?: SculkResult.success(null)) {
            is SculkResult.Success -> made.value
            is SculkFailure -> return invalidSlotMenu("buttons.$name.sound", "a sound that can play", made.describe())
        }
        val item = make(button.item, "buttons.$name.item")
        val inactive = button.inactiveItem?.let { make(it, "buttons.$name.inactive-item") } ?: item
        placed += PlacedButton(button.slot, item, inactive, sound, binding)
    }
    return try {
        SculkResult.success(
            menu<S>(MenuLayout.chest(config.rows)) {
                text = bound.text
                title(config.title, bound.titleValues)
                render { state -> placed.forEach { draw(it, state) } }
                bound.extra(this)
            },
        )
    } catch (problem: IllegalArgumentException) {
        invalidSlotMenu("menu", "a menu the configuration and the code agree on", problem.message.orEmpty())
    }
}

private fun <S : Any> MenuRender<S>.draw(button: PlacedButton<S>, state: S) {
    val shown = if (button.bound.active(state)) button.item else button.inactive
    val values = button.bound.values(state).filterValues { it != null }
    val icon = if (values.isEmpty()) shown else shown.with { values.forEach { (key, given) -> value(key, given ?: return@forEach) } }
    val onClick = button.bound.onClick ?: return slot(button.slot, icon)
    slot(button.slot, icon) {
        button.sound?.let { player.playSound(it) }
        onClick()
    }
}

private const val MAX_ROWS = 6
private const val COLUMNS = 9
private const val ABSENT = -1

private fun <T> invalidSlotMenu(field: String, expected: String, received: String): SculkResult<T> =
    SculkFailure.InvalidInput("slot menu config $field", expected, received)
