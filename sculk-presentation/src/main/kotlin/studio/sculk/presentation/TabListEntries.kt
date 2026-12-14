@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import studio.sculk.text.Text

/**
 * Player-list entries: how a player is named and ordered in the tab list, and who sees them listed.
 * The header and footer stay with [Huds]' tab list surface. Every call may come from any thread and
 * runs on the thread that owns the player it changes.
 */
@SculkExperimental
public interface TabListEntries {
    /** Shows [target] as [name] in every viewer's tab list, or under their own name when null. */
    public fun name(target: Player, name: Component?)

    /**
     * Shows [target] as [name] in [viewer]'s tab list only, or as everyone sees them when null. Fails with
     * [SculkFailure.UnsupportedCapability] where it cannot: [PaperTabListEntries] has no per-viewer names,
     * `PacketTabListEntries` from `sculk-presentation-packets` does. A later [name] for [target] replaces it.
     */
    public fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit>

    /** Sorts [target] by [order] in every tab list: higher first, then by name. */
    public fun order(target: Player, order: Int)

    /** Lists or unlists [target] in [viewer]'s tab list; an unlisted player still has a skin and chat. Lasts while both are online. */
    public fun listed(viewer: Player, target: Player, listed: Boolean)
}

/**
 * Shows [target] as [template] rendered with [text] in every viewer's tab list. [template] is trusted
 * MiniMessage; [values] enter it as placeholders, never parsed as markup:
 * `entries.name(player, "<rank> <name>", mapOf("rank" to rank, "name" to player.name))`.
 */
@SculkExperimental
public fun TabListEntries.name(target: Player, template: String, values: Map<String, Any?> = emptyMap(), text: Text = Text.DEFAULT): Unit =
    name(target, text.render(template, values))

/**
 * Shows [target] as [template] in [viewer]'s tab list only, rendered as the other template [name]
 * renders it; fails as [TabListEntries.name] with a component does.
 */
@SculkExperimental
public fun TabListEntries.name(
    viewer: Player,
    target: Player,
    template: String,
    values: Map<String, Any?> = emptyMap(),
    text: Text = Text.DEFAULT,
): SculkResult<Unit> = name(viewer, target, text.render(template, values))

/**
 * The [TabListEntries] of [runtime]'s plugin, through Paper's own player-list API on every anchor
 * from 1.21.4: made on the first call, the same instance on every later one.
 */
@SculkExperimental
public fun TabListEntries(runtime: PaperRuntime): TabListEntries =
    runtime.service(PaperTabListEntries::class) { PaperTabListEntries(runtime.ownerTasks) }

internal class PaperTabListEntries(private val tasks: OwnerTasks) : TabListEntries {
    override fun name(target: Player, name: Component?) {
        tasks.onEntity(target) { target.playerListName(name) }
    }

    override fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit> =
        SculkFailure.UnsupportedCapability("Per-viewer tab list names", "Paper has no API for them; use PacketTabListEntries")

    override fun order(target: Player, order: Int) {
        tasks.onEntity(target) { target.playerListOrder = order }
    }

    override fun listed(viewer: Player, target: Player, listed: Boolean) {
        tasks.onEntity(viewer) { if (listed) viewer.listPlayer(target) else viewer.unlistPlayer(target) }
    }
}
