@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection
import studio.sculk.config.ConfigCollection.Shape
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.config.InvalidConfig
import studio.sculk.getOrNull
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.menu
import studio.sculk.item.ItemSpec
import studio.sculk.item.ItemSpecBuilder
import studio.sculk.prompt.TextQuestion
import studio.sculk.prompt.textQuestion
import studio.sculk.task.Answer
import studio.sculk.text.Text
import java.util.concurrent.atomic.AtomicInteger

/**
 * The chest front end of [ConfigAdmin] for one file: pages of settings and sections, lists and maps with their
 * entries, and a chooser for a setting's choices. Clicks stage [ConfigEdit]s in a [Draft], each checked as it is made;
 * Save writes them all at once through [Saves], as the dialog's Save does, and Discard drops them. Built per open, on
 * any thread; the menu runs on the player's thread.
 */
internal class ChestEditor(
    private val file: ConfigFile<*>,
    title: String,
    private val look: EditorLook,
    private val text: Text,
    private val editable: (ConfigField) -> Boolean,
    private val saves: Saves,
    private val host: EditorHost,
    private val hooks: EntryLooks = EntryLooks(),
    private val messages: ConfigAdminMessages = ConfigAdminMessages(),
) {
    private val draft = Draft()

    // From the first show until the menu closes with no question of the editor's open in its place.
    @Volatile private var live = true

    // The windows shown or about to be: while a question that left the menu open brings up the next, there are two.
    private val windows = AtomicInteger(1)

    // The question the player is asked now, so a close it caused neither ends the editor nor says anything was lost.
    @Volatile private var asking: Any? = null

    /** Whether the player still has this editor: its menu, or a question it asked in its place. */
    val isOpen: Boolean get() = live

    /** How many changes wait to be saved. */
    val unsaved: Int get() = draft.count()

    /** Whether a save of this editor's draft is being written. */
    val saving: Boolean get() = draft.saving

    // Asked whenever a window or a question ends, whichever of the two is last.
    private fun endIfGone() {
        if (!live || asking != null || windows.get() > 0) return
        live = false
        host.ended(this)
    }

    private val rows = look.rows
    private val contentSlots = (0 until (rows - 1) * COLUMNS).toList()
    private val base = (rows - 1) * COLUMNS
    private val lines = look.lines
    private val words = look.words

    // The one delete or clear waiting for its second Q press; any other click drops it. Only the player's thread uses it.
    private var armed: Armed? = null

    @Volatile private var cached: View? = null

    val spec: MenuSpec<EditorState> = menu<EditorState>(MenuLayout.chest(rows)) {
        this.text = this@ChestEditor.text
        title("<primary>$title<muted><where>") { state -> mapOf("where" to crumbs(state.here.section)) }
        // A Q press waiting for its second turns back after CONFIRM_MILLIS; the redraw reads a cached view, so it is cheap.
        tickEvery(TICKS_PER_SECOND)
        render { state -> draw(state) }
        onClose { _, player ->
            val count = draft.count()
            if (asking == null && windows.get() == 1 && !draft.saving && count > 0) {
                text.tell(player, messages.closedUnsaved, "count" to count)
            }
        }
        // Unlike onClose this also runs when the menu never opened, so a refused open leaves no editor behind.
        onLeave { _, _, _ ->
            windows.decrementAndGet()
            endIfGone()
        }
    }

    private class Armed(val path: String, val at: Long, val action: String, val seen: Map<String, ConfigEdit>)

    /** One item of a section's page. */
    private sealed interface Item {
        val path: String

        data class Setting(val field: ConfigField) : Item {
            override val path: String get() = this@Setting.field.path
        }

        /** A section of settings; [optional] when it may be cleared, as a section that may be null can. */
        data class Section(override val path: String, val optional: ConfigCollection?) : Item

        data class Holder(val collection: ConfigCollection) : Item {
            override val path: String get() = collection.path
        }

        data class Unset(val collection: ConfigCollection) : Item {
            override val path: String get() = collection.path
        }
    }

    /**
     * The configuration as the draft would leave it, drawn once per change of the draft or the file: every setting,
     * those the editor shows, the collections, the file's own settings to tell unsaved values, and the first problem a
     * save would refuse. [stale] says why the draft no longer applies to the file, when it does not.
     */
    private inner class View(val version: Long, val value: Any) {
        val all: List<ConfigField>
        val collections: Map<String, ConfigCollection>
        val stale: String?
        val problem: SculkFailure?
        val saved: Map<String, ConfigField> by lazy { file.fields().associateBy { it.path } }
        private val looks = HashMap<String, EntryLook?>()
        private val pages = HashMap<String, List<Item>>()
        private val shown = HashMap<String, Boolean>()
        private val places = HashMap<String, List<Int>>()

        init {
            val edits = draft.all()
            if (edits.isEmpty()) {
                all = file.fields()
                collections = file.collections().associateBy { it.path }
                stale = null
                problem = null
            } else {
                val fields = file.fields(edits)
                val held = file.collections(edits)
                stale = (fields as? SculkFailure ?: held as? SculkFailure)?.let { saves.reason(file, edits, it) }
                all = fields.getOrNull() ?: file.fields()
                collections = (held.getOrNull() ?: file.collections()).associateBy { it.path }
                problem = if (stale == null) file.check(edits) as? SculkFailure else null
            }
        }

        val fields: Map<String, ConfigField> = all.filter(editable).associateBy { it.path }

        // Every path with a setting inside, with one the editor shows inside, with one it keeps out inside, and the collections
        // strictly inside each: a list asks about each of its entries, so none of these may be a walk over the whole file.
        private val known = all.flatMapTo(HashSet()) { EditorPaths.enclosing(it.path) }
        private val reached = fields.keys.flatMapTo(HashSet()) { EditorPaths.enclosing(it) }
        private val keptOut = all.filter { it.path !in fields }.flatMapTo(HashSet()) { EditorPaths.enclosing(it.path) }
        private val nested = HashMap<String, MutableList<String>>().apply {
            collections.keys.forEach { path ->
                (EditorPaths.enclosing(path).drop(1) + "").forEach { getOrPut(it, ::ArrayList) += path }
            }
        }

        /**
         * Whether the editor shows the collection or entry at [path]: when it shows a setting or a collection inside. One
         * with nothing inside is judged by the settings a new entry, or the section once set, would have.
         */
        fun shows(path: String): Boolean = shown.getOrPut(path) {
            when {
                reaches(path) -> true
                path in known || path in nested -> false
                else -> collections[path]?.let(::settingsOfNew)?.any(editable) ?: true
            }
        }

        /** The settings [collection] would gain from a new entry, or a section from being set; null when it has none to tell. */
        private fun settingsOfNew(collection: ConfigCollection): List<ConfigField>? {
            val path = when (collection.shape) {
                Shape.LIST -> collection.pathOf(0)
                Shape.MAP -> collection.pathOf(sampleKey(collection))
                Shape.SECTION, Shape.VALUE -> collection.path
            }
            val edits = if (stale == null) draft.all() else emptyList()
            return file.fields(edits + ConfigEdit.Insert(path)).getOrNull()
                ?.filter { EditorPaths.within(it.path, path) }
                ?.takeIf { it.isNotEmpty() }
        }

        private fun sampleKey(collection: ConfigCollection): String = when (collection.keyKind) {
            ConfigField.Kind.CHOICE -> collection.keyChoices.firstOrNull() ?: "key"
            ConfigField.Kind.WHOLE -> "0"
            else -> "key"
        }

        /** The entries of [collection] the editor shows, by their place in it. */
        fun entriesOf(collection: ConfigCollection): List<Int> =
            places.getOrPut(collection.path) { collection.entries.indices.filter { shows(collection.entries[it]) } }

        // The menu draws again every second while it is open; what a section shows only changes with the view.
        fun items(section: String): List<Item> = pages.getOrPut(section) { items(this, section) }

        /** Whether anything the editor shows lies inside [path]. */
        fun reaches(path: String): Boolean = path in reached || nested[path].orEmpty().any(::shows)

        /**
         * Whether [edit] would carry an entry of a list or map across the editor's filter, which reads paths: a setting it
         * keeps out would show at its new place, or one it shows would be lost from view, where [after] are the settings
         * the edit leaves.
         */
        fun crosses(edit: ConfigEdit, after: Map<String, ConfigField>): Boolean = all.any { field ->
            carried(edit, field.path).any { to -> after[to]?.let { editable(it) != (field.path in fields) } ?: false }
        }

        /** The other places [edit] puts the setting at [path]: its entry copied or renamed, or moved along its list. */
        private fun carried(edit: ConfigEdit, path: String): List<String> {
            fun at(entry: String) = if (EditorPaths.within(path, entry)) path.removePrefix(entry) else null
            return when (edit) {
                is ConfigEdit.Rename -> {
                    val rest = at(edit.path)
                    val map = if (rest == null) null else collections.values.firstOrNull { edit.path in it.entries }
                    if (rest == null || map == null) emptyList() else listOf(map.pathOf(edit.key) + rest)
                }

                is ConfigEdit.Copy -> listOfNotNull(
                    at(edit.from)?.let { edit.path + it },
                    along(edit.path, path) { i, at -> if (i >= at) i + 1 else i },
                )

                is ConfigEdit.Insert -> listOfNotNull(along(edit.path, path) { i, at -> if (i >= at) i + 1 else i })

                is ConfigEdit.Remove -> listOfNotNull(along(edit.path, path) { i, at -> if (i > at) i - 1 else i })

                is ConfigEdit.Move -> listOfNotNull(
                    along(edit.path, path) { i, from ->
                        when {
                            i == from -> edit.to
                            i in (from + 1)..edit.to -> i - 1
                            i in edit.to until from -> i + 1
                            else -> i
                        }
                    },
                )

                else -> emptyList()
            }
        }

        /** Where the setting at [path] goes when [edited], an entry of a list, makes [move] take index to index; null when it stays. */
        private fun along(edited: String, path: String, move: (Int, Int) -> Int): String? {
            if (!edited.endsWith(']')) return null
            val list = edited.substringBeforeLast('[')
            if (!path.startsWith("$list[")) return null
            val end = path.indexOf(']', list.length)
            val index = path.substring(list.length + 1, end).toInt()
            val to = move(index, edited.substring(list.length + 1, edited.length - 1).toInt())
            return if (to == index) null else "$list[$to]${path.substring(end + 1)}"
        }

        /** What a save would refuse inside [path], naming the setting relative to it, or null. */
        fun problemIn(path: String): String? {
            val failure = problem ?: return null
            if (failure !is InvalidConfig) return if (path.isEmpty()) clip(failure.message, PROBLEM) else null
            if (!EditorPaths.within(failure.path, path)) return null
            if (failure.path in known && failure.path !in reached) return words.problemElsewhere.ifEmpty { null }
            if (words.problem.isEmpty()) return null
            val inner = failure.path.removePrefix(path).removePrefix(".")
            val where = inner.ifEmpty { EditorPaths.label(path) }.ifEmpty { failure.file }
            val said = words.problem.filled("path" to where, "expected" to failure.expected, "found" to failure.received)
            return clip(said, PROBLEM)
        }

        // A hook is handed everything the entry holds and may show any of it, so one that holds a setting the filter keeps
        // out is drawn from the settings the editor shows instead.
        fun lookOf(path: String): EntryLook? = looks.getOrPut(path) {
            if (path in keptOut) return@getOrPut null
            val hook = hooks.lookFor(file, path) ?: return@getOrPut null
            try {
                hook.draw(file, path, draft.all())
            } catch (failure: Exception) {
                host.report("The entry look for ${file.path.fileName} $path failed", failure)
                null
            }
        }

        /** Whether [field] differs from the file's value at its path. */
        fun unsaved(field: ConfigField): Boolean = if (field.secret) {
            draft.changes().any { it is ConfigEdit.Set && it.path == field.path }
        } else {
            saved[field.path]?.current != field.current
        }
    }

    /**
     * Where the menu opens to show [section], with Back leading up through what encloses it, or null when that is not a
     * section, list or map the editor shows. The whole file is the empty path, and null when the editor shows nothing of it.
     */
    fun startAt(section: String): EditorState? {
        val view = view()
        if (section.isEmpty()) return EditorState().takeIf { view.items("").isNotEmpty() }
        val pages = EditorPaths.enclosing(section).reversed().filter { it.isNotEmpty() }.map { path ->
            val collection = view.collections[path]
            val opens = when {
                collection == null -> view.all.none { it.path == path } && view.reaches(path)
                collection.shape == Shape.VALUE -> false
                collection.shape == Shape.SECTION -> collection.present && view.shows(path)
                else -> view.shows(path)
            }
            if (opens) EditorState.Stop(path, 0) else return null
        }
        return EditorState(EditorState().trail + pages)
    }

    private fun view(): View {
        val value = file.value
        val version = draft.version
        cached?.takeIf { it.version == version && it.value === value }?.let { return it }
        return View(version, value).also { cached = it }
    }

    private fun MenuRender<EditorState>.draw(state: EditorState) {
        val view = view()
        val here = state.here
        val collection = view.collections[here.section]?.takeIf { it.shape == Shape.LIST || it.shape == Shape.MAP }
        val page = when {
            here.choosing -> chooser(view, here)
            collection != null -> entries(view, collection, state)
            else -> paginate(contentSlots, view.items(here.section), here.page, { icon(view, it) }) { item -> act(this, item) }
        }
        val pending = draft.count()
        val used = mutableSetOf<Int>()
        fun button(slot: Int, item: ItemSpec, onClick: MenuClick<EditorState>.() -> Unit) {
            slot(base + slot, item) { handle(this) { onClick() } }
            used += base + slot
        }
        if (state.trail.size > 1) button(BACK, look.back) { update { it.up() } }
        if (page.hasPrevious) button(PREVIOUS, look.previous) { update { it.turn(page.number - 1) } }
        if (page.hasNext) button(NEXT, look.next) { update { it.turn(page.number + 1) } }
        if (collection != null) {
            button(ADD, look.add) { add(this, collection) }
            button(ARRANGE, if (state.arrange) look.arranging else look.arrange) { update { it.copy(arrange = !it.arrange) } }
        }
        val trouble = view.stale ?: view.problemIn("")
        val save = look.save.with {
            value("count", pending)
            if (trouble != null && lines.problem.isNotEmpty()) {
                lore(look.save.lore + lines.problem)
                value("problem", trouble)
            }
        }
        button(SAVE, save) { save(this) }
        if (pending > 0) button(DISCARD, look.discard.with { value("count", pending) }) { discard(this) }
        look.filler?.let { filler -> (base until base + COLUMNS).filter { it !in used }.forEach { slot(it, filler) } }
    }

    /** What the section at [section] shows, in the order its class declares it. */
    private fun items(view: View, section: String): List<Item> = file.keysOf(section).mapNotNull { key ->
        val path = EditorPaths.child(section, key)
        val collection = view.collections[path]
        when {
            collection != null && collection.shape == Shape.SECTION -> when {
                !view.shows(path) -> null
                collection.present -> Item.Section(path, collection)
                else -> Item.Unset(collection)
            }

            collection != null -> if (view.shows(path)) Item.Holder(collection) else null

            else -> view.fields[path]?.let(Item::Setting)
                ?: if (view.all.none { it.path == path } && view.reaches(path)) Item.Section(path, null) else null
        }
    }

    private fun icon(view: View, item: Item): ItemSpec = when (item) {
        is Item.Setting -> settingIcon(view, item.field)
        is Item.Section -> sectionIcon(view, item)
        is Item.Holder -> holderIcon(view, item.collection, listOf(words.open))
        is Item.Unset -> unsetIcon(item.collection)
    }

    /** A setting's icon; [hints] replace what the editor of its kind says a click does, as an entry of a list does. */
    private fun settingIcon(view: View, field: ConfigField, hints: List<String>? = null): ItemSpec {
        val locked = lockedReason(field)
        val editor = FieldEditors.of(field)
        val style = if (locked != null) look.locked else editor.style(field, field.current, look)
        val unsaved = view.unsaved(field)
        val current = if (field.secret) (if (unsaved) words.secretChanged else words.secret) else clip(field.current)
        val saved = if (field.secret) words.secret else clip(view.saved[field.path]?.current ?: "")
        val bounds = bounds(field, words)
        val shown = if (locked != null) listOf(locked) else hints ?: editor.hints(field, typing = typeable(field.current), words)
        return styled(style, field.path, field.comment, shown, view.problemIn(field.path)) {
            value("current", current)
            value("saved", saved)
            value("bounds", bounds)
            listOf(if (unsaved) lines.unsaved else lines.current) + listOfNotNull(lines.bounds.takeIf { bounds.isNotEmpty() })
        }
    }

    private fun sectionIcon(view: View, item: Item.Section): ItemSpec {
        val count = view.fields.keys.count { EditorPaths.within(it, item.path) }
        val hints = buildList {
            add(words.open)
            addAll(itemHints(item.path))
            if (item.optional != null) add(words.clear)
        }
        val hooked = view.lookOf(item.path)
        val style = look.sections[item.path] ?: hooked?.icon?.let(::hookedStyle) ?: look.section
        val comment = item.optional?.comment.orEmpty()
        return styled(style, item.path, comment, hints, view.problemIn(item.path), hooked?.summary.orEmpty()) {
            value("count", count)
            listOf(lines.settings) + changes(item.path)
        }
    }

    private fun holderIcon(view: View, collection: ConfigCollection, hints: List<String>): ItemSpec =
        styled(look.sections[collection.path] ?: look.list, collection.path, collection.comment, hints, view.problemIn(collection.path)) {
            value("count", collection.size)
            listOf(lines.entries) + changes(collection.path)
        }

    private fun unsetIcon(collection: ConfigCollection): ItemSpec =
        styled(look.unset, collection.path, collection.comment, listOf(words.set) + itemHints(collection.path), null) {
            listOf(lines.unset)
        }

    private fun ItemSpecBuilder.changes(path: String): List<String> {
        val unsaved = draft.count(path)
        value("unsaved", unsaved)
        return if (unsaved > 0) listOf(lines.changes) else emptyList()
    }

    private fun itemHints(path: String): List<String> = if (hooks.itemFor(file, path) == null) {
        emptyList()
    } else {
        listOf(words.dropItem, words.handItem)
    }

    /**
     * [style] with the editor's name and three-part lore, or the operator's where they wrote one: the comment's first
     * sentence, the lines [middle] returns after setting its placeholders, then a problem and the [actions], or in their
     * place the confirmation of a Q press waiting at [path].
     */
    private fun styled(
        style: Styled,
        path: String,
        comment: List<String>,
        actions: List<String>,
        problem: String?,
        summary: List<String> = emptyList(),
        middle: ItemSpecBuilder.() -> List<String>,
    ): ItemSpec {
        val waiting = armed?.takeIf { it.path == path && fresh(it) }
        val hints = actions.filter { it.isNotEmpty() }
        val about = about(comment)
        // A client shows a lore line as long as it is, so a long comment would run off the screen; one wrapped into more
        // lines than an item may have would keep the menu from opening.
        val wrapped = if ("<about>" in lines.about) wrapped(about, ABOUT_WIDTH, ABOUT_LINES) else listOf(about)
        return style.spec.with {
            name = style.name ?: name ?: "<primary><setting>"
            value("setting", EditorPaths.label(path))
            value("path", path)
            value("about", about)
            wrapped.forEachIndexed { index, line -> value("about-$index", line) }
            value("comment", comment.joinToString(" "))
            comment.forEachIndexed { index, line -> value("comment-$index", line) }
            value("hint", hints.joinToString("; "))
            hints.forEachIndexed { index, hint -> value("hint-$index", hint) }
            summary.forEachIndexed { index, line -> value("summary-$index", line) }
            value("problem", problem.orEmpty())
            value("action", waiting?.action.orEmpty())
            val shown = middle()
            val confirm = listOfNotNull(lines.confirm.takeIf { waiting != null && it.isNotEmpty() })
            val own = buildList {
                if (comment.isNotEmpty()) wrapped.indices.forEach { add(lines.about.replace("<about>", "<about-$it>")) }
                summary.indices.forEach { add(lines.summary.replace("<line>", "<summary-$it>")) }
                addAll(shown)
                if (problem != null) add(lines.problem)
                if (waiting == null) hints.indices.forEach { add(lines.hint.replace("<hint>", "<hint-$it>")) }
            }
            lore(if (style.lore.isEmpty()) own.filter { it.isNotEmpty() } + confirm else style.lore + confirm)
        }
    }

    private fun MenuRender<EditorState>.entries(view: View, collection: ConfigCollection, state: EditorState) =
        paginate(contentSlots, view.entriesOf(collection), state.here.page, { entryIcon(view, collection, it, state.arrange) }) {
            entryClick(this, collection, it)
        }

    private fun entryIcon(view: View, collection: ConfigCollection, index: Int, arrange: Boolean): ItemSpec {
        val path = collection.entries[index]
        val own = when {
            arrange -> listOf(words.moveLater, words.moveEarlier)
            collection.shape == Shape.MAP -> listOf(words.duplicate, words.rename, words.delete)
            else -> listOf(words.duplicate, words.delete)
        }
        fun hints(open: List<String>) = if (arrange) own else open + own
        return when (collection.entryShape) {
            Shape.VALUE -> view.fields[path]?.let { field ->
                settingIcon(view, field, hints(valueHints(field.kind)))
            } ?: look.entry.spec

            Shape.LIST, Shape.MAP -> view.collections[path]?.let { holderIcon(view, it, hints(listOf(words.openEntry))) }
                ?: look.entry.spec

            else -> sectionEntryIcon(view, path, hints(listOf(words.openEntry)))
        }
    }

    private fun valueHints(kind: ConfigField.Kind): List<String> = when (kind) {
        ConfigField.Kind.TOGGLE -> listOf(words.switch)
        ConfigField.Kind.CHOICE -> listOf(words.nextChoice, words.previousChoice)
        else -> listOf(words.type)
    }

    private fun sectionEntryIcon(view: View, path: String, hints: List<String>): ItemSpec {
        val hooked = view.lookOf(path)
        val summary = hooked?.summary ?: fallbackSummary(view, path)
        val style = look.sections[path] ?: hooked?.icon?.let(::hookedStyle) ?: look.entry
        return styled(style, path, emptyList(), hints, view.problemIn(path), summary) { changes(path) }
    }

    private fun hookedStyle(icon: ItemSpec) = Styled(icon, icon.name, emptyList())

    /** The first settings the editor shows directly inside the entry at [path], as `key: value`. */
    private fun fallbackSummary(view: View, path: String): List<String> = view.fields.values.asSequence()
        .filter { it.path.startsWith("$path.") && EditorPaths.labels(it.path.removePrefix("$path.")).size == 1 }
        .take(SUMMARY)
        .map { field -> "${EditorPaths.label(field.path)}: ${if (field.secret) words.secret else clip(field.current)}" }
        .toList()

    private fun MenuRender<EditorState>.chooser(view: View, here: EditorState.Stop) = run {
        val field = view.fields[here.section]
        val choices = field?.choices.orEmpty()
        paginate(contentSlots, choices, here.page, { choice ->
            val pick = if (choice == field?.current) words.chosen else words.choose
            look.choice.spec.with {
                name = "<primary><choice>"
                value("choice", choice)
                glint = choice == field?.current
                lore(if (pick.isEmpty() || lines.hint.isEmpty()) emptyList() else listOf(lines.hint.replace("<hint>", "<pick>")))
                value("pick", pick)
            }
        }) { choice ->
            handle(this) {
                val setting = view().fields[here.section] ?: return@handle refresh()
                if (setValue(player, setting, choice)) update { it.up() }
            }
        }
    }

    /** Runs [action] for a click, dropping a Q press waiting for its second and handing it to [action] while it is fresh. */
    private fun handle(click: MenuClick<EditorState>, action: (Armed?) -> Unit) {
        val waiting = armed
        armed = null
        action(waiting?.takeIf(::fresh))
        if (waiting != null) click.refresh()
    }

    private fun fresh(armed: Armed): Boolean = host.now() - armed.at < CONFIRM_MILLIS

    /**
     * Deletes or clears with [edits] when [waiting] is the press before this one at [path], guarded by the lists as that
     * press saw them; otherwise waits for that press.
     */
    private fun confirm(click: MenuClick<EditorState>, waiting: Armed?, path: String, action: String, edits: () -> List<ConfigEdit>) {
        if (waiting?.path == path) {
            if (stageStructure(click.player, edits(), waiting.seen)) click.refresh()
        } else {
            armed = Armed(path, host.now(), action, seen(listOf(path)))
            click.refresh()
        }
    }

    private fun act(click: MenuClick<EditorState>, item: Item) = handle(click) { waiting ->
        when (item) {
            is Item.Setting -> edit(click, item.path)
            is Item.Holder -> if (click.click in FieldEditors.STEPS) click.update { it.into(item.path) }
            is Item.Unset -> setSection(click, item.collection)
            is Item.Section -> section(click, item, waiting)
        }
    }

    private fun section(click: MenuClick<EditorState>, item: Item.Section, waiting: Armed?) {
        val drop = click.click == ClickType.DROP || click.click == ClickType.CONTROL_DROP
        when {
            drop && item.optional != null -> confirm(click, waiting, item.path, words.clearAction) { listOf(ConfigEdit.Clear(item.path)) }
            fill(click, item.path, emptyList()) -> Unit
            click.click in FieldEditors.STEPS -> click.update { it.into(item.path) }
        }
    }

    private fun setSection(click: MenuClick<EditorState>, collection: ConfigCollection) {
        val insert = ConfigEdit.Insert(collection.path)
        if (fill(click, collection.path, listOf(insert))) return
        if (click.click !in FieldEditors.STEPS) return
        if (stageStructure(click.player, listOf(insert))) click.update { it.into(collection.path) }
    }

    /**
     * Fills the section at [path], after [first], from the item on the cursor, or with a shift-click the one in the
     * main hand, when the plugin reads its type from items; false when this click is not that. The item is only
     * read: the click is refused, so the cursor keeps its item, and the editor never gives or takes one.
     */
    private fun fill(click: MenuClick<EditorState>, path: String, first: List<ConfigEdit>): Boolean {
        val hook = hooks.itemFor(file, path) ?: return false
        val stack = host.cursor(click.player)?.takeUnless(::empty)
            ?: host.hand(click.player)?.takeUnless(::empty)?.takeIf { click.click == ClickType.SHIFT_LEFT }
            ?: return false
        val edit = read(hook, path, stack)
        if (edit == null) {
            text.tell(click.player, messages.itemRefused, "setting" to EditorPaths.label(path))
            return true
        }
        if (overwrites(first, edit)) {
            text.tell(click.player, messages.notChanged, "reason" to OVERWRITES)
            return true
        }
        if (stage(click.player, draft.changes() + first + edit, first + edit, strict = true)) click.refresh()
        return true
    }

    /** Whether [replace], after the draft and [first], would change a setting the filter keeps out, such as by an item's value for it. */
    private fun overwrites(first: List<ConfigEdit>, replace: ConfigEdit): Boolean {
        fun keptOut(edits: List<ConfigEdit>) = file.fields(edits).getOrNull().orEmpty()
            .filter { EditorPaths.within(it.path, replace.path) && !editable(it) }
        val before = keptOut(draft.all() + first)
        val after = keptOut(draft.all() + first + replace)
        fun values(fields: List<ConfigField>) = fields.associate { it.path to (it.current to it.fromEnvironment) }
        // A secret never tells its value, so one kept out counts as changed.
        return (before + after).any { it.secret } || values(before) != values(after)
    }

    private fun read(hook: EntryLooks.FromItem<*>, path: String, stack: ItemStack): ConfigEdit? = try {
        hook.edit(path, stack)
    } catch (failure: Exception) {
        host.report("Reading an item for ${file.path.fileName} $path failed", failure)
        null
    }

    private fun entryClick(click: MenuClick<EditorState>, collection: ConfigCollection, index: Int) = handle(click) { waiting ->
        // Read again at the click, so a change since the draw acts on the list as it is now.
        val now = view().collections[collection.path] ?: return@handle click.refresh()
        if (index >= now.size) return@handle click.refresh()
        val path = now.entries[index]
        val type = click.click
        when {
            type == ClickType.DROP || type == ClickType.CONTROL_DROP ->
                confirm(click, waiting, path, words.deleteAction) { listOf(ConfigEdit.Remove(path)) }

            click.state.arrange && (type == ClickType.LEFT || type == ClickType.RIGHT) -> move(
                click,
                now,
                index,
                later = type == ClickType.LEFT,
            )

            type == ClickType.SHIFT_LEFT -> duplicate(click, now, index)

            type == ClickType.SHIFT_RIGHT && now.shape == Shape.MAP -> askKey(
                click,
                now,
                messages.askRename,
                now.keys[index],
                now.keys[index],
            ) { key ->
                listOf(ConfigEdit.Rename(path, key)) to click.state
            }

            type != ClickType.LEFT && type != ClickType.RIGHT -> Unit

            now.entryShape == Shape.VALUE -> valueEntry(click, path)

            else -> click.update { it.into(path) }
        }
    }

    private fun valueEntry(click: MenuClick<EditorState>, path: String) {
        val field = view().fields[path] ?: return click.refresh()
        val locked = lockedReason(field)
        if (locked != null) return inFile(click.player, field)
        when (field.kind) {
            ConfigField.Kind.TOGGLE, ConfigField.Kind.CHOICE -> FieldEditors.of(field).click(click.click, Edit(click, field))
            else -> Edit(click, field).type(if (field.secret) "" else field.current, allowEmpty = field.kind == ConfigField.Kind.TEXT)
        }
    }

    private fun move(click: MenuClick<EditorState>, collection: ConfigCollection, index: Int, later: Boolean) {
        // Past the next entry shown, so a click never seems to do nothing beside an entry the editor keeps out.
        val shown = view().entriesOf(collection)
        val place = shown.indexOf(index) + if (later) 1 else -1
        val to = shown.getOrNull(place) ?: return
        if (!stageStructure(click.player, listOf(ConfigEdit.Move(collection.entries[index], to)))) return
        val page = place / contentSlots.size
        if (page != click.state.here.page) click.update { it.turn(page) } else click.refresh()
    }

    private fun duplicate(click: MenuClick<EditorState>, collection: ConfigCollection, index: Int) {
        val from = collection.entries[index]
        if (collection.shape == Shape.LIST) {
            if (stageStructure(click.player, listOf(ConfigEdit.Copy(from, collection.pathOf(index + 1))))) click.refresh()
            return
        }
        askKey(click, collection, messages.askCopy, collection.keys[index], "") { key ->
            val copy = collection.pathOf(key)
            listOf(ConfigEdit.Copy(from, copy), ConfigEdit.Move(copy, index + 1)) to click.state
        }
    }

    private fun add(click: MenuClick<EditorState>, collection: ConfigCollection) {
        if (collection.shape == Shape.MAP) {
            askKey(click, collection, messages.askKey, EditorPaths.label(collection.path), "") { key ->
                val path = collection.pathOf(key)
                val opens = collection.entryShape != Shape.VALUE
                listOf(ConfigEdit.Insert(path)) + prefill(click.player, collection, path) to
                    if (opens) click.state.into(path) else click.state
            }
            return
        }
        val path = collection.pathOf(collection.size)
        when (collection.entryShape) {
            Shape.VALUE -> when (collection.entryKind) {
                ConfigField.Kind.TOGGLE, ConfigField.Kind.CHOICE, null -> {
                    if (stageStructure(click.player, listOf(ConfigEdit.Insert(path)))) click.refresh()
                }

                else -> askValue(click, collection, path)
            }

            else -> {
                val edits = listOf(ConfigEdit.Insert(path)) + prefill(click.player, collection, path)
                if (stage(click.player, draft.changes() + edits, edits, strict = false)) click.update { it.into(path) }
            }
        }
    }

    /**
     * An edit that fills a new entry at [path] from the item the operator holds, when the plugin reads entries from items;
     * none when the item says something about a setting the filter keeps out, so the entry starts from its defaults.
     */
    private fun prefill(player: Player, collection: ConfigCollection, path: String): List<ConfigEdit> {
        if (collection.entryShape != Shape.SECTION) return emptyList()
        val hook = hooks.itemFor(file, path) ?: return emptyList()
        val stack = host.cursor(player)?.takeUnless(::empty) ?: host.hand(player)?.takeUnless(::empty) ?: return emptyList()
        return listOfNotNull(read(hook, path, stack)?.takeUnless { overwrites(listOf(ConfigEdit.Insert(path)), it) })
    }

    /** Asks for a new entry of a list of values and adds it once it passes the configuration's checks. */
    private fun askValue(click: MenuClick<EditorState>, collection: ConfigCollection, path: String) {
        prompt(click, path, messages.askEntry, EditorPaths.label(collection.path), "", allowEmpty = true) { typed, seen ->
            val insert = ConfigEdit.Insert(path, typed)
            if (stage(click.player, draft.changes() + insert, listOf(insert), strict = true, seen)) click.state else null
        }
    }

    /**
     * Asks for a key of [collection] under [title], a template whose `<setting>` is [setting], refusing a blank key, one
     * it has, or one its keys cannot be, before anything is staged; [edits] gives what to stage for the key and where
     * the menu opens after.
     */
    private fun askKey(
        click: MenuClick<EditorState>,
        collection: ConfigCollection,
        title: String,
        setting: String,
        initial: String,
        edits: (String) -> Pair<List<ConfigEdit>, EditorState>,
    ) {
        prompt(click, collection.path, title, setting, initial, allowEmpty = false) { typed, seen ->
            val key = typed.trim()
            // The keys as the draft leaves them, read at the answer: the menu may have staged more since the question.
            val keys = view().collections[collection.path]?.keys ?: collection.keys
            val refusal = when {
                key.isEmpty() -> messages.emptyKey
                key in keys -> messages.takenKey
                collection.keyKind == ConfigField.Kind.CHOICE && key !in collection.keyChoices -> messages.keyNotChoice
                collection.keyKind == ConfigField.Kind.WHOLE && key.toLongOrNull() == null -> messages.keyNotWhole
                else -> null
            }
            if (refusal != null) {
                val values =
                    arrayOf(
                        "setting" to EditorPaths.label(collection.path),
                        "key" to key,
                        "choices" to collection.keyChoices.joinToString(),
                    )
                text.tell(click.player, refusal, *values)
                return@prompt null
            }
            val (staged, then) = edits(key)
            if (stage(click.player, draft.changes() + staged, staged, strict = false, seen)) then else null
        }
    }

    private fun edit(click: MenuClick<EditorState>, path: String) {
        // Read again at the click, so a reload since the draw edits the file's present value.
        val field = view().fields[path] ?: return click.refresh()
        val locked = lockedReason(field)
        if (locked != null) {
            inFile(click.player, field)
            return
        }
        FieldEditors.of(field).click(click.click, Edit(click, field))
    }

    private inner class Edit(private val click: MenuClick<EditorState>, override val field: ConfigField) : FieldEdit {
        override val shown: String get() = this@Edit.field.current

        override fun stage(value: String) {
            if (setValue(click.player, field, value)) click.refresh()
        }

        override fun refuse(template: (ConfigAdminMessages) -> String, vararg values: Pair<String, Any?>) {
            text.tell(click.player, template(messages), *values)
        }

        override fun type(initial: String, allowEmpty: Boolean) {
            if (!typeable(initial)) return text.tell(click.player, messages.tooLong, "setting" to field.path)
            prompt(click, field.path, messages.askValue, field.path, initial, allowEmpty) { typed, seen ->
                // Read again at the answer: a reload may have changed the value while the question was open.
                val now = view().fields[field.path] ?: field
                if (setValue(click.player, now, typed, seen)) click.state else null
            }
        }

        override fun choose() {
            click.update { it.choose(field.path) }
        }
    }

    /**
     * Stages [value] for [field]: replacing the draft's last value for it when no entry has moved since, dropping it
     * when the value is the one the setting would have without it, an empty secret keeping the old one. [seen] guards
     * the lists as the operator saw them, as [stage] takes it.
     */
    private fun setValue(player: Player, field: ConfigField, value: String, seen: Map<String, ConfigEdit> = emptyMap()): Boolean {
        val edits = draft.changes()
        val last = edits.indexOfLast { it !is ConfigEdit.Set || it.path == field.path }
        val replaces = last >= 0 && edits[last].let { it is ConfigEdit.Set && it.path == field.path }
        val without = if (replaces) edits.filterIndexed { index, _ -> index != last } else edits
        val set = ConfigEdit.Set(field.path, value)
        val next = when {
            field.secret && value.isEmpty() -> without
            !field.secret && valueAt(without, field.path) == value -> without
            replaces -> without.toMutableList().apply { add(last, set) }
            else -> edits + set
        }
        if (next == edits) return true
        return stage(player, next, if (next === without) emptyList() else listOf(set), strict = true, seen)
    }

    private fun valueAt(edits: List<ConfigEdit>, path: String): String? =
        file.fields(draft.with(edits, guards(edits))).getOrNull()?.firstOrNull { it.path == path }?.current

    private fun stageStructure(player: Player, edits: List<ConfigEdit>, seen: Map<String, ConfigEdit> = emptyMap()): Boolean =
        stage(player, draft.changes() + edits, edits, strict = false, seen)

    /**
     * Makes [next] the draft's edits once it applies to the file, guarding each list and map [added] reaches into as
     * the operator saw it: by [seen], taken at the click that started a change finished after a question or a second
     * press, or else as the file is now. A [strict] change is also checked as a save would check it, and refused when
     * that finds a problem the draft did not have; a structural one only has to apply, and a problem it leaves shows on
     * the entry in red.
     */
    private fun stage(
        player: Player,
        next: List<ConfigEdit>,
        added: List<ConfigEdit>,
        strict: Boolean,
        seen: Map<String, ConfigEdit> = emptyMap(),
    ): Boolean {
        if (draft.saving) {
            text.tell(player, messages.saving)
            return false
        }
        val guards = if (added.isEmpty()) emptyMap() else guards(added) + seen
        val candidate = draft.with(next, guards)
        val refusal = if (strict) {
            val checked = file.check(candidate) as? SculkFailure
            val before = draft.all().takeIf { it.isNotEmpty() }?.let { file.check(it) as? SculkFailure }
            checked?.takeIf { before == null || it.message != before.message }
        } else {
            file.collections(candidate) as? SculkFailure
        }
        if (refusal != null) {
            text.tell(player, messages.notChanged, "reason" to saves.reason(file, candidate, refusal))
            return false
        }
        val view = view()
        val after by lazy(LazyThreadSafetyMode.NONE) { file.fields(candidate).getOrNull().orEmpty().associateBy { it.path } }
        if (added.any { it !is ConfigEdit.Set && view.crosses(it, after) }) {
            text.tell(player, messages.notChanged, "reason" to CROSSES)
            return false
        }
        draft.commit(next, guards)
        return true
    }

    /** The guards, as the file is now, of the lists and maps each of [edits] reaches into that the draft does not guard yet. */
    private fun guards(edits: List<ConfigEdit>): Map<String, ConfigEdit> =
        seen(edits.flatMap { edit -> listOfNotNull(edit.path, (edit as? ConfigEdit.Copy)?.from) })

    /** The guards, as the file is now, of the lists and maps [paths] reach into that the draft does not guard yet; see [guardsOf]. */
    private fun seen(paths: List<String>): Map<String, ConfigEdit> =
        if (paths.isEmpty()) emptyMap() else guardsOf(file.collections(), paths).filterKeys { !draft.guarded(it) }

    /** Why the draft's guards and [seen] no longer hold for the file, or null while they do. */
    private fun changedSince(seen: Map<String, ConfigEdit>): SculkFailure? =
        draft.with(emptyList(), seen).takeIf { it.isNotEmpty() }?.let { file.collections(it) as? SculkFailure }

    /**
     * Asks for text under [title], a trusted template whose `<setting>` is [setting], and hands each answer to [accept]
     * with the guards of the lists and maps [path] reaches into, taken at this click, which returns where the menu opens
     * after, or null to ask again. An answer given after one of those lists changed is refused, and the menu comes back.
     */
    private fun prompt(
        click: MenuClick<EditorState>,
        path: String,
        title: String,
        setting: String,
        initial: String,
        allowEmpty: Boolean,
        accept: (String, Map<String, ConfigEdit>) -> EditorState?,
    ) {
        val player = click.player
        val state = click.state
        val seen = seen(listOf(path))
        val limit = minOf(host.textCapacity, textLimit(initial) ?: host.textCapacity)
        val mine = Any()
        asking = mine

        // Whether it was answered, its player left, or the plugin stopped before it began.
        fun over() {
            if (asking !== mine) return
            asking = null
            endIfGone()
        }
        val job = try {
            host.launch(click) {
                var typed = initial
                var reopen = state
                while (true) {
                    when (val answer = host.ask(player, question(title, setting, typed, limit, allowEmpty))) {
                        is Answer.Given -> {
                            typed = answer.value
                            val changed = changedSince(seen)
                            if (changed != null) {
                                text.tell(player, messages.notChanged, "reason" to saves.reason(file, draft.all(), changed))
                                break
                            }
                            reopen = accept(typed, seen) ?: continue
                            break
                        }

                        is Answer.Cancelled -> when (answer.reason) {
                            Answer.Reason.CLOSED, Answer.Reason.TIMED_OUT -> break

                            Answer.Reason.UNSUPPORTED -> {
                                text.tell(player, messages.editInFile, "setting" to setting)
                                break
                            }

                            else -> return@launch
                        }
                    }
                }
                windows.incrementAndGet()
                try {
                    host.reopen(player, spec, reopen)
                } catch (failure: Exception) {
                    windows.decrementAndGet()
                    throw failure
                }
            }
        } catch (failure: Exception) {
            over()
            throw failure
        }
        job.invokeOnCompletion { over() }
    }

    private fun question(title: String, setting: String, initial: String, limit: Int, allowEmpty: Boolean): TextQuestion =
        textQuestion(title) {
            values = mapOf("setting" to setting)
            this.initial = initial
            maxLength = limit
            this.allowEmpty = allowEmpty
            label = setting
        }

    private fun save(click: MenuClick<EditorState>) {
        if (draft.saving) return text.tell(click.player, messages.saving)
        val edits = draft.changes()
        val guards = draft.guardEdits()
        val version = draft.version
        draft.saving = true
        saves.save(click.player, file, edits, guards) { saved ->
            if (saved && draft.version == version) draft.clear()
            draft.saving = false
            click.refresh()
        }
    }

    private fun discard(click: MenuClick<EditorState>) {
        val count = draft.clear()
        text.tell(click.player, messages.discarded, "count" to count)
        click.refresh()
    }

    /** Why [field] is edited only in the file, as a line of lore, or null when the menu edits it. */
    private fun lockedReason(field: ConfigField): String? = when {
        // Editing it here would replace the environment placeholder with a literal value.
        field.fromEnvironment -> words.fromEnvironment

        field.kind == ConfigField.Kind.TEXT && !typeable(field.current) -> words.tooLong

        else -> null
    }

    private fun typeable(value: String): Boolean = value.length <= host.textCapacity

    // Says why [field] is edited only in the file; see [lockedReason].
    private fun inFile(player: Player, field: ConfigField) {
        val template = if (field.fromEnvironment) messages.fromEnvironment else messages.tooLong
        text.tell(player, template, "setting" to field.path)
    }

    private fun empty(stack: ItemStack): Boolean = stack.isEmpty

    /** The trail of [path] for the title: ` › wheel-rewards › #3`, the last [CRUMBS] steps of it. */
    private fun crumbs(path: String): String {
        val labels = EditorPaths.labels(path)
        if (labels.isEmpty()) return ""
        val shown = if (labels.size > CRUMBS) listOf("…") + labels.takeLast(CRUMBS) else labels
        return shown.joinToString("") { " › $it" }
    }

    private companion object {
        const val COLUMNS = 9
        const val BACK = 0
        const val ADD = 2
        const val PREVIOUS = 3
        const val SAVE = 4
        const val NEXT = 5
        const val ARRANGE = 6
        const val DISCARD = 8
        const val SUMMARY = 3
        const val CRUMBS = 3
        const val PROBLEM = 60
        const val ABOUT_WIDTH = 48
        const val ABOUT_LINES = 10
        const val CONFIRM_MILLIS = 3_000L
        const val TICKS_PER_SECOND = 20
        const val CROSSES = "it would move a setting this editor keeps out; edit it in the file."
        const val OVERWRITES = "it would change a setting this editor keeps out; edit it in the file."
    }
}

/** [value] cut to [max] characters, with an ellipsis; `(empty)` for nothing. */
internal fun clip(value: String, max: Int = LORE_VALUE): String = when {
    value.isEmpty() -> "(empty)"
    value.length > max -> value.take(max - 1) + "…"
    else -> value
}

private const val LORE_VALUE = 48
