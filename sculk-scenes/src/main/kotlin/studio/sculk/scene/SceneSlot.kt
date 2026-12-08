package studio.sculk.scene

import net.kyori.adventure.text.Component
import org.bukkit.entity.Entity
import java.util.concurrent.ConcurrentHashMap

/** One entity a scene draws: a node, for everyone or for one viewer. Owned by the scene's driver unless a field says otherwise. */
internal class SceneSlot(val key: SlotKey, node: SceneNode) {
    @Volatile var node: SceneNode = node
    var entity: Entity? = null
    var sent: Component? = null
    var tags: Set<String> = emptySet()

    // Set on the region thread in the spawn callback, for per-viewer text drawn on one shared entity.
    @Volatile var perViewer: ViewerText? = null
    val viewerTags: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val drawnPerViewer: Boolean get() = key.viewer == null && (node as? TextNode)?.perViewer == true
}
