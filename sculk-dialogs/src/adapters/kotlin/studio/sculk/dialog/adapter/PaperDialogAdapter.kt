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
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput
import io.papermc.paper.registry.data.dialog.input.TextDialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import io.papermc.paper.registry.keys.tags.DialogTagKeys
import io.papermc.paper.registry.set.RegistrySet
import io.papermc.paper.tag.TagEntry
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.DialogAdapter
import studio.sculk.dialog.DialogAfterAction
import studio.sculk.dialog.DialogButton
import studio.sculk.dialog.DialogButtonAction
import studio.sculk.dialog.DialogEntry
import studio.sculk.dialog.DialogInput
import studio.sculk.dialog.DialogPlacement
import studio.sculk.dialog.DialogPress
import studio.sculk.dialog.DialogSpec
import studio.sculk.registry.composeRegistry
import studio.sculk.text.Text
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import io.papermc.paper.registry.data.dialog.input.DialogInput as PaperInput
import studio.sculk.dialog.DialogBody as SculkBody
import studio.sculk.dialog.DialogType as SculkType

/** Paper 1.21.7 and later. Instantiated by name only, after a probe found the dialog API. */
internal class PaperDialogAdapter : DialogAdapter {
    private val showings = ConcurrentHashMap<String, Showing>()

    override fun show(player: Player, spec: DialogSpec, text: Text, values: TagResolver, answer: (DialogPress) -> Unit) {
        val render = Render(text, values)
        val now = System.nanoTime()
        showings.values.removeIf { now - it.shownAt > LIFETIME_NANOS }
        val id = UUID.randomUUID().toString().replace("-", "")
        showings[id] = Showing(player.uniqueId, spec, answer, now)
        // A custom click by key, routed by the plugin's own listener: a click callback would be held by Paper,
        // with the plugin's classes, until it expired, even after the plugin is disabled.
        player.showDialog(dialog(spec, render) { path -> Key.key(SHOWN, "$id$path") })
    }

    override fun close(player: Player) {
        player.closeDialog()
    }

    override fun register(context: BootstrapContext, key: Key, spec: DialogSpec, text: Text, placements: Set<DialogPlacement>) {
        val typed = TypedKey.create(RegistryKey.DIALOG, key)
        // A registered dialog outlives any callback, so its buttons send a key the listener routes.
        val render = Render(text, TagResolver.empty())
        val clicks = { path: String -> Key.key(key.namespace(), "${key.value()}$path") }
        val base = base(spec, render)
        val type = type(spec, render, clicks)
        context.composeRegistry<Dialog, DialogRegistryEntry.Builder>(RegistryKey.DIALOG) { registry ->
            registry.register(typed) { builder -> builder.base(base).type(type) }
        }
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

    override fun exists(key: Key): Boolean = RegistryAccess.registryAccess().getRegistry(RegistryKey.DIALOG).get(key) != null

    override fun listen(
        plugin: Plugin,
        lookup: (Key) -> DialogSpec?,
        answer: (player: Player, key: Key, press: DialogPress) -> Unit,
    ): AutoCloseable {
        val listener = object : Listener {
            @EventHandler
            fun onClick(event: PlayerCustomClickEvent) {
                // Clicks during configuration have no player to answer for.
                val player = (event.commonConnection as? PlayerGameConnection)?.player ?: return
                val id = event.identifier
                val path = Path.parse(id.value()) ?: return
                if (id.namespace() == SHOWN) {
                    answerShown(player, path, event.dialogResponseView)
                    return
                }
                val key = Key.key(id.namespace(), path.dialog)
                val spec = lookup(key) ?: return
                val pressed = pressed(spec, path.entry) ?: return
                answer(player, key, DialogPress(path.entry, path.button, event.dialogResponseView?.let { read(pressed, it) } ?: emptyMap()))
            }
        }
        plugin.server.pluginManager.registerEvents(listener, plugin)
        return AutoCloseable {
            HandlerList.unregisterAll(listener)
            showings.clear()
        }
    }

    // One answer per showing, and only from the player it was shown to: the id travels through the client.
    private fun answerShown(player: Player, path: Path, view: DialogResponseView?) {
        val showing = showings[path.dialog]?.takeIf { it.player == player.uniqueId } ?: return
        val pressed = pressed(showing.spec, path.entry) ?: return
        if (!showings.remove(path.dialog, showing) || System.nanoTime() - showing.shownAt > LIFETIME_NANOS) return
        showing.answer(DialogPress(path.entry, path.button, view?.let { read(pressed, it) } ?: emptyMap()))
    }

    private fun pressed(spec: DialogSpec, entry: Int?): DialogSpec? =
        if (entry == null) spec else (spec.entries.getOrNull(entry) as? DialogEntry.Inline)?.spec

    private class Showing(val player: UUID, val spec: DialogSpec, val answer: (DialogPress) -> Unit, val shownAt: Long)

    /** Where a custom click points: `<dialog>[/entry/<n>]/button/<n>`, the dialog part being a showing id or a registered key's value. */
    private class Path(val dialog: String, val entry: Int?, val button: Int) {
        companion object {
            fun parse(value: String): Path? {
                val at = value.lastIndexOf(BUTTON)
                if (at < 0) return null
                val button = value.substring(at + BUTTON.length).toIntOrNull()?.takeIf { it >= 0 } ?: return null
                val head = value.substring(0, at)
                val inEntry = head.lastIndexOf(ENTRY)
                if (inEntry < 0) return Path(head, null, button)
                val entry = head.substring(inEntry + ENTRY.length).toIntOrNull()?.takeIf { it >= 0 } ?: return null
                return Path(head.substring(0, inEntry), entry, button)
            }
        }
    }

    private class Render(private val text: Text, private val values: TagResolver) {
        fun text(template: String): Component = text.render(template, values)

        fun item(body: SculkBody.Item) = body.item.create(text, values)
    }

    private fun dialog(spec: DialogSpec, render: Render, clicks: (String) -> Key): Dialog =
        Dialog.create { factory -> factory.empty().base(base(spec, render)).type(type(spec, render, clicks)) }

    private fun base(spec: DialogSpec, render: Render): DialogBase = DialogBase.builder(render.text(spec.title))
        .apply { spec.externalTitle?.let { externalTitle(render.text(it)) } }
        .canCloseWithEscape(spec.canCloseWithEscape)
        .pause(spec.pause)
        .afterAction(
            when (spec.afterAction) {
                DialogAfterAction.CLOSE -> DialogBase.DialogAfterAction.CLOSE
                DialogAfterAction.NONE -> DialogBase.DialogAfterAction.NONE
                DialogAfterAction.WAIT_FOR_RESPONSE -> DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE
            },
        )
        .body(spec.contents.map { body(it, render) })
        .inputs(spec.inputs.map { input(it, render) })
        .build()

    private fun body(body: SculkBody, render: Render): DialogBody = when (body) {
        is SculkBody.Paragraph -> DialogBody.plainMessage(render.text(body.template), body.width)

        is SculkBody.Item -> DialogBody.item(render.item(body))
            .apply { body.description?.let { description(DialogBody.plainMessage(render.text(it))) } }
            .showDecorations(body.showDecorations)
            .showTooltip(body.showTooltip)
            .width(body.width)
            .height(body.height)
            .build()
    }

    /** The dialog's type; [clicks] makes the key a button sends from the path after the dialog's own part. */
    private fun type(spec: DialogSpec, render: Render, clicks: (String) -> Key): DialogType {
        val buttons = spec.buttons.mapIndexed { index, button -> button(button, render) { clicks("$BUTTON$index") } }
        val width = spec.buttonWidth ?: DEFAULT_BUTTON_WIDTH
        return when (spec.type) {
            SculkType.NOTICE -> DialogType.notice(buttons.single())

            SculkType.CONFIRMATION -> DialogType.confirmation(buttons[0], buttons[1])

            SculkType.MULTI_ACTION -> DialogType.multiAction(buttons).columns(spec.columns).build()

            SculkType.SERVER_LINKS -> DialogType.serverLinks(buttons.firstOrNull(), spec.columns, width)

            SculkType.DIALOG_LIST -> {
                val entries = spec.entries.mapIndexed { index, entry ->
                    when (entry) {
                        is DialogEntry.Inline -> dialog(entry.spec, render) { path -> clicks("$ENTRY$index$path") }
                        is DialogEntry.Registered -> RegistryAccess.registryAccess().getRegistry(RegistryKey.DIALOG).getOrThrow(entry.key)
                    }
                }
                DialogType.dialogList(RegistrySet.valueSet(RegistryKey.DIALOG, entries))
                    .apply { buttons.firstOrNull()?.let { exitAction(it) } }
                    .columns(spec.columns)
                    .buttonWidth(width)
                    .build()
            }
        }
    }

    private fun button(button: DialogButton, render: Render, click: () -> Key): ActionButton {
        val action = when (val pressed = button.action) {
            is DialogButtonAction.OpenUrl -> DialogAction.staticAction(ClickEvent.openUrl(pressed.url.uri.toString()))

            is DialogButtonAction.CopyToClipboard -> DialogAction.staticAction(ClickEvent.copyToClipboard(pressed.text))

            is DialogButtonAction.Command -> {
                val line = "/${pressed.command.line}"
                DialogAction.staticAction(if (pressed.suggest) ClickEvent.suggestCommand(line) else ClickEvent.runCommand(line))
            }

            is DialogButtonAction.Answer, is DialogButtonAction.Show, DialogButtonAction.Back -> DialogAction.customClick(click(), null)
        }
        return ActionButton.builder(render.text(button.label))
            .apply { button.tooltip?.let { tooltip(render.text(it)) } }
            .apply { button.width?.let { width(it) } }
            .action(action)
            .build()
    }

    private fun input(input: DialogInput, render: Render): PaperInput = when (input) {
        is DialogInput.Text -> PaperInput.text(input.key, render.text(input.label))
            .initial(input.initial)
            .maxLength(input.maxLength)
            .apply { if (input.lines > 1) multiline(TextDialogInput.MultilineOptions.create(input.lines, null)) }
            .build()

        is DialogInput.Toggle -> PaperInput.bool(input.key, render.text(input.label)).initial(input.initial).build()

        is DialogInput.Number -> PaperInput.numberRange(input.key, render.text(input.label), input.range.start, input.range.endInclusive)
            .apply { input.step?.let { step(it) } }
            .apply { input.initial?.let { initial(it) } }
            .build()

        is DialogInput.Amount -> PaperInput.text(input.key, render.text(input.label))
            .initial(input.initial?.let(input.amounts::compact).orEmpty())
            .maxLength(input.maxLength)
            .build()

        is DialogInput.Choice -> PaperInput.singleOption(
            input.key,
            render.text(input.label),
            input.options.map { (id, label) -> SingleOptionDialogInput.OptionEntry.create(id, render.text(label), id == input.initial) },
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
        const val ENTRY = "/entry/"
        const val DEFAULT_BUTTON_WIDTH = 150

        // Shown dialogs' buttons send `sculk-dialog:<showing>[/entry/<n>]/button/<n>`; registered dialogs keep their own key.
        const val SHOWN = "sculk-dialog"

        val LIFETIME_NANOS: Long = Duration.ofMinutes(5).toNanos()
    }
}
