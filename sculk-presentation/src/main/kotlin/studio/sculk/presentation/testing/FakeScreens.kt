@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.WrittenBook
import studio.sculk.presentation.Books
import studio.sculk.presentation.TabListEntries
import studio.sculk.presentation.ToastKind
import studio.sculk.presentation.Toasts
import studio.sculk.presentation.book
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [TabListEntries] for tests without a server: it keeps what each viewer's tab list would show, by
 * player UUID. A per-viewer name is refused unless [perViewerNames], as [studio.sculk.presentation.PaperTabListEntries]
 * refuses it. Thread-safe.
 */
@SculkExperimental
public class FakeTabListEntries(private val perViewerNames: Boolean = true) : TabListEntries {
    private val names = ConcurrentHashMap<UUID, Component>()
    private val viewerNames = ConcurrentHashMap<Pair<UUID, UUID>, Component>()
    private val orders = ConcurrentHashMap<UUID, Int>()
    private val unlisted = ConcurrentHashMap.newKeySet<Pair<UUID, UUID>>()

    override fun name(target: Player, name: Component?) {
        if (name == null) names.remove(target.uniqueId) else names[target.uniqueId] = name
        // As on a server: a list name sent to everyone replaces what any one viewer was shown.
        viewerNames.keys.removeIf { it.second == target.uniqueId }
    }

    override fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit> {
        if (!perViewerNames) return SculkFailure.UnsupportedCapability("Per-viewer tab list names", "this fake was built without them")
        val key = viewer.uniqueId to target.uniqueId
        if (name == null) viewerNames.remove(key) else viewerNames[key] = name
        return SculkResult.ok()
    }

    override fun order(target: Player, order: Int) {
        orders[target.uniqueId] = order
    }

    override fun listed(viewer: Player, target: Player, listed: Boolean) {
        val key = viewer.uniqueId to target.uniqueId
        if (listed) unlisted.remove(key) else unlisted.add(key)
    }

    /** The name [viewer] sees for [target], or null for their own name. */
    public fun nameSeen(viewer: UUID, target: UUID): Component? = viewerNames[viewer to target] ?: names[target]

    /** [target]'s list order, 0 unless set. */
    public fun orderOf(target: UUID): Int = orders[target] ?: 0

    /** Whether [viewer] sees [target] listed. */
    public fun isListed(viewer: UUID, target: UUID): Boolean = (viewer to target) !in unlisted
}

/**
 * A [Books] for tests without a server: it renders and checks each book as [studio.sculk.presentation.PaperBooks]
 * does, refusing the same books, and keeps those it would have opened. Thread-safe.
 */
@SculkExperimental
public class FakeBooks(private val text: Text = Text.DEFAULT) : Books {
    /** A book opened for [player]. */
    @SculkExperimental
    public class Opened(public val player: UUID, public val book: WrittenBook)

    private val all = CopyOnWriteArrayList<Opened>()

    /** Every book opened, in order. */
    public val opened: List<Opened> get() = all.toList()

    override fun open(player: Player, title: String, pages: List<String>, values: Map<String, Any?>): SculkResult<Unit> =
        when (val built = book(text, title, pages, values)) {
            is SculkResult.Success -> {
                all += Opened(player.uniqueId, built.value)
                SculkResult.ok()
            }

            is SculkFailure -> built
        }
}

/**
 * A [Toasts] for tests without a server: it keeps the toasts it would have shown, rendered, and fails as
 * `PacketToasts` does over a backend that cannot send them when not [available]. Thread-safe.
 */
@SculkExperimental
public class FakeToasts(private val available: Boolean = true, private val text: Text = Text.DEFAULT) : Toasts {
    /** A toast shown to [player]. */
    @SculkExperimental
    public class Shown(public val player: UUID, public val title: Component, public val icon: ItemSpec, public val kind: ToastKind)

    private val all = CopyOnWriteArrayList<Shown>()

    /** Every toast shown, in order. */
    public val shown: List<Shown> get() = all.toList()

    override fun show(player: Player, title: String, icon: ItemSpec, kind: ToastKind, values: Map<String, Any?>): SculkResult<Unit> {
        if (!available) return SculkFailure.UnsupportedCapability("Toasts", "this fake was built without them")
        all += Shown(player.uniqueId, text.render(title, values), icon, kind)
        return SculkResult.ok()
    }
}
