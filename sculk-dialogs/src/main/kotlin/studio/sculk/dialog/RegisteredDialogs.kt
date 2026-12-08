@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.task.Answer
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level

/** Where the client offers a registered dialog of its own accord, besides when a plugin shows it. */
@SculkStable
public enum class DialogPlacement {
    /** A button on the pause screen, which opens the dialog. */
    PAUSE_SCREEN,

    /** The dialog the client's quick actions key opens. */
    QUICK_ACTIONS,
}

/**
 * Registers [spec] as the dialog [key] while the server starts, so it is part of the server's data
 * and the client can offer it where [placements] say. Call it from a `PluginBootstrap`; the dialog
 * is the same for every player, so its templates are rendered once with [text] and no placeholders.
 *
 * The spec's buttons run once a [Dialogs] of the same plugin exists, on the answering player's
 * thread, as for a dialog it shows itself. Servers without dialogs return
 * [SculkFailure.UnsupportedCapability]; a spec's fallback has no meaning here.
 *
 * A press of a registered dialog's button is a custom click the client sends by name, so any
 * client can send one at any time with any input values. Without [placements], a press counts only
 * from a player [Dialogs.show] showed the dialog to, once per showing. With placements every player
 * can open it, so every press counts: gate it with the overload that takes `canPress`.
 */
@SculkStable
public fun BootstrapContext.registerDialog(
    key: Key,
    spec: DialogSpec,
    placements: Set<DialogPlacement> = emptySet(),
    text: Text = Text.DEFAULT,
): SculkResult<Unit> = RegisteredDialogs.register(this, key, spec, placements, text, null)

/**
 * Registers [spec] as [registerDialog] above does, with [canPress] deciding on the answering player's
 * thread whether a press runs its button; one it refuses runs nothing. Use it for a dialog with
 * [placements], which every player can open, and treat its inputs as untrusted client input.
 */
@SculkExperimental
public fun BootstrapContext.registerDialog(
    key: Key,
    spec: DialogSpec,
    placements: Set<DialogPlacement> = emptySet(),
    text: Text = Text.DEFAULT,
    canPress: (Player) -> Boolean,
): SculkResult<Unit> = RegisteredDialogs.register(this, key, spec, placements, text, canPress)

/**
 * The dialogs this plugin registered at bootstrap, which shares its class loader with the plugin. The
 * entries are process-wide because bootstrap runs once, before any runtime, and the server's dialog
 * registry keeps them until it stops; everything a press touches at run time belongs to a [Dialogs].
 */
internal object RegisteredDialogs {
    class Registered(val spec: DialogSpec, val placements: Set<DialogPlacement>, val canPress: ((Player) -> Boolean)?)

    val entries = ConcurrentHashMap<Key, Registered>()

    fun register(
        context: BootstrapContext,
        key: Key,
        spec: DialogSpec,
        placements: Set<DialogPlacement>,
        text: Text,
        canPress: ((Player) -> Boolean)?,
    ): SculkResult<Unit> {
        val adapter = DialogAdapters.create() ?: return SculkFailure.UnsupportedCapability("Registered dialogs", "added in Paper 1.21.7")
        // Registered entries would be opened by key before every dialog of the registry exists; inline ones travel with the list.
        require(spec.registeredEntries.isEmpty()) { "a registered list's entries must be dialog specs, not keys" }
        val entry = Registered(spec, placements.toSet(), canPress)
        require(entries.putIfAbsent(key, entry) == null) { "the dialog $key is already registered" }
        adapter.register(context, key, spec, text, placements)
        return SculkResult.ok()
    }

    /** Whether a press is let through, and the showing it answered when Sculk showed the dialog. */
    class Admission(val showing: DialogShowings.Showing?)

    /**
     * Whether a press of [key]'s button by [player] may run: a dialog with no placements only for
     * the latest showing Sculk made to that player, of it or of a list that opens it, once; one with
     * placements for anyone.
     */
    fun admits(showings: DialogShowings, player: UUID, key: Key, entry: Registered, press: DialogPress): Admission? {
        val shown = showings.answerRegistered(player, key, press)
        return if (shown != null || entry.placements.isNotEmpty()) Admission(shown) else null
    }

    /** Runs a press on the player's thread: the button's handler, then where it leads. */
    fun interface Act {
        fun run(player: Player, showing: DialogShowings.Showing?, spec: DialogSpec, button: DialogButton, answers: Map<String, Any?>)
    }

    /**
     * Routes presses of [plugin]'s dialogs to [act] until the returned handle closes. One Dialogs per runtime
     * listens, so a button runs once per press. Closing drops every showing and trail: Paper keeps unexpired
     * callbacks past the plugin's life, and dropping the handlers lets the old code be collected.
     */
    fun listen(
        plugin: Plugin,
        adapter: DialogAdapter,
        showings: DialogShowings,
        trails: DialogTrails,
        onPlayer: (Player, () -> Unit) -> Unit,
        act: Act,
    ): AutoCloseable {
        val quits = object : Listener {
            @EventHandler
            fun onQuit(event: PlayerQuitEvent) {
                showings.forget(event.player.uniqueId, Answer.Reason.LEFT)
                trails.forget(event.player.uniqueId)
            }
        }
        plugin.server.pluginManager.registerEvents(quits, plugin)
        val clicks = adapter.listen(plugin, { entries[it]?.spec }) { player, key, press ->
            val entry = entries[key] ?: return@listen
            // A press naming a button the dialog lacks never uses up the showing.
            val pressed = entry.spec.pressed(press) ?: return@listen
            val admission = admits(showings, player.uniqueId, key, entry, press) ?: return@listen
            if (!player.isOnline || !plugin.isEnabled) return@listen
            onPlayer(player) {
                val allowed = try {
                    entry.canPress?.invoke(player) != false
                } catch (failure: Exception) {
                    plugin.logger.log(Level.SEVERE, "A dialog press check for '${pressed.button.label}' failed for ${player.name}", failure)
                    false
                }
                if (allowed) act.run(player, admission.showing, pressed.spec, pressed.button, press.values)
            }
        }
        return AutoCloseable {
            HandlerList.unregisterAll(quits)
            clicks.close()
            showings.clear()
            trails.clear()
        }
    }
}
