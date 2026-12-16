package studio.sculk.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withAsync
import studio.sculk.io.DurableFiles
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.name
import kotlin.time.Duration

/**
 * Several configuration files loaded, reloaded and watched as one: a plugin's `config.yml`, `messages.yml` and the rest.
 * [files] is what the block given to [load] returned, usually a class of the plugin's own holding each [ConfigFile],
 * and [all] lists them in the order they were loaded. Each stays the same instance for the life of the set, so an
 * editor or a watcher holding one always sees what is on disk.
 *
 * A [reload] reads and checks every file first and applies them only when all of them load: a mistake in one file
 * leaves every file as it was, and says which file, key and line. A file can still change on its own, through its own
 * [ConfigFile.save], [ConfigFile.update] or [ConfigFile.reload], or a [watch]ed edit; each file is always valid on
 * its own, as [ConfigFile] promises.
 *
 * Thread-safe. Listeners run on the thread that caused the change, after every file is released.
 */
@SculkExperimental
public class ConfigSet<F : Any> private constructor(
    /** What the block given to [load] returned. */
    public val files: F,
    all: List<ConfigFile<*>>,
) : SculkHandle {
    /** Every file of the set, in the order [load] loaded them. */
    public val all: List<ConfigFile<*>> = all.toList()

    private val reloadListeners = CopyOnWriteArrayList<() -> Unit>()
    private val changeListeners = CopyOnWriteArrayList<(ConfigFile<*>) -> Unit>()

    // Marks the thread announcing a reload of the whole set, whose files' own notices are not single changes.
    private val announcing = ThreadLocal.withInitial { false }

    @Volatile private var failed: Failed? = null

    private class Failed(val file: ConfigFile<*>?, val failure: SculkFailure)

    init {
        for (file in this.all) {
            file.onChange { if (!announcing.get()) changed(file) }
        }
    }

    /**
     * Why the last [reload] of the set, or the last reload a [watch] made of one of its files, was refused, naming the
     * file, key and line; null when none was, or once the set reloads, or that file, again. Until then the values in
     * use are the ones from before the refused change, and a diagnostics command can say so.
     */
    public val lastFailure: SculkFailure? get() = failed?.failure

    /**
     * Reads every file again and applies them all, or none: each file is read, migrated and checked first, and only
     * when every one loads are the new values applied, missing files generated and upgrades written. On success the
     * files' own `onChange` listeners run, then the [onReload] listeners once; [onChanged] listeners do not. On failure
     * live values stay unchanged. A failed write rolls earlier replacements back unless they changed again. The
     * failure names any file that could not be restored. A crash can interrupt a sequence of renames. A listener's
     * exception is rethrown after every listener has run.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    public fun reload(): SculkResult<Unit> = reloadWith(DurableFiles::moveAtomically)

    internal fun reloadWith(replace: (Path, Path) -> Unit): SculkResult<Unit> = when (val applied = apply(replace)) {
        is SculkResult.Success -> SculkResult.ok().also { announce(applied.value) }
        is SculkFailure -> applied
    }

    /**
     * [reload] for a coroutine on any thread, a tick thread included: reads and applies the files in
     * [ExecutionContext.Async], then resumes where it was called and runs the listeners there. Returns what [reload]
     * returns. Called outside a coroutine Sculk started, it throws [IllegalStateException].
     */
    public suspend fun reloadOffThread(): SculkResult<Unit> = when (val applied = withAsync { apply() }) {
        is SculkResult.Success -> SculkResult.ok().also { announce(applied.value) }
        is SculkFailure -> applied
    }

    /**
     * Runs [listener] after every change to the set's values: once after a [reload] of the set, and once after one
     * file changed on its own, saved, updated, reloaded or edited on disk under [watch]. For what holds something built
     * from a setting, such as a schedule, rather than reading [ConfigFile.value] on each use. Runs on the thread of the
     * change: the caller's for a reload or a save, the watch's context for an edit on disk.
     */
    public fun onReload(listener: () -> Unit): SculkHandle {
        reloadListeners += listener
        return SculkHandle { reloadListeners -= listener }
    }

    /**
     * Runs [listener] with the file that changed on its own: saved, updated or reloaded through its [ConfigFile], or
     * edited on disk under [watch], before the [onReload] listeners. Not for a [reload] of the whole set, which changes
     * them all. `file.path.name` is its name, such as `messages.yml`.
     */
    public fun onChanged(listener: (file: ConfigFile<*>) -> Unit): SculkHandle {
        changeListeners += listener
        return SculkHandle { changeListeners -= listener }
    }

    /**
     * Watches every file as [ConfigFile.watch] does: an edit on disk reloads that file alone, once it loads, and runs its
     * listeners, then the [onChanged] and [onReload] ones, in [scope], in [context] or the scope's home context. A
     * refused edit, or a listener's exception, goes to [onFailure] with the file it concerns, and a refused edit becomes
     * [lastFailure]. The returned handle stops every watcher, as closing [scope] does. Fails, watching nothing, when
     * the platform cannot watch one of the folders.
     */
    public fun watch(
        scope: SculkScope,
        debounce: Duration = ConfigFile.DEFAULT_DEBOUNCE,
        context: ExecutionContext? = null,
        onFailure: (file: ConfigFile<*>, failure: SculkFailure) -> Unit,
    ): SculkResult<SculkHandle> {
        val handles = mutableListOf<SculkHandle>()
        for (file in all) {
            val watched = file.watching(scope, debounce, context, { failure -> onFailure(file, failure) }) { outcome ->
                if (outcome != null) {
                    failed = Failed(file, outcome)
                } else {
                    clear(file)
                }
            }
            when (watched) {
                is SculkResult.Success -> handles += watched.value

                is SculkFailure -> {
                    SculkHandle.all(handles).close()
                    return watched
                }
            }
        }
        return SculkResult.success(SculkHandle.all(handles))
    }

    /** Stops every watcher of every file; see [ConfigFile.close]. The values stay readable. */
    override fun close() {
        SculkHandle.all(all).close()
    }

    /** Holds every file, stages each reload, and applies them all once every one is staged and written. */
    private fun apply(replace: (Path, Path) -> Unit = DurableFiles::moveAtomically): SculkResult<List<ConfigFile<*>.Pending>> =
        holdingAll(0) {
            val pending = mutableListOf<ConfigFile<*>.Pending>()
            for (file in all) {
                when (val staged = file.stage()) {
                    is SculkResult.Success -> pending += staged.value
                    is SculkFailure -> return@holdingAll refuse(file, staged)
                }
            }
            val result = ConfigCommit.commit(pending.map { it.destination }, replace) { path, failure ->
                refuse(all.first { it.path == path }, failure)
            }
            if (result is SculkFailure) return@holdingAll result
            pending.forEach { it.apply() }
            failed = null
            SculkResult.success(pending)
        }

    private fun refuse(file: ConfigFile<*>, failure: SculkFailure): SculkFailure {
        failed = Failed(file, failure)
        return failure
    }

    // Locks are taken in the set's order; a file belongs to one set, and a file alone takes only its own lock.
    private fun <R> holdingAll(index: Int, block: () -> R): R =
        if (index == all.size) block() else all[index].holding { holdingAll(index + 1, block) }

    private fun announce(pending: List<ConfigFile<*>.Pending>) {
        var first: Exception? = null
        fun guard(action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                first?.addSuppressed(error) ?: run { first = error }
            }
        }
        announcing.set(true)
        try {
            pending.forEach { guard(it::announce) }
        } finally {
            announcing.set(false)
        }
        reloadListeners.forEach { guard(it) }
        first?.let { throw it }
    }

    private fun changed(file: ConfigFile<*>) {
        clear(file)
        var first: Exception? = null
        val listeners = changeListeners.map { listener -> { listener(file) } } + reloadListeners
        for (listener in listeners) {
            try {
                listener()
            } catch (error: Exception) {
                first?.addSuppressed(error) ?: run { first = error }
            }
        }
        first?.let { throw it }
    }

    // A file that changed on its own no longer fails; a failure of another file stays.
    private fun clear(file: ConfigFile<*>) {
        if (failed?.file === file) failed = null
    }

    @SculkExperimental
    public companion object {
        /**
         * Loads the files [declare] names, in the order it names them, and returns them as one set holding what
         * [declare] returns. Each file loads as [SculkConfig.load] loads it, generated or upgraded as needed, so a file
         * whose migration reads another file can come after it. Fails with the first file that does not load, naming it,
         * its key and its line; the files loaded before it keep what loading them wrote.
         *
         * ```kotlin
         * class Files(val main: ConfigFile<Settings>, val messages: ConfigFile<Messages>)
         *
         * val configs = ConfigSet.load {
         *     Files(
         *         main = file(folder.resolve("config.yml")) { version = 2 },
         *         messages = file(folder.resolve("messages.yml")),
         *     )
         * }
         * ```
         *
         * Blocks on file I/O: never call it on a tick thread. A file named twice throws [IllegalArgumentException].
         */
        public fun <F : Any> load(declare: ConfigSetBuilder.() -> F): SculkResult<ConfigSet<F>> {
            val builder = ConfigSetBuilder()
            val files = try {
                builder.declare()
            } catch (refused: ConfigSetBuilder.Refused) {
                return refused.failure
            }
            return SculkResult.success(ConfigSet(files, builder.loaded))
        }
    }
}

/** Names the files of a [ConfigSet]; see [ConfigSet.load]. */
@SculkExperimental
public class ConfigSetBuilder internal constructor() {
    internal val loaded = mutableListOf<ConfigFile<*>>()

    // Ends the block at the first file that does not load; ConfigSet.load turns it back into that failure.
    internal class Refused(val failure: SculkFailure) : RuntimeException(failure.message, null, false, false)

    /** Loads [path] as [SculkConfig.load] does, with [options], into the set; the set fails if it does not load. */
    public fun <T : Any> file(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>.() -> Unit = {}): ConfigFile<T> {
        val absolute = path.toAbsolutePath().normalize()
        require(loaded.none { it.path.toAbsolutePath().normalize() == absolute }) { "${path.name} is named twice in one ConfigSet." }
        return when (val file = SculkConfig.load(path, serializer, options)) {
            is SculkResult.Success -> file.value.also { loaded += it }
            is SculkFailure -> throw Refused(file)
        }
    }

    /** [file] with the serializer found by type. */
    public inline fun <reified T : Any> file(path: Path, noinline options: ConfigOptions<T>.() -> Unit = {}): ConfigFile<T> =
        file(path, serializer<T>(), options)
}
