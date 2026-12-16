@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import kotlinx.coroutines.Job
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigCollection
import studio.sculk.config.ConfigEdit
import studio.sculk.config.ConfigField
import studio.sculk.config.ConfigFile
import studio.sculk.config.WithheldFailure
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuSpec
import studio.sculk.prompt.TextQuestion
import studio.sculk.task.Answer
import studio.sculk.text.Text

/**
 * Where an operator is in the chest editor: a stack of the screens they opened, the deepest last, each at the page it
 * shows. A screen is a section, a list or map, an entry of one, or with [Stop.choosing] the choices of a setting. Back
 * pops one, so each opens beneath the one it came from. [arrange] is whether clicks on the entries of the list shown
 * move them; it ends when the operator leaves the list.
 */
internal data class EditorState(val trail: List<Stop> = listOf(Stop("", 0)), val arrange: Boolean = false) {
    data class Stop(val section: String, val page: Int, val choosing: Boolean = false)

    val here: Stop get() = trail.last()

    fun into(section: String): EditorState = copy(trail = trail + Stop(section, 0), arrange = false)

    fun choose(setting: String): EditorState = copy(trail = trail + Stop(setting, 0, choosing = true), arrange = false)

    fun up(): EditorState = if (trail.size > 1) copy(trail = trail.dropLast(1), arrange = false) else this

    fun turn(page: Int): EditorState = copy(trail = trail.dropLast(1) + here.copy(page = page))
}

/**
 * The changes one open editor holds and has not saved, as the [ConfigEdit]s a save applies in order, with an
 * [ConfigEdit.Unchanged] guard first for each list or map they reach into, taken at the click that started the first
 * edit inside it: a save then refuses, rather than edits the wrong entry, when the file changed underneath. The one place
 * edits gather before the one save, so a section, a list and an entry change the same draft. Thread-safe: clicks stage
 * on the player's thread and a save completes off it.
 */
internal class Draft {
    private var edits: List<ConfigEdit> = emptyList()
    private var guards: Map<String, ConfigEdit> = emptyMap()

    @Volatile var saving: Boolean = false

    /** Advances with every change, so a view drawn from the draft knows when it is out of date. */
    @Volatile var version: Long = 0
        private set

    /** The guards, then the edits: what a save applies. */
    @Synchronized fun all(): List<ConfigEdit> = guards.values + edits

    /** The guards alone, with [added] beside those held. */
    @Synchronized fun guardEdits(added: Map<String, ConfigEdit> = emptyMap()): List<ConfigEdit> = (added + guards).values.toList()

    /** The edits without their guards. */
    @Synchronized fun changes(): List<ConfigEdit> = edits

    /** What [all] would be once [commit] takes the same. */
    @Synchronized fun with(next: List<ConfigEdit>, added: Map<String, ConfigEdit>): List<ConfigEdit> = guarding(next, added).values + next

    // A guard outlives no edit it was taken for: a list nothing in the draft reaches into any more may change freely.
    private fun guarding(next: List<ConfigEdit>, added: Map<String, ConfigEdit>): Map<String, ConfigEdit> =
        (added + guards).filterKeys { list -> next.any { it.touches(list) } }

    private fun ConfigEdit.touches(outer: String): Boolean =
        EditorPaths.within(path, outer) || (this is ConfigEdit.Copy && EditorPaths.within(from, outer))

    @Synchronized fun guarded(path: String): Boolean = path in guards

    /** Makes [next] the edits, with the guards held and [added], a held one first, for the lists and maps they reach into. */
    @Synchronized fun commit(next: List<ConfigEdit>, added: Map<String, ConfigEdit>) {
        guards = guarding(next, added)
        edits = next.toList()
        version++
    }

    /** Drops every edit and guard, returning how many edits there were. */
    @Synchronized fun clear(): Int = edits.size.also {
        edits = emptyList()
        guards = emptyMap()
        version++
    }

    /** How many edits touch [prefix] or something inside it; every edit for the empty prefix. */
    @Synchronized fun count(prefix: String = ""): Int = edits.count { it.touches(prefix) }
}

/**
 * An [ConfigEdit.Unchanged] for each outermost list or map of [held] that one of [paths] reaches into, by its path,
 * holding what it held when [held] was read: its fingerprint covers every entry inside, so one guard per list is enough.
 */
internal fun guardsOf(held: List<ConfigCollection>, paths: Iterable<String>): Map<String, ConfigEdit> {
    val lists = held.filter { it.shape == ConfigCollection.Shape.LIST || it.shape == ConfigCollection.Shape.MAP }
    val guards = LinkedHashMap<String, ConfigEdit>()
    for (path in paths) {
        val outer = lists.filter { EditorPaths.within(path, it.path) }.minByOrNull { it.path.length } ?: continue
        guards.getOrPut(outer.path) { outer.unchanged() }
    }
    return guards
}

/** What the chest editor needs from the server: overridden by unit tests, which have none. */
internal interface EditorHost {
    /** The longest text [ask] takes. */
    val textCapacity: Int

    /** Asks [player] [question] where they can answer it. */
    suspend fun ask(player: Player, question: TextQuestion): Answer<String>

    /** Starts [block] on the clicking player's thread, outliving the menu, as [MenuClick.launch] does. */
    fun launch(click: MenuClick<EditorState>, block: suspend () -> Unit): Job

    /** Shows [spec] at [state] to [player] again, after a question closed it. */
    fun reopen(player: Player, spec: MenuSpec<EditorState>, state: EditorState)

    /** The item on [player]'s cursor, or null for none, to read and never to change: the click that saw it is refused. */
    fun cursor(player: Player): ItemStack?

    /** The item in [player]'s main hand, or null for none, to read and never to change. */
    fun hand(player: Player): ItemStack?

    /** Milliseconds from a fixed point, for how long a Q press waits for its second. */
    fun now(): Long

    /** Reports a plugin hook that failed; the editor carries on without it. */
    fun report(message: String, failure: Exception)

    /** Hears that [editor] is closed for good: its menu closed with no question of its own in its place. */
    fun ended(editor: ChestEditor)
}

/**
 * The shared save path of both front ends: checks the permission again on the player's thread, writes through
 * [ConfigFile.update] off it with [schedule], tells the player the outcome, and runs the saved callback.
 *
 * The order is fixed: the file's `onChange` listeners run inside the update, a notice to the other editors open on the
 * file among them, then the player is told, then [onSaved] runs, all on the worker [schedule] chose.
 */
internal class Saves(
    private val text: Text,
    private val allowed: (Player) -> Boolean,
    private val onSaved: ((ConfigAdminEdit) -> Unit)?,
    /** Runs the work off every tick thread, or `refused` when the plugin is shutting down. */
    private val schedule: (work: () -> Unit, refused: () -> Unit) -> Unit,
    private val owner: String,
    private val messages: ConfigAdminMessages = ConfigAdminMessages(),
    private val editable: (ConfigField) -> Boolean = { true },
    private val words: ConfigAdminWords = ConfigAdminWords(),
) {
    /**
     * [failure], one the file gave for this editor's filter, as the player reads it. The file withholds what may name or
     * quote a setting the editor keeps out, and the operator's words say so in its place.
     */
    fun reason(failure: SculkFailure): String {
        if (failure is WithheldFailure && words.problemElsewhere.isNotEmpty()) return words.problemElsewhere
        return listOfNotNull(failure.message, failure.hint).joinToString(" ")
    }

    /** Saves [changes], each a path from [ConfigFile.fields] to its new value, after [guards], as [save] with edits does. */
    fun save(player: Player, file: ConfigFile<*>, changes: Map<String, String>, guards: List<ConfigEdit>, then: (Boolean) -> Unit = {}) =
        save(player, file, changes.map { (path, value) -> ConfigEdit.Set(path, value) }, guards, then)

    /**
     * Saves [edits] after [guards] to [file] for [player], called on the player's thread; [then] runs with whether they
     * were saved, on whichever thread the outcome was known.
     */
    fun save(player: Player, file: ConfigFile<*>, edits: List<ConfigEdit>, guards: List<ConfigEdit>, then: (Boolean) -> Unit = {}) {
        if (edits.isEmpty()) {
            text.tell(player, messages.nothingChanged)
            then(false)
            return
        }
        // Security boundary: the editor may have stayed open after its permission was taken away.
        if (!allowed(player)) {
            text.tell(player, messages.noPermission)
            then(false)
            return
        }
        val refused = {
            text.tell(player, messages.shuttingDown, "plugin" to owner)
            then(false)
        }
        schedule({
            var saved = false
            var unheard: Exception? = null
            try {
                val result = update(player, file, guards + edits) { failure -> unheard = failure }
                when (result) {
                    is SculkResult.Success -> {
                        saved = true
                        text.tell(player, messages.saved, "count" to edits.size)
                        onSaved?.invoke(ConfigAdminEdit(player, file, edits.map { it.path }.distinct()))
                    }

                    is SculkFailure -> text.tell(player, messages.notSaved, "reason" to reason(result))
                }
            } finally {
                then(saved)
            }
            unheard?.let { throw it }
        }, refused)
    }

    /**
     * Saves [edits] as [player]. The file throws what a change listener threw after the new value was written: that goes
     * to [listenerFailed], and the save still counts as the success it is.
     */
    private fun update(
        player: Player,
        file: ConfigFile<*>,
        edits: List<ConfigEdit>,
        listenerFailed: (Exception) -> Unit,
    ): SculkResult<Any?> {
        val worker = Thread.currentThread()
        var written = false
        val heard = file.onChange { if (Thread.currentThread() === worker) written = true }
        return try {
            Savers.by(player) { file.update(edits, editable) }
        } catch (failure: Exception) {
            if (!written) throw failure
            listenerFailed(failure)
            SculkResult.success(null)
        } finally {
            heard.close()
        }
    }
}

/** Who is saving on this thread, so the file's listeners, which run inside the save, can tell the other editors who it was. */
internal object Savers {
    private val current = ThreadLocal<Player?>()

    fun <R> by(player: Player, save: () -> R): R {
        val outer = current.get()
        current.set(player)
        try {
            return save()
        } finally {
            current.set(outer)
        }
    }

    /** The player whose editor is saving on this thread, or null for a change made otherwise. */
    fun now(): Player? = current.get()
}
