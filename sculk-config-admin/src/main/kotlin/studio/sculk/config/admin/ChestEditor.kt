@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.menu
import studio.sculk.item.ItemSpec
import studio.sculk.prompt.TextQuestion
import studio.sculk.prompt.textQuestion
import studio.sculk.task.Answer
import studio.sculk.text.Text

/**
 * Where an operator is in the chest editor: a stack of the sections they opened, the deepest last, each at the page
 * it shows. Back pops one, so a section, and later an entry of a list, opens beneath the one it came from.
 */
internal data class EditorState(val trail: List<Stop> = listOf(Stop("", 0))) {
    data class Stop(val section: String, val page: Int)

    val here: Stop get() = trail.last()

    fun into(section: String): EditorState = copy(trail = trail + Stop(section, 0))

    fun up(): EditorState = if (trail.size > 1) copy(trail = trail.dropLast(1)) else this

    fun turn(page: Int): EditorState = copy(trail = trail.dropLast(1) + here.copy(page = page))
}

/**
 * The changes one open editor holds and has not saved, by setting path: the one place edits gather before the one
 * save, so a section, and later a list entry, changes the same draft. Thread-safe: clicks stage on the player's
 * thread and a save completes off it.
 */
internal class Draft {
    private val edits = LinkedHashMap<String, String>()

    // Written on the player's thread, read when the menu closes, so a close the editor caused discards nothing.
    @Volatile var asking: Boolean = false

    @Volatile var saving: Boolean = false

    @Synchronized fun snapshot(): Map<String, String> = LinkedHashMap(edits)

    @Synchronized fun find(path: String): String? = edits[path]

    @Synchronized fun put(path: String, value: String) {
        edits[path] = value
    }

    @Synchronized fun remove(path: String) {
        edits.remove(path)
    }

    /** Forgets each change of [saved] still staged with the value saved; one staged again meanwhile stays. */
    @Synchronized fun forget(saved: Map<String, String>) {
        saved.forEach { (path, value) -> if (edits[path] == value) edits.remove(path) }
    }

    @Synchronized fun clear(): Int = edits.size.also { edits.clear() }

    @Synchronized fun count(prefix: String = ""): Int = edits.keys.count { prefix.isEmpty() || it.startsWith("$prefix.") }
}

/** What the chest editor needs from the server: overridden by unit tests, which have none. */
internal interface EditorHost {
    /** The longest text [ask] takes. */
    val textCapacity: Int

    /** Asks [player] [question] where they can answer it. */
    suspend fun ask(player: Player, question: TextQuestion): Answer<String>

    /** Starts [block] on the clicking player's thread, outliving the menu, as [MenuClick.launch] does. */
    fun launch(click: MenuClick<EditorState>, block: suspend () -> Unit)

    /** Shows [spec] at [state] to [player] again, after a question closed it. */
    fun reopen(player: Player, spec: MenuSpec<EditorState>, state: EditorState)
}

/**
 * The shared save path of both front ends: checks the permission again on the player's thread, writes through
 * [ConfigFile.update] off it with [schedule], tells the player the outcome, and runs the saved callback.
 */
internal class Saves(
    private val text: Text,
    private val allowed: (Player) -> Boolean,
    private val onSaved: ((ConfigAdminEdit) -> Unit)?,
    /** Runs the work off every tick thread, or `refused` when the plugin is shutting down. */
    private val schedule: (work: () -> Unit, refused: () -> Unit) -> Unit,
    private val owner: String,
) {
    /**
     * Saves [changes] to [file] for [player], called on the player's thread; [then] runs with whether they were saved,
     * on whichever thread the outcome was known.
     */
    fun save(player: Player, file: ConfigFile<*>, changes: Map<String, String>, then: (Boolean) -> Unit = {}) {
        if (changes.isEmpty()) {
            player.sendMessage(text.render("<muted>Nothing changed."))
            then(false)
            return
        }
        // Security boundary: the editor may have stayed open after its permission was taken away.
        if (!allowed(player)) {
            player.sendMessage(text.render("<danger>Not saved: <reason>", "reason" to "you may no longer edit this configuration."))
            then(false)
            return
        }
        val refused = {
            player.sendMessage(text.render("<danger>Not saved: <reason>", "reason" to "$owner is shutting down."))
            then(false)
        }
        schedule({
            var saved = false
            try {
                when (val result = file.update(changes)) {
                    is SculkResult.Success -> {
                        saved = true
                        player.sendMessage(text.render("<success>Saved <count> setting(s).", "count" to changes.size))
                        onSaved?.invoke(ConfigAdminEdit(player, file, changes.keys.toList()))
                    }

                    is SculkFailure -> player.sendMessage(text.render("<danger>Not saved: <reason>", "reason" to result.message))
                }
            } finally {
                then(saved)
            }
        }, refused)
    }
}

/**
 * The chest front end of [ConfigAdmin] for one file: a menu of pages with an item per setting and per nested
 * section. Clicks stage changes in a [Draft], each checked as a save would check it; Save writes them all at once
 * through [Saves], as the dialog's Save does, and Discard drops them. Built per open, on any thread; the menu runs on
 * the player's thread.
 */
internal class ChestEditor(
    private val file: ConfigFile<*>,
    title: String,
    private val look: EditorLook,
    private val text: Text,
    private val editable: (ConfigField) -> Boolean,
    private val saves: Saves,
    private val host: EditorHost,
) {
    private val draft = Draft()
    private val rows = look.rows
    private val contentSlots = (0 until (rows - 1) * COLUMNS).toList()
    private val base = (rows - 1) * COLUMNS

    val spec: MenuSpec<EditorState> = menu<EditorState>(MenuLayout.chest(rows)) {
        this.text = this@ChestEditor.text
        title("<primary>$title<muted><where>") { state ->
            val section = state.here.section
            mapOf("where" to if (section.isEmpty()) "" else " › $section")
        }
        render { state -> draw(state) }
        onClose { _, player ->
            val count = draft.count()
            if (!draft.asking && !draft.saving && count > 0) {
                player.sendMessage(text.render("<warning>Closed without saving: <count> change(s) discarded.", "count" to count))
            }
        }
    }

    private fun fields(): List<ConfigField> = file.fields().filter(editable)

    private fun MenuRender<EditorState>.draw(state: EditorState) {
        val here = state.here
        val entries = entries(fields(), here.section)
        val page = paginate(contentSlots, entries, here.page, ::icon) { entry ->
            when (entry) {
                is Entry.Setting -> edit(this, entry.field.path)
                is Entry.Section -> update { it.into(entry.path) }
            }
        }
        val pending = draft.count()
        val used = mutableSetOf<Int>()
        fun button(slot: Int, item: ItemSpec, onClick: MenuClick<EditorState>.() -> Unit) {
            slot(base + slot, item, onClick)
            used += base + slot
        }
        if (state.trail.size > 1) button(BACK, look.back) { update { it.up() } }
        if (page.hasPrevious) button(PREVIOUS, look.previous) { update { it.turn(page.number - 1) } }
        if (page.hasNext) button(NEXT, look.next) { update { it.turn(page.number + 1) } }
        button(SAVE, look.save.with { value("count", pending) }) { save(this) }
        if (pending > 0) button(DISCARD, look.discard.with { value("count", pending) }) { discard(this) }
        look.filler?.let { filler -> (base until base + COLUMNS).filter { it !in used }.forEach { slot(it, filler) } }
    }

    private fun icon(entry: Entry): ItemSpec = when (entry) {
        is Entry.Setting -> settingIcon(entry.field)
        is Entry.Section -> sectionIcon(entry)
    }

    private fun settingIcon(field: ConfigField): ItemSpec {
        val staged = draft.find(field.path)
        val shown = staged ?: field.current
        val locked = lockedReason(field)
        val editor = FieldEditors.of(field)
        val style = if (locked != null) look.locked else editor.style(field, shown, look)
        val hint = locked ?: editor.hint(field, typing = typeable(shown))
        val current = when {
            field.secret -> if (staged != null) "(changed)" else "(secret)"
            else -> clip(shown)
        }
        val saved = if (field.secret) "(secret)" else clip(field.current)
        val bounds = bounds(field)
        return style.spec.with {
            name = style.name ?: "<primary><setting>"
            lore(style.lore.ifEmpty { defaultLore(field, staged != null, bounds) })
            value("setting", field.path.substringAfterLast('.'))
            value("path", field.path)
            value("current", current)
            value("saved", saved)
            value("bounds", bounds)
            value("hint", hint)
            value("comment", field.comment.joinToString(" "))
            field.comment.forEachIndexed { index, line -> value("comment-$index", line) }
        }
    }

    private fun defaultLore(field: ConfigField, unsaved: Boolean, bounds: String): List<String> = buildList {
        if (unsaved) {
            add("<warning><current> <muted>(unsaved)")
            add("<muted>Saved: <saved>")
        } else {
            add("<value><current>")
        }
        field.comment.indices.forEach { add("<muted><comment-$it>") }
        if (bounds.isNotEmpty()) add("<muted><bounds>")
        add("<secondary><hint>")
    }

    private fun sectionIcon(section: Entry.Section): ItemSpec {
        val unsaved = draft.count(section.path)
        return look.section.spec.with {
            name = look.section.name ?: "<primary><setting>"
            lore(
                look.section.lore.ifEmpty {
                    listOfNotNull(
                        "<muted><count> setting(s)",
                        "<warning><unsaved> unsaved".takeIf { unsaved > 0 },
                        "<secondary>Click to open.",
                    )
                },
            )
            value("setting", section.path.substringAfterLast('.'))
            value("path", section.path)
            value("count", section.fields.size)
            value("unsaved", unsaved)
        }
    }

    /** Why [field] is edited only in the file, as a line of lore, or null when the menu edits it. */
    private fun lockedReason(field: ConfigField): String? = when {
        // Editing it here would replace the environment placeholder with a literal value.
        field.fromEnvironment -> "Set from the environment; edit it in the file."

        field.kind == ConfigField.Kind.TEXT && !typeable(field.current) -> "Too long to edit here; edit it in the file."

        else -> null
    }

    private fun typeable(value: String): Boolean = value.length <= host.textCapacity

    private fun inFile(player: Player, field: ConfigField, reason: String) {
        player.sendMessage(text.render("<muted><setting>: <reason>", "setting" to field.path, "reason" to reason))
    }

    private fun edit(click: MenuClick<EditorState>, path: String) {
        // Read again at the click, so a reload since the draw edits the file's present value.
        val field = fields().firstOrNull { it.path == path } ?: return click.refresh()
        val locked = lockedReason(field)
        if (locked != null) {
            inFile(click.player, field, locked)
            return
        }
        FieldEditors.of(field).click(click.click, Edit(click, field))
    }

    private inner class Edit(private val click: MenuClick<EditorState>, override val field: ConfigField) : FieldEdit {
        override val shown: String get() = this@Edit.field.let { setting -> draft.find(setting.path) ?: setting.current }

        override fun stage(value: String) {
            if (stage(click.player, field, value)) click.refresh()
        }

        override fun refuse(template: String, vararg values: Pair<String, Any?>) {
            click.player.sendMessage(text.render(template, *values))
        }

        override fun type(initial: String, allowEmpty: Boolean) {
            if (!typeable(initial)) return inFile(click.player, field, "edit it in the file.")
            ask(click, field, initial, allowEmpty)
        }
    }

    /**
     * Stages [value] for [field] after checking every staged change with it as a save would, and tells [player]
     * why when it is refused, keeping the old value. A value equal to the file's, or an empty secret, unstages it.
     */
    private fun stage(player: Player, field: ConfigField, value: String): Boolean {
        val unchanged = if (field.secret) value.isEmpty() else value == field.current
        if (unchanged) {
            draft.remove(field.path)
            return true
        }
        val changes = draft.snapshot() + (field.path to value)
        return when (val checked = file.check(changes)) {
            is SculkResult.Success -> {
                draft.put(field.path, value)
                true
            }

            is SculkFailure -> {
                player.sendMessage(text.render("<danger>Not changed: <reason>", "reason" to checked.message))
                false
            }
        }
    }

    // The question replaces the menu; the menu comes back with the draft once it is answered or closed.
    private fun ask(click: MenuClick<EditorState>, field: ConfigField, initial: String, allowEmpty: Boolean) {
        val player = click.player
        val state = click.state
        val limit = minOf(host.textCapacity, textLimit(initial) ?: host.textCapacity)
        draft.asking = true
        host.launch(click) {
            try {
                var typed = initial
                while (true) {
                    val question = question(field, typed, limit, allowEmpty)
                    when (val answer = host.ask(player, question)) {
                        is Answer.Given -> {
                            typed = answer.value
                            if (stage(player, field, typed)) break
                        }

                        is Answer.Cancelled -> when (answer.reason) {
                            Answer.Reason.CLOSED, Answer.Reason.TIMED_OUT -> break

                            Answer.Reason.UNSUPPORTED -> {
                                inFile(player, field, "edit it in the file.")
                                break
                            }

                            else -> return@launch
                        }
                    }
                }
                host.reopen(player, spec, state)
            } finally {
                draft.asking = false
            }
        }
    }

    private fun question(field: ConfigField, initial: String, limit: Int, allowEmpty: Boolean): TextQuestion =
        textQuestion("<primary>Set <setting>") {
            values = mapOf("setting" to field.path)
            this.initial = initial
            maxLength = limit
            this.allowEmpty = allowEmpty
            label = field.path
        }

    private fun save(click: MenuClick<EditorState>) {
        val changes = draft.snapshot()
        draft.saving = true
        saves.save(click.player, file, changes) { saved ->
            if (saved) draft.forget(changes)
            draft.saving = false
            click.refresh()
        }
    }

    private fun discard(click: MenuClick<EditorState>) {
        val count = draft.clear()
        click.player.sendMessage(text.render("<muted>Discarded <count> change(s).", "count" to count))
        click.refresh()
    }

    private companion object {
        const val COLUMNS = 9
        const val BACK = 0
        const val PREVIOUS = 3
        const val SAVE = 4
        const val NEXT = 5
        const val DISCARD = 8
    }
}

/** One item of a section's page: a setting, or a section nested in it, which a click opens. */
internal sealed interface Entry {
    data class Setting(val field: ConfigField) : Entry

    data class Section(val path: String, val fields: List<ConfigField>) : Entry
}

/** What the section at [section] shows, in the file's order: its own settings, and each nested section once, where its first setting is. */
internal fun entries(fields: List<ConfigField>, section: String): List<Entry> {
    val prefix = if (section.isEmpty()) "" else "$section."
    val order = LinkedHashMap<String, MutableList<ConfigField>>()
    val sections = HashSet<String>()
    for (field in fields) {
        if (!field.path.startsWith(prefix)) continue
        val rest = field.path.removePrefix(prefix)
        val dot = rest.indexOf('.')
        val key = if (dot < 0) field.path else (prefix + rest.substring(0, dot)).also { sections += it }
        order.getOrPut(key) { mutableListOf() } += field
    }
    return order.map { (path, held) -> if (path in sections) Entry.Section(path, held.toList()) else Entry.Setting(held.single()) }
}

/** [value] cut to what a line of lore shows well, with an ellipsis; `(empty)` for nothing. */
internal fun clip(value: String): String = when {
    value.isEmpty() -> "(empty)"
    value.length > LORE_VALUE -> value.take(LORE_VALUE - 1) + "…"
    else -> value
}

private const val LORE_VALUE = 48
