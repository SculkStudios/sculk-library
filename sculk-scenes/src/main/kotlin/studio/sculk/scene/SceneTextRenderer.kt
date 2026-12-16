package studio.sculk.scene

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.text.RecordingResolver
import studio.sculk.text.Text
import java.util.UUID

/**
 * Renders a scene's text nodes and remembers every placeholder tag a render asked for, so a change
 * to any other tag costs the scene no command. [anchor] is read on every render, as a followed
 * entity is a placeholder target.
 */
internal class SceneTextRenderer(private val scenes: PaperScenes, private val anchor: () -> Anchor) {
    private val lock = Any()

    // Written under lock, read without it: a tag first watched while a change is in flight costs one redraw at most.
    @Volatile private var watched: Set<String> = emptySet()

    fun watches(tag: String): Boolean = tag in watched

    /** The text for [slot], or null when it renders as what was last sent. Driver only. */
    fun render(slot: SceneSlot, node: TextNode): Component? {
        val used = HashSet<String>()
        val resolver = resolver(slot.key.viewer)?.let { RecordingResolver(it, used, ::watch) } ?: TagResolver.empty()
        val rendered = scenes.text.render(node, resolver)
        slot.tags = used
        if (rendered == slot.sent) return null
        slot.sent = rendered
        return rendered
    }

    /** [viewer]'s text of a shared per-viewer slot. Any thread, the network's included: it reads only volatile and concurrent state. */
    fun renderFor(slot: SceneSlot, viewer: UUID): Component {
        val node = slot.node as? TextNode ?: return Component.empty()
        val resolver = resolver(viewer)?.let { RecordingResolver(it, slot.viewerTags, ::watch) } ?: TagResolver.empty()
        return scenes.text.render(node, resolver)
    }

    private fun resolver(viewer: UUID?): TagResolver? {
        val registry = scenes.placeholders ?: return null
        val target = (anchor() as? Anchor.Following)?.entity
        val player = viewer?.let(scenes::player)
        return when {
            player != null && target != null -> registry.resolver(player, target)
            player != null -> registry.resolver(player)
            target != null -> registry.resolver(target)
            else -> registry.resolver()
        }
    }

    private fun watch(tag: String) {
        if (tag in watched) return
        synchronized(lock) { watched = watched + tag }
    }
}

/** [node]'s text, its own values winning over [outside]: the last resolver that has a tag answers it. */
internal fun Text.render(node: TextNode, outside: TagResolver): Component =
    render(node.text, if (node.values.isEmpty()) outside else TagResolver.resolver(outside, placeholders(node.values)))
