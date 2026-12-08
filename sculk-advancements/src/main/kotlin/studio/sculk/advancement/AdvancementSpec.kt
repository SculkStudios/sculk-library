package studio.sculk.advancement

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec

/** The frame an advancement's icon has, and the word its toast and chat announcement use. */
@SculkExperimental
public enum class AdvancementFrame {
    /** A plain frame: "has made the advancement". */
    TASK,

    /** A rounded frame: "has reached the goal". */
    GOAL,

    /** A spiked frame: "has completed the challenge". */
    CHALLENGE,
}

/**
 * A custom advancement, registered with [registerAdvancements] and done when the plugin grants it
 * ([Advancements.grant]); nothing in the game completes it on its own.
 *
 * Without a [parent] it is the root of a new tab and, unless [hidden], needs a [background]: a
 * texture asset such as `minecraft:gui/advancements/backgrounds/stone` (Sculk writes the older
 * texture path for 1.21.4).
 * The [icon] shows its item model: the spec's type, `model`, `customModel` and `glint`; its name,
 * lore and other components are not part of an icon and are left out. [toast] shows the "advancement
 * made" toast to the player, [announce] tells the chat, and a [hidden] advancement stays out of the
 * advancement screen until it is done.
 */
@SculkExperimental
public class AdvancementSpec(
    public val key: Key,
    public val title: Component,
    public val description: Component,
    public val icon: ItemSpec,
    public val frame: AdvancementFrame = AdvancementFrame.TASK,
    public val parent: Key? = null,
    public val background: Key? = null,
    public val toast: Boolean = true,
    public val announce: Boolean = true,
    public val hidden: Boolean = false,
) {
    init {
        require(key.namespace() != Key.MINECRAFT_NAMESPACE) { "a custom advancement uses the plugin's own namespace, not $key" }
        require(parent == null || background == null) { "only a root advancement has a background; $key has a parent" }
        // Minecraft refuses a visible root without one, and the whole datapack with it.
        require(parent != null || hidden || background != null) { "a visible root advancement names its tab's background; $key has none" }
        require(parent != key) { "$key cannot be its own parent" }
    }

    override fun toString(): String = "AdvancementSpec(${key.asString()})"
}
