@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text
import java.util.logging.Level

/** Shows a dialog on a server that has them (ADR-0028). Not API. */
@SculkInternal
public interface DialogAdapter {
    /**
     * Shows [spec] to [player] rendered with [text] and [values]; [answer] receives each press of a button
     * that answers, of the dialog or of an inline list entry, with each input's raw value (String, Boolean
     * or Float), on whatever thread Paper reports it.
     */
    public fun show(player: Player, spec: DialogSpec, text: Text, values: TagResolver, answer: (DialogPress) -> Unit)

    public fun close(player: Player)

    /** Registers [spec] as [key] at bootstrap; a button that answers sends the custom click `<key>/button/<n>`. */
    public fun register(context: BootstrapContext, key: Key, spec: DialogSpec, text: Text, placements: Set<DialogPlacement>)

    /** Shows the registered dialog [key]; false when the server has none by that key. */
    public fun showRegistered(player: Player, key: Key): Boolean

    /** Whether the server has a dialog registered as [key]. */
    public fun exists(key: Key): Boolean

    /**
     * Reports each press of a registered dialog's button that [lookup] knows to [answer], with the
     * dialog's key, on whatever thread Paper reports it, until the returned handle closes, which also
     * forgets every showing. Presses in dialogs [show] showed reach their own answer through the same
     * listener, so call this before the first [show].
     */
    public fun listen(
        plugin: Plugin,
        lookup: (Key) -> DialogSpec?,
        answer: (player: Player, key: Key, press: DialogPress) -> Unit,
    ): AutoCloseable
}

/**
 * The [Dialogs] of [runtime]'s plugin: made on the first call, the same instance on every later one.
 * Dialogs render with [text], `Text()` unless the first call gave one; a later call naming a
 * different one throws [IllegalStateException].
 */
@SculkStable
public fun Dialogs(runtime: PaperRuntime, text: Text? = null): Dialogs {
    val dialogs = runtime.service(Dialogs::class) { Dialogs(runtime.plugin, runtime.ownerTasks, runtime.scope.resources, text ?: Text()) }
    requireSameOption("Dialogs", "text", text, dialogs.text)
    return dialogs
}

/**
 * Shows [DialogSpec]s. Answers run on the player's own thread: the main thread on Paper, the
 * player's region thread on Folia and Canvas.
 *
 * A showing is answered at most once, by the first button press that arrives, and only while it is
 * the latest dialog shown to that player: presses of an older showing, of a closed one, or after
 * the player left run nothing, whatever callbacks the client sends. A list's entries open on the
 * client and answer through the list's showing, once for the list and all its entries together.
 */
@SculkStable
public class Dialogs internal constructor(
    private val plugin: Plugin,
    private val tasks: OwnerTasks,
    scope: ResourceScope,
    internal val text: Text,
) {
    // Per Dialogs, so per runtime: a reload starts with no showings, trails or handlers of the old plugin.
    private val adapter = DialogAdapters.create()
    private val showings = DialogShowings()
    private val trails = DialogTrails()

    init {
        adapter?.let { shown ->
            val listening = RegisteredDialogs.listen(plugin, shown, showings, trails, ::onPlayer) {
                    player,
                    showing,
                    spec,
                    button,
                    answers,
                ->
                act(player, showing, spec, button, answers, TagResolver.empty())
            }
            scope.own(listening)
        }
    }

    /** Whether this server can show dialogs (Paper 1.21.7 and later). */
    public val isAvailable: Boolean get() = adapter != null

    /**
     * Shows [spec] to [player], from any thread. Where dialogs do not exist it shows the spec's
     * fallback instead, and without one returns [SculkFailure.UnsupportedCapability]. A list naming a
     * registered dialog the server does not have returns [SculkFailure.InvalidInput].
     */
    public fun show(player: Player, spec: DialogSpec): SculkResult<Unit> = present(player, spec, TagResolver.empty(), null, back = false)

    /**
     * Shows [spec] as [show] above does, with [values] as placeholders in every title, paragraph,
     * label and tooltip, never parsed as markup: a price or a player's name enters the dialog this way.
     */
    @SculkExperimental
    public fun show(player: Player, spec: DialogSpec, values: Map<String, Any?>): SculkResult<Unit> =
        present(player, spec, text.placeholders(values), null, back = false)

    private fun present(
        player: Player,
        spec: DialogSpec,
        values: TagResolver,
        from: DialogShowings.Showing?,
        back: Boolean,
    ): SculkResult<Unit> {
        val shown = adapter
        if (shown == null) {
            val fallback = spec.fallback ?: return SculkFailure.UnsupportedCapability("Dialogs", "added in Paper 1.21.7")
            onPlayer(player) { fallback(player) }
            return SculkResult.ok()
        }
        spec.registeredEntries.firstOrNull { !shown.exists(it) }?.let { missing ->
            return SculkFailure.InvalidInput("dialog list", "a registered dialog", missing.asString())
        }
        onPlayer(player) {
            val showing = showings.begin(player.uniqueId, spec.registeredEntries)
            trails.shown(showing, { previous -> present(player, spec, values, previous, back = true) }, from, back)
            showing.onAnswer = handler@{ press ->
                val pressed = spec.pressed(press.entry) ?: return@handler
                val button = pressed.buttons.getOrNull(press.button) ?: return@handler
                if (!plugin.isEnabled || !player.isOnline) return@handler
                onPlayer(player) { act(player, showing, pressed, button, press.values, values) }
            }
            // Security boundary: the client picks which callbacks to send; one press of the latest showing counts.
            shown.show(player, spec, text, values) { press -> showings.press(showing, press) }
        }
        return SculkResult.ok()
    }

    /**
     * Shows the dialog registered as [key] (see [registerDialog]), from any thread. Returns
     * [SculkFailure.UnsupportedCapability] where dialogs do not exist and [SculkFailure.InvalidInput]
     * when this plugin registered no dialog by that key.
     */
    public fun show(player: Player, key: Key): SculkResult<Unit> = presentRegistered(player, key, null, back = false)

    private fun presentRegistered(player: Player, key: Key, from: DialogShowings.Showing?, back: Boolean): SculkResult<Unit> {
        val shown = adapter ?: return SculkFailure.UnsupportedCapability("Dialogs", "added in Paper 1.21.7")
        if (!RegisteredDialogs.entries.containsKey(key)) {
            return SculkFailure.InvalidInput("dialog", "a dialog this plugin registered", key.asString())
        }
        onPlayer(player) {
            val showing = showings.begin(player.uniqueId, key)
            trails.shown(showing, { previous -> presentRegistered(player, key, previous, back = true) }, from, back)
            shown.showRegistered(player, key)
        }
        return SculkResult.ok()
    }

    /** Closes whatever dialog [player] has open; a press of it that arrives later runs nothing. */
    public fun close(player: Player) {
        showings.forget(player.uniqueId)
        trails.forget(player.uniqueId)
        adapter?.let { shown -> onPlayer(player) { shown.close(player) } }
    }

    /**
     * Runs a press [showing] let through on the player's thread: the button's handler, then where it
     * leads. [showing] is null for a registered dialog a player opened from the pause screen or quick
     * actions, which starts no trail.
     */
    private fun act(
        player: Player,
        showing: DialogShowings.Showing?,
        spec: DialogSpec,
        button: DialogButton,
        answers: Map<String, Any?>,
        values: TagResolver,
    ) {
        try {
            button.onPress?.invoke(DialogResponse(player, spec, answers))
        } catch (failure: Exception) {
            plugin.logger.log(Level.SEVERE, "A dialog button '${button.label}' failed for ${player.name}", failure)
            return
        }
        when (val action = button.action) {
            is DialogButtonAction.Show -> {
                val result = when (val target = action.target) {
                    is DialogEntry.Inline -> present(player, target.spec, values, showing, back = false)
                    is DialogEntry.Registered -> presentRegistered(player, target.key, showing, back = false)
                }
                if (result is SculkFailure) {
                    plugin.logger.warning(
                        "A dialog button '${button.label}' could not show its dialog: ${result.message}",
                    )
                }
            }

            DialogButtonAction.Back -> {
                val previous = showing?.let(trails::back)
                if (previous != null) previous.show(showing) else close(player)
            }

            else -> {}
        }
    }

    // A press can arrive after the plugin disabled, when the hop is refused; there is nothing left to run.
    private fun onPlayer(player: Player, action: () -> Unit) {
        tasks.onEntity(player, action = action)
    }
}

internal object DialogAdapters {
    private const val MODERN_ADAPTER = "studio.sculk.dialog.adapter.PaperDialogAdapter"

    // Probed once: the dialog API exists from Paper 1.21.7, and the adapter is compiled against the
    // newest anchor, so it is never linked where the API is missing.

    private val available: Boolean by lazy {
        runCatching { Class.forName("io.papermc.paper.dialog.Dialog", false, DialogAdapters::class.java.classLoader) }.isSuccess
    }

    /** A new adapter, holding no showing yet, or null where the server has no dialogs. */
    fun create(): DialogAdapter? = if (available) {
        Class.forName(MODERN_ADAPTER, true, DialogAdapters::class.java.classLoader).getDeclaredConstructor().newInstance() as DialogAdapter
    } else {
        null
    }
}
