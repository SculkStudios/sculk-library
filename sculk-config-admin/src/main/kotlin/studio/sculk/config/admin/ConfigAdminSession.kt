@file:OptIn(SculkExperimental::class)

package studio.sculk.config.admin

import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.config.ConfigFile
import studio.sculk.inventory.MenuSpec
import studio.sculk.text.Text
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One player's chest editor open on [file], from [ConfigAdmin.openSessions]. The editor already redraws itself, and
 * tells the player why, when the file changes: [refresh] is for a change it cannot see, such as a value the plugin's
 * entry looks read from elsewhere. Thread-safe.
 */
@SculkExperimental
public class ConfigAdminSession internal constructor(
    /** Who has the editor open. */
    public val player: Player,
    /** The file it edits. */
    public val file: ConfigFile<*>,
    internal val editor: ChestEditor,
) {
    // Redraws the menu showing the editor now; a question the editor asks closes it and a new one opens after.
    @Volatile private var redraw: () -> Unit = {}

    /** Whether the player still has the editor: its menu, or a question it asked in its place. */
    public val isOpen: Boolean get() = editor.isOpen

    /** How many changes wait in the editor to be saved. */
    public val unsaved: Int get() = editor.unsaved

    /** Draws the editor again from the file as it is now, on the player's thread, called from any thread. */
    public fun refresh() {
        editor.forget()
        redraw()
    }

    internal fun shown(redraw: () -> Unit) {
        this.redraw = redraw
    }

    override fun toString(): String = "ConfigAdminSession(${player.name}, ${file.path.fileName}, unsaved=$unsaved)"
}

/**
 * The chest editors a [ConfigAdmin] has open, by file, and the one `onChange` listener per file that tells them it
 * changed: each open editor but the one whose save caused it is told why, by [ConfigAdminMessages.savedByOther] or
 * [ConfigAdminMessages.changedOnDisk], and redrawn. A reload that read the same values again only redraws. [alive]
 * drops a session whose player left without the menu closing.
 */
internal class EditorSessions(
    private val text: Text,
    private val messages: ConfigAdminMessages,
    private val report: (String, Exception) -> Unit,
    private val alive: (ConfigAdminSession) -> Boolean = { true },
) {
    private val open = CopyOnWriteArrayList<ConfigAdminSession>()

    /** The listener on a file, and the value the file had when its editors were last told of one. */
    private class Listening(val handle: SculkHandle, var seen: Any)

    // Guarded by itself, together with open's membership.
    private val listening = HashMap<ConfigFile<*>, Listening>()

    fun opened(session: ConfigAdminSession) {
        // Not the session: the listener stays for the file's other editors, and would keep this player and their draft.
        val file = session.file
        synchronized(listening) {
            open += session
            listening.getOrPut(file) {
                val seen = file.value
                Listening(file.onChange { changed(file) }, seen)
            }
        }
    }

    fun ended(editor: ChestEditor) = synchronized(listening) {
        open.filter { it.editor === editor || !alive(it) }.forEach(::drop)
    }

    fun showing(spec: MenuSpec<EditorState>): ConfigAdminSession? = open.firstOrNull { it.editor.spec === spec }

    fun of(file: ConfigFile<*>): List<ConfigAdminSession> {
        val (live, gone) = open.filter { it.file === file }.partition { it.isOpen && alive(it) }
        if (gone.isNotEmpty()) synchronized(listening) { gone.forEach(::drop) }
        return live
    }

    // Caller holds listening.
    private fun drop(session: ConfigAdminSession) {
        if (!open.remove(session)) return
        if (open.none { it.file === session.file }) listening.remove(session.file)?.handle?.close()
    }

    private fun differs(file: ConfigFile<*>): Boolean = synchronized(listening) {
        val known = listening[file] ?: return true
        val now = file.value
        (now != known.seen).also { known.seen = now }
    }

    // Runs inside the save or reload, on its thread; nothing here may fail the change that caused it.
    private fun changed(file: ConfigFile<*>) {
        val by = Savers.now()
        val name = file.path.fileName.toString()
        val differs = differs(file)
        for (session in of(file)) {
            try {
                if (by != null && by.uniqueId == session.player.uniqueId && session.editor.saving) continue
                if (!differs) {
                    session.refresh()
                    continue
                }
                if (by != null) {
                    text.tell(session.player, messages.savedByOther, "player" to by.name, "file" to name)
                } else {
                    text.tell(session.player, messages.changedOnDisk, "file" to name)
                }
                session.refresh()
            } catch (failure: Exception) {
                report("Telling ${session.player.name} that $name changed failed", failure)
            }
        }
    }
}
