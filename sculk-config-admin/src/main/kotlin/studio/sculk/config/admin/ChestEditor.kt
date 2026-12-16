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
import studio.sculk.config.ConfigPreview
import studio.sculk.config.InvalidConfig
import studio.sculk.config.WithheldFailure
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

    // Advances when a plugin asks for a redraw, so the looks it answers from elsewhere are asked again.
    private val epoch = AtomicInteger()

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
     * The configuration as the draft would leave it, from one read of the file: what the editor shows, what its clicks act
     * on and what a plugin's hook is handed all come from [preview]. Made once per change of the draft or the file, and
     * indexed once, so a list that asks about each of its entries never walks the whole file for one.
     */
    private inner class View(val version: Long, val epoch: Int, val preview: ConfigPreview<*>) {
        val fields: Map<String, ConfigField> get() = preview.fields
        val collections: Map<String, ConfigCollection> get() = preview.collections

        /** Why the draft no longer applies to the file, or null while it does. */
        val stale: String? = preview.stale?.let(saves::reason)
        private val looks = HashMap<String, EntryLook?>()
        private val pages = HashMap<String, List<Item>>()
        private val places = HashMap<String, List<Int>>()
        private val counts = HashMap<String, Int>()
        private val direct = HashMap<String, MutableList<ConfigField>>()

        init {
            for (field in fields.values) {
                val around = EditorPaths.enclosing(field.path)
                around.forEach { counts.merge(it, 1, Int::plus) }
                val section = around.getOrNull(1) ?: continue
                if (field.path[section.length] == '.') direct.getOrPut(section, ::ArrayList) += field
            }
        }

        /** How many settings the editor shows inside [path]. */
        fun count(path: String): Int = counts[path] ?: 0

        /** The first settings the editor shows directly inside the entry at [path], as `key: value`. */
        fun summary(path: String): List<String> = direct[path].orEmpty().take(SUMMARY)
            .map { field -> "${EditorPaths.label(field.path)}: ${if (field.secret) words.secret else clip(field.current)}" }

        /** The entries of [collection] the editor shows, by their place in it. */
        fun entriesOf(collection: ConfigCollection): List<Int> =
            places.getOrPut(collection.path) { collection.entries.indices.filter { preview.shows(collection.entries[it]) } }

        // The menu draws again every second while it is open; what a section shows only changes with the view.
        fun items(section: String): List<Item> = pages.getOrPut(section) { items(this, section) }

        /** The page of the screen at [holder] that shows [path], which lies directly inside it. */
        fun pageOf(holder: String, path: String): Int {
            val collection = collections[holder]?.takeIf(::holdsEntries)
            val place = if (collection == null) {
                items(holder).indexOfFirst { it.path == path }
            } else {
                entriesOf(collection).indexOfFirst { collection.entries[it] == path }
            }
            return maxOf(place, 0) / contentSlots.size
        }

        /** The outermost list or map [path] lies inside, or with [itself] is, or null. */
        fun listAround(path: String, itself: Boolean): ConfigCollection? = EditorPaths.enclosing(path).drop(if (itself) 0 else 1)
            .asReversed().firstNotNullOfOrNull { collections[it]?.takeIf(::holdsEntries) }

        /** What a save would refuse inside [path], naming the setting relative to it, or null. */
        fun problemIn(path: String): String? {
            val failure = preview.problem ?: return null
            val at = pathOf(failure) ?: return if (path.isEmpty()) clip(failure.message, PROBLEM) else null
            if (!EditorPaths.within(at, path)) return null
            if (failure !is InvalidConfig) return words.problemElsewhere.ifEmpty { null }
            if (words.problem.isEmpty()) return null
            val inner = at.removePrefix(path).removePrefix(".")
            val where = inner.ifEmpty { EditorPaths.label(path) }.ifEmpty { failure.file }
            val said = words.problem.filled("path" to where, "expected" to failure.expected, "found" to failure.received)
            return clip(said, PROBLEM)
        }

        // A hook is handed everything the entry holds and may show any of it, so one that holds a setting the filter keeps
        // out is drawn from the settings the editor shows instead.
        fun lookOf(path: String): EntryLook? = looks.getOrPut(path) {
            if (preview.hides(path)) return@getOrPut null
            val hook = hooks.lookFor(file, path) ?: return@getOrPut null
            try {
                hook.draw(preview, path)
            } catch (failure: Exception) {
                host.report("The entry look for ${file.path.fileName} $path failed", failure)
                null
            }
        }

        /** Whether [field] differs from the file's value at its path. */
        fun unsaved(field: ConfigField): Boolean = if (field.secret) {
            draft.changes().any { it is ConfigEdit.Set && it.path == field.path }
        } else {
            preview.saved[field.path]?.current != field.current
        }
    }

    /**
     * Where the menu opens to show [section], with Back leading up through what encloses it, or null when that is not a
     * section, list or map the editor shows. The whole file is the empty path, and null when the editor shows nothing of it.
     */
    fun startAt(section: String): EditorState? {
        val view = view()
        if (section.isEmpty()) return EditorState().takeIf { view.items("").isNotEmpty() }
        val inside = EditorPaths.enclosing(section).reversed().filter { it.isNotEmpty() }
        val opens = inside.all { path ->
            val collection = view.collections[path]
            val set = if (collection == null) path !in view.fields else collection.shape != Shape.SECTION || collection.present
            set && view.preview.shows(path)
        }
        if (!opens) return null
        val trail = listOf("") + inside
        val stops = trail.mapIndexed { at, path ->
            val next = trail.getOrNull(at + 1)
            EditorState.Stop(path, if (next == null) 0 else view.pageOf(path, next))
        }
        return EditorState(stops)
    }

    private fun view(): View {
        val version = draft.version
        val asked = epoch.get()
        cached?.takeIf { it.version == version && it.epoch == asked && it.preview.value === file.value }?.let { return it }
        return View(version, asked, file.preview(draft.all(), editable)).also { cached = it }
    }

    /** Makes the next draw ask the plugin's looks again, for a change only they can see. */
    fun forget() {
        epoch.incrementAndGet()
    }

    /**
     * The configuration now, for a click on what [drawn] showed at [path]; null when the list or map around it has changed
     * since or the editor no longer shows it, as the click may then mean another entry than the one that was drawn. A
     * click on a list as a whole means that list whatever it holds, unless [itself] says its entries count too.
     */
    private fun current(drawn: View, path: String, itself: Boolean = false): View? {
        val now = view()
        if (now === drawn) return now
        val before = drawn.listAround(path, itself)
        val after = now.listAround(path, itself)
        val same = if (before == null || after == null) before === after else before.holdsSame(after)
        return now.takeIf { same && it.preview.shows(path) }
    }

    /** Draws the menu again for a click [current] refused, telling why when it was the second Q press at [path]. */
    private fun outdated(click: MenuClick<EditorState>, waiting: Armed?, path: String) {
        val changed = waiting?.takeIf { it.path == path && drops(click) }?.let { changedSince(it.seen) }
        if (changed != null) text.tell(click.player, messages.notChanged, "reason" to saves.reason(changed))
        click.refresh()
    }

    private fun drops(click: MenuClick<EditorState>) = click.click == ClickType.DROP || click.click == ClickType.CONTROL_DROP

    private fun holdsEntries(collection: ConfigCollection) = collection.shape == Shape.LIST || collection.shape == Shape.MAP

    /** Where [failure] lies, or null for one about no place of the file. */
    private fun pathOf(failure: SculkFailure): String? = when (failure) {
        is InvalidConfig -> failure.path
        is WithheldFailure -> failure.path
        else -> null
    }

    private fun MenuRender<EditorState>.draw(state: EditorState) {
        val view = view()
        val here = state.here
        val collection = view.collections[here.section]?.takeIf(::holdsEntries)
        val page = when {
            here.choosing -> chooser(view, here)
            collection != null -> entries(view, collection, state)
            else -> paginate(contentSlots, view.items(here.section), here.page, { icon(view, it) }) { item -> act(this, view, item) }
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
            button(ADD, look.add) { add(this, view, collection) }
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
                !view.preview.shows(path) -> null
                collection.present -> Item.Section(path, collection)
                else -> Item.Unset(collection)
            }

            collection != null -> if (view.preview.shows(path)) Item.Holder(collection) else null

            else -> view.fields[path]?.let(Item::Setting)
                ?: if (view.preview.shows(path)) Item.Section(path, null) else null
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
        val saved = if (field.secret) words.secret else clip(view.preview.saved[field.path]?.current ?: "")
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
        val hints = buildList {
            add(words.open)
            addAll(itemHints(item.path))
            if (item.optional != null && !view.preview.keeps(item.path)) add(words.clear)
        }
        val hooked = view.lookOf(item.path)
        val style = look.sections[item.path] ?: hooked?.icon?.let(::hookedStyle) ?: look.section
        val comment = item.optional?.comment.orEmpty()
        return styled(style, item.path, comment, hints, view.problemIn(item.path), hooked?.summary.orEmpty()) {
            value("count", view.count(item.path))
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
        val about = bounded(about(comment))
        // A client shows a lore line as long as it is, so a long comment would run off the screen; one wrapped into more
        // lines than an item may have would keep the menu from opening.
        val wrapped = if ("<about>" in lines.about) wrapped(about, ABOUT_WIDTH, ABOUT_LINES) else listOf(about)
        return style.spec.with {
            name = style.name ?: name ?: "<primary><setting>"
            value("setting", EditorPaths.label(path))
            value("path", path)
            value("about", about)
            wrapped.forEachIndexed { index, line -> value("about-$index", line) }
            value("comment", bounded(comment.joinToString(" ")))
            comment.forEachIndexed { index, line -> value("comment-$index", bounded(line)) }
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
            entryClick(this, view, collection, it)
        }

    private fun entryIcon(view: View, collection: ConfigCollection, index: Int, arrange: Boolean): ItemSpec {
        val path = collection.entries[index]
        val delete = if (view.preview.keeps(path)) emptyList() else listOf(words.delete)
        val own = when {
            arrange -> listOf(words.moveLater, words.moveEarlier)
            collection.shape == Shape.MAP -> listOf(words.duplicate, words.rename) + delete
            else -> listOf(words.duplicate) + delete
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
        val summary = hooked?.summary ?: view.summary(path)
        val style = look.sections[path] ?: hooked?.icon?.let(::hookedStyle) ?: look.entry
        return styled(style, path, emptyList(), hints, view.problemIn(path), summary) {
            value("count", view.count(path))
            changes(path)
        }
    }

    private fun hookedStyle(icon: ItemSpec) = Styled(icon, icon.name, emptyList())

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
                val now = current(view, here.section) ?: return@handle refresh()
                val setting = now.fields[here.section] ?: return@handle refresh()
                if (setValue(player, now, setting, choice)) update { it.up() }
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
     * press saw them; otherwise waits for that press, or says at once why the deletion would be refused.
     */
    private fun confirm(click: MenuClick<EditorState>, now: View, waiting: Armed?, path: String, action: String, edits: List<ConfigEdit>) {
        if (waiting?.path == path) {
            if (stageStructure(click.player, now, edits, waiting.seen)) click.refresh()
            return
        }
        val refusal = if (now.preview.keeps(path)) Attempt(now, draft.changes() + edits, edits).refusal else null
        if (refusal != null) return text.tell(click.player, messages.notChanged, "reason" to saves.reason(refusal))
        armed = Armed(path, host.now(), action, seen(now, listOf(path)))
        click.refresh()
    }

    private fun act(click: MenuClick<EditorState>, drawn: View, item: Item) = handle(click) { waiting ->
        val now = current(drawn, item.path) ?: return@handle outdated(click, waiting, item.path)
        val present = now.collections[item.path]?.present ?: true
        when (item) {
            is Item.Setting -> edit(click, now, item.path)
            is Item.Holder -> if (click.click in FieldEditors.STEPS) click.update { it.into(item.path) }
            is Item.Unset -> if (present) click.refresh() else setSection(click, now, item.path)
            is Item.Section -> if (present) section(click, now, item, waiting) else click.refresh()
        }
    }

    private fun section(click: MenuClick<EditorState>, now: View, item: Item.Section, waiting: Armed?) {
        when {
            drops(click) && item.optional != null ->
                confirm(click, now, waiting, item.path, words.clearAction, listOf(ConfigEdit.Clear(item.path)))

            fill(click, now, item.path, emptyList()) -> Unit

            click.click in FieldEditors.STEPS -> click.update { it.into(item.path) }
        }
    }

    private fun setSection(click: MenuClick<EditorState>, now: View, path: String) {
        val insert = listOf(ConfigEdit.Insert(path))
        if (fill(click, now, path, insert)) return
        if (click.click !in FieldEditors.STEPS) return
        if (stageStructure(click.player, now, insert)) click.update { it.into(path) }
    }

    /**
     * Fills the section at [path], after [first], from the item on the cursor, or with a shift-click the one in the
     * main hand, when the plugin reads its type from items; false when this click is not that. The item is only
     * read: the click is refused, so the cursor keeps its item, and the editor never gives or takes one.
     */
    private fun fill(click: MenuClick<EditorState>, now: View, path: String, first: List<ConfigEdit>): Boolean {
        val hook = hooks.itemFor(file, path) ?: return false
        val stack = host.cursor(click.player)?.takeUnless(::empty)
            ?: host.hand(click.player)?.takeUnless(::empty)?.takeIf { click.click == ClickType.SHIFT_LEFT }
            ?: return false
        val edit = read(hook, path, stack)
        if (edit == null) {
            text.tell(click.player, messages.itemRefused, "setting" to EditorPaths.label(path))
            return true
        }
        if (stage(click.player, now, draft.changes() + first + edit, first + edit, strict = true)) click.refresh()
        return true
    }

    private fun read(hook: EntryLooks.FromItem<*>, path: String, stack: ItemStack): ConfigEdit? = try {
        hook.edit(path, stack)
    } catch (failure: Exception) {
        host.report("Reading an item for ${file.path.fileName} $path failed", failure)
        null
    }

    private fun entryClick(click: MenuClick<EditorState>, drawn: View, shown: ConfigCollection, index: Int) = handle(click) { waiting ->
        val path = shown.entries[index]
        val now = current(drawn, path) ?: return@handle outdated(click, waiting, path)
        val collection = now.collections[shown.path] ?: return@handle click.refresh()
        val type = click.click
        when {
            drops(click) -> confirm(click, now, waiting, path, words.deleteAction, listOf(ConfigEdit.Remove(path)))

            click.state.arrange && (type == ClickType.LEFT || type == ClickType.RIGHT) -> move(
                click,
                now,
                collection,
                index,
                later = type == ClickType.LEFT,
            )

            type == ClickType.SHIFT_LEFT -> duplicate(click, now, collection, index)

            type == ClickType.SHIFT_RIGHT && collection.shape == Shape.MAP -> askKey(
                click,
                now,
                collection,
                messages.askRename,
                collection.keys[index],
                collection.keys[index],
            ) { _, key ->
                listOf(ConfigEdit.Rename(path, key)) to click.state
            }

            type != ClickType.LEFT && type != ClickType.RIGHT -> Unit

            collection.entryShape == Shape.VALUE -> valueEntry(click, now, path)

            else -> click.update { it.into(path) }
        }
    }

    private fun valueEntry(click: MenuClick<EditorState>, now: View, path: String) {
        val field = now.fields[path] ?: return click.refresh()
        val locked = lockedReason(field)
        if (locked != null) return inFile(click.player, field)
        val edit = Edit(click, now, field)
        when (field.kind) {
            ConfigField.Kind.TOGGLE, ConfigField.Kind.CHOICE -> FieldEditors.of(field).click(click.click, edit)
            else -> edit.type(if (field.secret) "" else field.current, allowEmpty = field.kind == ConfigField.Kind.TEXT)
        }
    }

    private fun move(click: MenuClick<EditorState>, now: View, collection: ConfigCollection, index: Int, later: Boolean) {
        // Past the next entry shown, so a click never seems to do nothing beside an entry the editor keeps out.
        val shown = now.entriesOf(collection)
        val place = shown.indexOf(index) + if (later) 1 else -1
        val to = shown.getOrNull(place) ?: return
        if (!stageStructure(click.player, now, listOf(ConfigEdit.Move(collection.entries[index], to)))) return
        val page = place / contentSlots.size
        if (page != click.state.here.page) click.update { it.turn(page) } else click.refresh()
    }

    private fun duplicate(click: MenuClick<EditorState>, now: View, collection: ConfigCollection, index: Int) {
        val from = collection.entries[index]
        if (collection.shape == Shape.LIST) {
            if (stageStructure(click.player, now, listOf(ConfigEdit.Copy(from, collection.pathOf(index + 1))))) click.refresh()
            return
        }
        askKey(click, now, collection, messages.askCopy, collection.keys[index], "") { _, key ->
            val copy = collection.pathOf(key)
            listOf(ConfigEdit.Copy(from, copy), ConfigEdit.Move(copy, index + 1)) to click.state
        }
    }

    private fun add(click: MenuClick<EditorState>, drawn: View, shown: ConfigCollection) {
        val now = current(drawn, shown.path, itself = true) ?: return click.refresh()
        val collection = now.collections[shown.path] ?: return click.refresh()
        // Taken at the click: what the operator holds may change while a key is asked for.
        val stack = if (collection.entryShape == Shape.SECTION) holding(click.player) else null
        if (collection.shape == Shape.MAP) {
            askKey(click, now, collection, messages.askKey, EditorPaths.label(collection.path), "") { then, key ->
                val path = collection.pathOf(key)
                val opens = collection.entryShape != Shape.VALUE
                inserted(then, path, stack) to if (opens) click.state.into(path) else click.state
            }
            return
        }
        val path = collection.pathOf(collection.size)
        when (collection.entryShape) {
            Shape.VALUE -> when (collection.entryKind) {
                ConfigField.Kind.TOGGLE, ConfigField.Kind.CHOICE, null -> {
                    if (stageStructure(click.player, now, listOf(ConfigEdit.Insert(path)))) click.refresh()
                }

                else -> askValue(click, now, collection, path)
            }

            else -> if (stageStructure(click.player, now, inserted(now, path, stack))) click.update { it.into(path) }
        }
    }

    private fun holding(player: Player): ItemStack? =
        (host.cursor(player)?.takeUnless(::empty) ?: host.hand(player)?.takeUnless(::empty))?.clone()

    /**
     * The edits that add an entry at [path], filled from [stack] when the plugin reads such entries from items; from its
     * defaults when the item says something about a setting the filter keeps out.
     */
    private fun inserted(now: View, path: String, stack: ItemStack?): List<ConfigEdit> {
        val insert = listOf(ConfigEdit.Insert(path))
        val hook = if (stack == null) null else hooks.itemFor(file, path)
        if (stack == null || hook == null) return insert
        val filled = insert + (read(hook, path, stack) ?: return insert)
        return if (Attempt(now, draft.changes() + filled, filled).preview.refusal == null) filled else insert
    }

    /** Asks for a new entry of a list of values and adds it once it passes the configuration's checks. */
    private fun askValue(click: MenuClick<EditorState>, now: View, collection: ConfigCollection, path: String) {
        prompt(click, now, path, messages.askEntry, EditorPaths.label(collection.path), "", allowEmpty = true) { typed, seen ->
            val insert = ConfigEdit.Insert(path, typed)
            if (stage(click.player, view(), draft.changes() + insert, listOf(insert), strict = true, seen)) click.state else null
        }
    }

    /**
     * Asks for a key of [collection] under [title], a template whose `<setting>` is [setting], refusing a blank key, one
     * its keys cannot be, one the filter keeps out or one it has, before anything is staged; [edits] gives what to stage
     * for the key, from the configuration at the answer, and where the menu opens after.
     */
    private fun askKey(
        click: MenuClick<EditorState>,
        now: View,
        collection: ConfigCollection,
        title: String,
        setting: String,
        initial: String,
        edits: (View, String) -> Pair<List<ConfigEdit>, EditorState>,
    ) {
        prompt(click, now, collection.path, title, setting, initial, allowEmpty = false) { typed, seen ->
            // Read at the answer: the menu may have staged more since the question.
            val view = view()
            val entries = (view.collections[collection.path] ?: collection).entries.toHashSet()

            // Whether it is taken or free, a key the filter keeps out is answered alike, so the answer tells nothing of it.
            fun permitted(key: String): Boolean = collection.pathOf(key).let { path ->
                if (path in entries) view.preview.shows(path) else view.preview.admits(path)
            }
            val whole = collection.keyKind == ConfigField.Kind.WHOLE
            // A whole number is one key however it is written, `01` as `1`.
            val key = typed.trim().let { text -> if (whole) text.toLongOrNull()?.toString() ?: text else text }
            val choices = collection.keyChoices.filter(::permitted)
            val refusal = when {
                key.isEmpty() -> messages.emptyKey
                collection.keyKind == ConfigField.Kind.CHOICE && key !in choices -> messages.keyNotChoice
                whole && key.toLongOrNull() == null -> messages.keyNotWhole
                !permitted(key) -> messages.notChanged
                collection.pathOf(key) in entries -> messages.takenKey
                else -> null
            }
            if (refusal != null) {
                text.tell(
                    click.player,
                    refusal,
                    "setting" to EditorPaths.label(collection.path),
                    "key" to key,
                    "choices" to choices.joinToString(),
                    "reason" to KEPT_OUT_KEY,
                )
                return@prompt null
            }
            val (staged, then) = edits(view, key)
            if (stageStructure(click.player, view, staged, seen)) then else null
        }
    }

    private fun edit(click: MenuClick<EditorState>, now: View, path: String) {
        val field = now.fields[path] ?: return click.refresh()
        val locked = lockedReason(field)
        if (locked != null) {
            inFile(click.player, field)
            return
        }
        FieldEditors.of(field).click(click.click, Edit(click, now, field))
    }

    private inner class Edit(private val click: MenuClick<EditorState>, private val now: View, override val field: ConfigField) :
        FieldEdit {
        override val shown: String get() = this@Edit.field.current

        override fun stage(value: String) {
            if (setValue(click.player, now, field, value)) click.refresh()
        }

        override fun refuse(template: (ConfigAdminMessages) -> String, vararg values: Pair<String, Any?>) {
            text.tell(click.player, template(messages), *values)
        }

        override fun type(initial: String, allowEmpty: Boolean) {
            if (!typeable(initial)) return text.tell(click.player, messages.tooLong, "setting" to field.path)
            prompt(click, now, field.path, messages.askValue, field.path, initial, allowEmpty) { typed, seen ->
                // Read again at the answer: a reload may have changed the setting, or locked it, while the question was open.
                val then = view()
                val present = then.fields[field.path]
                when {
                    present == null -> click.state.also { text.tell(click.player, messages.notChanged, "reason" to NOT_SHOWN) }
                    lockedReason(present) != null -> click.state.also { inFile(click.player, present) }
                    setValue(click.player, then, present, typed, seen) -> click.state
                    else -> null
                }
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
    private fun setValue(
        player: Player,
        now: View,
        field: ConfigField,
        value: String,
        seen: Map<String, ConfigEdit> = emptyMap(),
    ): Boolean {
        val edits = draft.changes()
        val last = edits.indexOfLast { it !is ConfigEdit.Set || it.path == field.path }
        val replaces = last >= 0 && edits[last].let { it is ConfigEdit.Set && it.path == field.path }
        val without = if (replaces) edits.filterIndexed { index, _ -> index != last } else edits
        val set = ConfigEdit.Set(field.path, value)

        fun valueWithout(): String? {
            if (!replaces) return field.current
            return Attempt(now, without, without).preview.takeIf { it.stale == null }?.fields?.get(field.path)?.current
        }
        val next = when {
            field.secret && value.isEmpty() -> without
            !field.secret && valueWithout() == value -> without
            replaces -> without.toMutableList().apply { add(last, set) }
            else -> edits + set
        }
        if (next == edits) return true
        return stage(player, now, next, if (next === without) emptyList() else listOf(set), strict = true, seen)
    }

    private fun stageStructure(player: Player, now: View, edits: List<ConfigEdit>, seen: Map<String, ConfigEdit> = emptyMap()): Boolean =
        stage(player, now, draft.changes() + edits, edits, strict = false, seen)

    /**
     * [next] as the draft's edits, tried on the file, guarding each list and map [added] reaches into as the operator saw
     * it: by [seen], taken at the click that started a change finished after a question or a second press, or else as
     * [now], which the click acts on, has it.
     */
    private inner class Attempt(
        now: View,
        val next: List<ConfigEdit>,
        added: List<ConfigEdit>,
        seen: Map<String, ConfigEdit> = emptyMap(),
    ) {
        val guards: Map<String, ConfigEdit> = seen(now, added.flatMap { listOfNotNull(it.path, (it as? ConfigEdit.Copy)?.from) }) + seen
        val preview: ConfigPreview<*> = file.preview(draft.with(next, guards), editable)

        /** Why it does not apply to the file, or may not be saved through this editor; the save asks the same again. */
        val refusal: SculkFailure? get() = preview.stale ?: preview.refusal
    }

    /**
     * Makes [next] the draft's edits once the [Attempt] at them is not refused. A [strict] change is also checked as a
     * save would check it, and refused when that finds a problem the draft did not have; a structural one only has to
     * apply, and a problem it leaves shows on the entry in red.
     */
    private fun stage(
        player: Player,
        now: View,
        next: List<ConfigEdit>,
        added: List<ConfigEdit>,
        strict: Boolean,
        seen: Map<String, ConfigEdit> = emptyMap(),
    ): Boolean {
        if (draft.saving) {
            text.tell(player, messages.saving)
            return false
        }
        val attempt = Attempt(now, next, added, seen)
        val refusal = attempt.refusal ?: if (strict) newProblem(now.preview.problem, attempt.preview.problem, added) else null
        if (refusal != null) {
            text.tell(player, messages.notChanged, "reason" to saves.reason(refusal))
            return false
        }
        draft.commit(next, attempt.guards)
        cached = View(draft.version, epoch.get(), attempt.preview)
        return true
    }

    /**
     * [after], when it is a problem the edits [added] brought rather than one the draft had. A check stops at the first
     * problem, so behind one that was there before, [before], only a problem where the edits are is known to be theirs.
     */
    private fun newProblem(before: SculkFailure?, after: SculkFailure?, added: List<ConfigEdit>): SculkFailure? {
        if (before == null || after == null) return after
        val same = if (before is WithheldFailure && after is WithheldFailure) before.sameAs(after) else before.message == after.message
        val at = pathOf(after)
        val elsewhere = at != null && added.none { at == it.path || EditorPaths.inside(at, it.path) || isAround(at, it.path) }
        return after.takeUnless { same || elsewhere }
    }

    // A problem with the whole file says nothing of where it came from.
    private fun isAround(outer: String, path: String): Boolean = outer.isNotEmpty() && EditorPaths.inside(path, outer)

    /** The guards, as [now] has them, of the lists and maps [paths] reach into that the draft does not guard yet; see [guardsOf]. */
    private fun seen(now: View, paths: List<String>): Map<String, ConfigEdit> =
        guardsOf(now.preview.held, paths).filterKeys { !draft.guarded(it) }

    /** Why the draft's guards and [seen] no longer hold for the file, or null while they do. */
    private fun changedSince(seen: Map<String, ConfigEdit>): SculkFailure? = file.preview(draft.guardEdits(seen), editable).stale

    /**
     * Asks for text under [title], a trusted template whose `<setting>` is [setting], and hands each answer to [accept]
     * with the guards of the lists and maps [path] reaches into, as [now], which this click acts on, has them. [accept]
     * returns where the menu opens after, or null to ask again. An answer given after one of those lists changed is
     * refused, and the menu comes back.
     */
    private fun prompt(
        click: MenuClick<EditorState>,
        now: View,
        path: String,
        title: String,
        setting: String,
        initial: String,
        allowEmpty: Boolean,
        accept: (String, Map<String, ConfigEdit>) -> EditorState?,
    ) {
        val player = click.player
        val state = click.state
        val seen = seen(now, listOf(path))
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
                                text.tell(player, messages.notChanged, "reason" to saves.reason(changed))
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
        if (draft.saving) return text.tell(click.player, messages.saving)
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
        const val KEPT_OUT_KEY = "that key holds a setting this editor keeps out; edit it in the file."
        const val NOT_SHOWN = "this editor does not show that setting any more; edit it in the file."
    }
}

/** [value] cut to [max] characters, with an ellipsis; `(empty)` for nothing. */
internal fun clip(value: String, max: Int = LORE_VALUE): String = when {
    value.isEmpty() -> "(empty)"
    value.length > max -> value.take(max - 1) + "…"
    else -> value
}

/** [text] from a comment, which has no length limit of its own, cut to what an item can be given. */
private fun bounded(text: String): String = if (text.length > COMMENT_TEXT) clip(text, COMMENT_TEXT) else text

private const val LORE_VALUE = 48
private const val COMMENT_TEXT = 2_000
