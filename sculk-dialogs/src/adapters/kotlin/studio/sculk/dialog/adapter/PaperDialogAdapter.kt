@file:OptIn(SculkExperimental::class)

package studio.sculk.dialog.adapter

import io.papermc.paper.connection.PlayerGameConnection
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.dialog.DialogResponseView
import io.papermc.paper.event.player.PlayerCustomClickEvent
import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput
import io.papermc.paper.registry.data.dialog.input.TextDialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import io.papermc.paper.registry.event.RegistryEvents
import io.papermc.paper.registry.keys.tags.DialogTagKeys
import io.papermc.paper.tag.TagEntry
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.DialogAdapter
import studio.sculk.dialog.DialogInput
import studio.sculk.dialog.DialogPlacement
import studio.sculk.dialog.DialogSpec
import studio.sculk.registry.composeRegistry
import studio.sculk.text.Text
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import io.papermc.paper.registry.data.dialog.input.DialogInput as PaperInput

/** Paper 1.21.7 and later. Instantiated by name only, after a probe found the dialog API. */
internal class PaperDialogAdapter : DialogAdapter {
    private val showings = ConcurrentHashMap<String, Showing>()

    override fun show(
        player: Player,
        spec: DialogSpec,
        text: Text,
        values: TagResolver,
        answer: (button: Int, values: Map<String, Any?>) -> Unit,
    ) {
        val render = { template: String -> text.render(template, values) }
        val now = System.nanoTime()
        showings.values.removeIf { now - it.shownAt > LIFETIME_NANOS }
        val id = UUID.randomUUID().toString().replace("-", "")
        showings[id] = Showing(player.uniqueId, spec, answer, now)
        // A custom click by key, routed by the plugin's own listener: a click callback would be held by Paper,
        // with the plugin's classes, until it expired, even after the plugin is disabled.
        val type = type(spec, render) { index -> DialogAction.customClick(Key.key(SHOWN, "$id$BUTTON$index"), null) }
        player.showDialog(Dialog.create { factory -> factory.empty().base(base(spec, render)).type(type) })
    }

    override fun close(player: Player) {
        player.closeDialog()
    }

    override fun register(context: BootstrapContext, key: Key, spec: DialogSpec, text: Text, placements: Set<DialogPlacement>) {
        val typed = TypedKey.create(RegistryKey.DIALOG, key)
        // A registered dialog outlives any callback, so its buttons send a key the listener routes.
        val render = { template: String -> text.render(template) }
        val type = type(spec, render) { index -> DialogAction.customClick(Key.key(key.namespace(), "${key.value()}$BUTTON$index"), null) }
        val base = base(spec, render)
        context.composeRegistry(RegistryEvents.DIALOG) { registry -> registry.register(typed) { builder -> builder.base(base).type(type) } }
        if (placements.isEmpty()) return
        context.lifecycleManager.registerEventHandler(LifecycleEvents.TAGS.preFlatten(RegistryKey.DIALOG)) { event ->
            placements.forEach { placement ->
                val tag = when (placement) {
                    DialogPlacement.PAUSE_SCREEN -> DialogTagKeys.PAUSE_SCREEN_ADDITIONS
                    DialogPlacement.QUICK_ACTIONS -> DialogTagKeys.QUICK_ACTIONS
                }
                event.registrar().addToTag(tag, listOf(TagEntry.valueEntry(typed)))
            }
        }
    }

    override fun showRegistered(player: Player, key: Key): Boolean {
        val dialog = RegistryAccess.registryAccess().getRegistry(RegistryKey.DIALOG).get(key) ?: return false
        player.showDialog(dialog)
        return true
    }

    override fun listen(
        plugin: Plugin,
        lookup: (Key) -> DialogSpec?,
        answer: (player: Player, key: Key, button: Int, values: Map<String, Any?>) -> Unit,
    ) {
        val listener = object : Listener {
            @EventHandler
            fun onClick(event: PlayerCustomClickEvent) {
                // Clicks during configuration have no player to answer for.
                val player = (event.commonConnection as? PlayerGameConnection)?.player ?: return
                val id = event.identifier
                val at = id.value().lastIndexOf(BUTTON)
                if (at < 0) return
                val button = id.value().substring(at + BUTTON.length).toIntOrNull() ?: return
                if (id.namespace() == SHOWN) {
                    answerShown(player, id.value().substring(0, at), button, event.dialogResponseView)
                    return
                }
                val key = Key.key(id.namespace(), id.value().substring(0, at))
                val spec = lookup(key) ?: return
                answer(player, key, button, event.dialogResponseView?.let { read(spec, it) } ?: emptyMap())
            }
        }
        plugin.server.pluginManager.registerEvents(listener, plugin)
    }

    // One answer per showing, and only from the player it was shown to: the id travels through the client.
    private fun answerShown(player: Player, id: String, button: Int, view: DialogResponseView?) {
        val showing = showings[id]?.takeIf { it.player == player.uniqueId } ?: return
        if (!showings.remove(id, showing) || System.nanoTime() - showing.shownAt > LIFETIME_NANOS) return
        showing.answer(button, view?.let { read(showing.spec, it) } ?: emptyMap())
    }

    private class Showing(val player: UUID, val spec: DialogSpec, val answer: (Int, Map<String, Any?>) -> Unit, val shownAt: Long)

    private fun base(spec: DialogSpec, render: (String) -> Component): DialogBase = DialogBase.builder(render(spec.title))
        .canCloseWithEscape(spec.canCloseWithEscape)
        .body(spec.body.map { DialogBody.plainMessage(render(it)) })
        .inputs(spec.inputs.map { input(it, render) })
        .build()

    private fun type(spec: DialogSpec, render: (String) -> Component, action: (index: Int) -> DialogAction): DialogType {
        val buttons = spec.buttons.mapIndexed { index, button ->
            ActionButton.builder(render(button.label))
                .apply { button.tooltip?.let { tooltip(render(it)) } }
                .action(action(index))
                .build()
        }
        return when (buttons.size) {
            1 -> DialogType.notice(buttons.single())
            2 -> DialogType.confirmation(buttons[0], buttons[1])
            else -> DialogType.multiAction(buttons).columns(2).build()
        }
    }

    private fun input(input: DialogInput, render: (String) -> Component): PaperInput = when (input) {
        is DialogInput.Text -> PaperInput.text(input.key, render(input.label))
            .initial(input.initial)
            .maxLength(input.maxLength)
            .apply { if (input.lines > 1) multiline(TextDialogInput.MultilineOptions.create(input.lines, null)) }
            .build()

        is DialogInput.Toggle -> PaperInput.bool(input.key, render(input.label)).initial(input.initial).build()

        is DialogInput.Number -> PaperInput.numberRange(input.key, render(input.label), input.range.start, input.range.endInclusive)
            .apply { input.step?.let { step(it) } }
            .apply { input.initial?.let { initial(it) } }
            .build()

        is DialogInput.Amount -> PaperInput.text(input.key, render(input.label))
            .initial(input.initial?.let(input.amounts::compact).orEmpty())
            .maxLength(input.maxLength)
            .build()

        is DialogInput.Choice -> PaperInput.singleOption(
            input.key,
            render(input.label),
            input.options.map { (id, label) -> SingleOptionDialogInput.OptionEntry.create(id, render(label), id == input.initial) },
        ).build()
    }

    // The client sends whatever it likes; values are read by declared kind and checked by DialogResponse.
    private fun read(spec: DialogSpec, view: DialogResponseView): Map<String, Any?> = spec.inputs.associate { input ->
        input.key to when (input) {
            is DialogInput.Text, is DialogInput.Amount, is DialogInput.Choice -> view.getText(input.key)
            is DialogInput.Toggle -> view.getBoolean(input.key)
            is DialogInput.Number -> view.getFloat(input.key)
        }
    }

    private companion object {
        const val BUTTON = "/button/"

        // Shown dialogs' buttons send `sculk-dialog:<showing>/button/<n>`; registered dialogs keep their own key.
        const val SHOWN = "sculk-dialog"

        val LIFETIME_NANOS: Long = Duration.ofMinutes(5).toNanos()
    }
}
