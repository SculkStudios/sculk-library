@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.Text

/**
 * Text that changes on its own: [frames], trusted templates that may hold placeholders, shown in turn for
 * [everyTicks] ticks each. A surface that uses its tag redraws at each frame without an `Update.Every`.
 */
@SculkExperimental
public class HudAnimation(public val frames: List<String>, public val everyTicks: Long) {
    init {
        require(frames.isNotEmpty()) { "an animation needs at least one frame" }
        require(everyTicks >= 1) { "a frame lasts at least one tick, not $everyTicks" }
    }

    /** The frame shown at HUD tick [tick]. */
    public fun frame(tick: Long): String = frames[((tick / everyTicks) % frames.size).toInt()]

    /** The first tick after [tick] that shows the next frame. */
    internal fun nextFrame(tick: Long): Long = (tick / everyTicks + 1) * everyTicks
}

/** Resolves each animation's tag to its frame at [tick], rendered with what [inner] resolves. */
internal class AnimationResolver(
    private val animations: Map<String, HudAnimation>,
    private val text: Text,
    private val tick: () -> Long,
    private val inner: () -> TagResolver,
) : TagResolver {
    override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? =
        animations[name]?.let { Tag.selfClosingInserting(text.render(it.frame(tick()), inner())) }

    override fun has(name: String): Boolean = name in animations
}
