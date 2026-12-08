package studio.sculk.dialog

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.plugin.Plugin
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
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
    text: Text = Text(),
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
    text: Text = Text(),
    canPress: (Player) -> Boolean,
): SculkResult<Unit> = RegisteredDialogs.register(this, key, spec, placements, text, canPress)

/** The dialogs this plugin registered at bootstrap, which shares its class loader with the plugin. */
internal object RegisteredDialogs {
    class Registered(val spec: DialogSpec, val placements: Set<DialogPlacement>, val canPress: ((Player) -> Boolean)?)

    val entries = ConcurrentHashMap<Key, Registered>()
    private val listening: MutableSet<Plugin> = ConcurrentHashMap.newKeySet()

    fun register(
        context: BootstrapContext,
        key: Key,
        spec: DialogSpec,
        placements: Set<DialogPlacement>,
        text: Text,
        canPress: ((Player) -> Boolean)?,
    ): SculkResult<Unit> {
        val adapter = DialogAdapters.adapter ?: return SculkFailure.UnsupportedCapability("Registered dialogs", "added in Paper 1.21.7")
        val entry = Registered(spec, placements.toSet(), canPress)
        require(entries.putIfAbsent(key, entry) == null) { "the dialog $key is already registered" }
        adapter.register(context, key, spec, text, placements)
        return SculkResult.ok()
    }

    /**
     * Whether a press of [key]'s button by [player] may run: a dialog with no placements only for
     * the latest showing Sculk made to that player, once; one with placements for anyone.
     */
    fun admits(player: UUID, key: Key, entry: Registered): Boolean {
        val shown = DialogShowings.answerRegistered(player, key)
        return shown || entry.placements.isNotEmpty()
    }

    // One listener per plugin, however many Dialogs it makes, so a button runs once per press.
    fun listen(plugin: Plugin, adapter: DialogAdapter, onPlayer: (Player, () -> Unit) -> Unit) {
        if (!listening.add(plugin)) return
        val quits = object : Listener {
            @EventHandler
            fun onQuit(event: PlayerQuitEvent) {
                DialogShowings.forget(event.player.uniqueId)
            }

            // Paper keeps unexpired callbacks past the plugin's life; dropping the handlers lets the old code be collected.
            @EventHandler
            fun onDisable(event: PluginDisableEvent) {
                if (event.plugin !== plugin) return
                DialogShowings.clear()
                listening.remove(plugin)
            }
        }
        plugin.server.pluginManager.registerEvents(quits, plugin)
        adapter.listen(plugin, { entries[it]?.spec }) { player, key, button, values ->
            val entry = entries[key] ?: return@listen
            if (!admits(player.uniqueId, key, entry)) return@listen
            val onPress = entry.spec.buttons.getOrNull(button)?.onPress ?: return@listen
            if (!player.isOnline) return@listen
            onPlayer(player) {
                try {
                    if (entry.canPress?.invoke(player) != false) onPress(DialogResponse(player, entry.spec, values))
                } catch (failure: Exception) {
                    val label = entry.spec.buttons[button].label
                    plugin.logger.log(Level.SEVERE, "A dialog button '$label' failed for ${player.name}", failure)
                }
            }
        }
    }
}
