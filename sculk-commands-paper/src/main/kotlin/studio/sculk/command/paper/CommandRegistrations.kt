package studio.sculk.command.paper

import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.command.CommandSpec
import studio.sculk.map
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

/**
 * The commands a plugin's tree is built from. [rebuild] has the server build the tree again and runs on [global];
 * [rebuildLater] does so without waiting, and does nothing once the server drops the tree by itself.
 */
internal class CommandRegistrations(
    private val global: CoroutineContext,
    private val rebuild: () -> SculkResult<Unit>,
    private val rebuildLater: () -> Unit,
) {
    private val entries = CopyOnWriteArrayList<Registration>()

    /** True once the server has built its tree, after which only a rebuild changes it. */
    @Volatile
    var published = false

    val specs: List<CommandSpec> get() = entries.map { it.spec }

    /** Adds [specs] before the tree is built; closing the handle removes exactly these, rebuilding a tree built since. */
    fun add(specs: List<CommandSpec>): SculkHandle {
        val batch = specs.map(::Registration)
        entries += batch
        return handle(batch)
    }

    /**
     * Adds [specs] to a tree already built. They are added in the same step as the rebuild and taken out again unless the
     * caller gets the handle: a caller cancelled before the rebuild changes nothing, and one cancelled after it has it undone.
     */
    suspend fun addLive(specs: List<CommandSpec>): SculkResult<SculkHandle> {
        val batch = specs.map(::Registration)
        val handle = handle(batch)
        var kept = false
        try {
            val rebuilt = withContext(global) {
                entries += batch
                // A rebuild that throws may have read the batch before it did, so it stays for the close below to undo.
                rebuild().also { if (it is SculkFailure) entries.removeAll(batch.toSet()) }
            }
            kept = true
            return rebuilt.map { handle }
        } finally {
            if (!kept) handle.close()
        }
    }

    private fun handle(batch: List<Registration>): SculkHandle = SculkHandle.once {
        if (entries.removeAll(batch.toSet()) && published) rebuildLater()
    }

    /** One registration; the same spec may be registered twice, and each handle removes only its own. */
    private class Registration(val spec: CommandSpec)
}
