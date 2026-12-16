package studio.sculk.config

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import org.snakeyaml.engine.v2.nodes.MappingNode
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.withAsync
import studio.sculk.flatMap
import studio.sculk.map
import studio.sculk.onSuccess
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * One typed configuration file. [value] is always a valid, fully decoded configuration: a reload
 * or save that fails to parse, migrate or validate leaves it and the file untouched and returns why.
 *
 * Thread-safe. Saving, updating and reloading are serialised; readers take one snapshot of the
 * value and its source text without waiting for a writer's file I/O. Listeners
 * run after the file is released, so a listener may itself save or reload.
 */
@SculkStable
public class ConfigFile<T : Any> internal constructor(
    /** The file this reads and writes. */
    public val path: Path,
    private val serializer: KSerializer<T>,
    private val options: ConfigOptions<T>,
    loaded: ConfigLoader.Loaded<T>,
) : SculkHandle {
    @Volatile
    private var snapshot = loaded

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(T) -> Unit>()

    // Guarded by itself, together with closed.
    private val watchers = mutableListOf<SculkHandle>()
    private var closed = false

    /** The last configuration loaded, reloaded, saved or updated; always valid. Never blocks. */
    public val value: T get() = snapshot.value

    /**
     * Reads the file again. On success the new value replaces [value] and the listeners run on the
     * calling thread; on failure nothing changes. A listener's exception is rethrown after every
     * listener has run.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    public fun reload(): SculkResult<T> = refresh().also { result -> if (result is SculkResult.Success) notifyAll(result.value) }

    /**
     * [reload] for a coroutine on any thread, a tick thread included: reads the file in
     * [ExecutionContext.Async], then resumes where it was called and runs the listeners there, so a
     * reload command's listeners run on the sender's thread. Returns what [reload] returns; on
     * failure nothing changes. A listener's exception is rethrown after every listener has run.
     * Called outside a coroutine Sculk started, it throws [IllegalStateException].
     */
    @SculkExperimental
    public suspend fun reloadOffThread(): SculkResult<T> {
        val result = withAsync { refresh() }
        if (result is SculkResult.Success) notifyAll(result.value)
        return result
    }

    /**
     * Writes [value] into the file, keeping the operator's comments, key order and unknown keys, then
     * makes it the current value and runs the listeners on the calling thread. The merged file must
     * pass every check a load runs, or nothing is written. The write is atomic where the file system
     * allows: a crash leaves the old file or the new one.
     *
     * Fails with [ConfigConflict], writing nothing, when the file changed on disk since it was last
     * read or written, including during validation. An external write can still race the final check
     * and rename. Blocks on file I/O: never call it on a tick thread.
     */
    public fun save(value: T): SculkResult<Unit> {
        val saved = synchronized(lock) { write(value) }
        return saved.map(::notifyAll)
    }

    /**
     * What a [reload] would change in the file now, such as keys an operator deleted that it would add
     * back, worked out without writing anything or changing [value]. Fails as a [reload] would.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    @SculkExperimental
    public fun plan(): SculkResult<ConfigPlan> = synchronized(lock) { ConfigLoader.plan(path, serializer, options) }

    /**
     * The settings an editor can change, depth first, with their current values; see [ConfigField]. The settings inside
     * the entries of lists and maps are listed too, at paths such as `wheel-rewards[2].weight`; [collections] lists
     * the lists and maps themselves. The settings of a section that is null are not listed until it is set.
     */
    public fun fields(): List<ConfigField> = layout(collect = false).fields

    /**
     * The lists and maps of the configuration, and its sections that may be null, depth first, each before the
     * collections inside its entries: what an editor needs to add, remove, move and rename entries through [ConfigEdit].
     * Lists and maps of sealed choices are left to the file.
     */
    @SculkExperimental
    public fun collections(): List<ConfigCollection> = layout(collect = true).collections

    /**
     * What [fields] would list after [edits], for an editor that shows a change set before saving it, such as the
     * settings of an entry it inserted. Fails when an edit cannot be applied, as [check] does; the result is not
     * checked otherwise, so a value a load would refuse is listed as it was entered. Never blocks on file I/O.
     */
    @SculkExperimental
    public fun fields(edits: List<ConfigEdit>): SculkResult<List<ConfigField>> = preview(edits).map { it.fields }

    /** What [collections] would list after [edits]; see [fields] with edits. Never blocks on file I/O. */
    @SculkExperimental
    public fun collections(edits: List<ConfigEdit>): SculkResult<List<ConfigCollection>> = preview(edits).map { it.collections }

    /**
     * The value at [path] after [edits], read by [serializer]: an entry of a list or map, a section or a single value,
     * for an editor that shows it, such as an icon for each entry of a list. The value is not checked, as [fields]
     * with edits does not check it. Fails when an edit cannot be applied, when nothing is at [path], or when the
     * place holds another type than [serializer] reads; see [holds]. Never blocks on file I/O.
     */
    @SculkExperimental
    public fun <E> get(path: String, serializer: KSerializer<E>, edits: List<ConfigEdit> = emptyList()): SculkResult<E> {
        val value = snapshot.value
        return ConfigLoader.get(this.path, this.serializer, options, value, path, serializer, edits)
    }

    /**
     * Whether the type places what [serializer] reads at [path], whether or not it may be null, as [get] and
     * [ConfigEdit.Replace] require. It reads the type alone, so an entry that does not exist can be asked about:
     * `rewards[0]` stands for every entry of `rewards`, even while the list is empty. False for a path the type lacks.
     */
    @SculkExperimental
    public fun holds(path: String, serializer: KSerializer<*>): Boolean {
        val slot = ConfigLoader.slot(this.serializer, options, path) ?: return false
        return slot.sameType(ConfigSchema.slot(serializer.descriptor, emptyList(), options.module), options.module)
    }

    /**
     * The keys of the section at [path], the empty path for the top, in the order its class declares them, as the
     * paths of [fields] and [collections] write them; empty when [path] is not a section. Read from the type alone, so
     * a list that is empty, or a section that is null, still has its place among its neighbours. Keys an editor
     * cannot offer, sealed choices and free-form sections, are left out.
     */
    @SculkExperimental
    public fun keysOf(path: String): List<String> {
        val slot = ConfigLoader.slot(serializer, options, path) ?: return emptyList()
        if (slot.shape != ConfigCollection.Shape.SECTION) return emptyList()
        return ConfigSchema.elements(slot, options.module).filter { it.second.shape != null }.map { ConfigPaths.quote(it.first) }
    }

    /**
     * The path of every value of [value] that is a secret, in file order, as [fields] writes paths: each [ConfigSecret],
     * and each value inside a property marked [SecretValue], such as `rsa.private-key` or `tokens.default`, empty ones
     * included. Found in sections, lists, maps and sealed subtypes alike, from the type alone; a value under a key the
     * type does not read is not listed. Never blocks on file I/O.
     */
    @SculkExperimental
    public fun secretPaths(): List<String> {
        val value = snapshot.value
        return secrets().paths(root(), YamlEncoding.encode(serializer, value, options.module))
    }

    /**
     * The file as it was last read or written, the text [value] comes from, with every value [secretPaths] lists
     * replaced by `<redacted>`, for a support bundle or a diagnostics paste. Comments, key order and unknown keys stay,
     * laid out as Sculk writes the file. A secret that is empty, null or only names an environment variable,
     * `${'$'}{NAME}`, is kept, as it reveals nothing and says how the secret is set. Never blocks on file I/O.
     */
    @SculkExperimental
    public fun redactedText(): String {
        val text = snapshot.text
        return YamlTree.print(secrets().redact(root(), YamlTree.parse(text)))
    }

    private fun secrets(): ConfigSecrets =
        ConfigSecrets(options.module) { text -> Placeholders.resolveLeniently(text, options.environment) }

    private fun root(): Slot = ConfigSchema.root(serializer.descriptor, options.module)

    /**
     * Sets each setting in [changes], a path from [fields] to its new value as text, and saves the
     * result as [save] does, failing the same way. The text is literal: `${NAME}` in it is kept as
     * written and never read from the environment, so an editor's input cannot reveal a variable. The new value must pass every check a load
     * runs, or nothing changes and the failure names the first setting that did not. The edit is made
     * to the value as it is when the file is held, so concurrent updates never undo one another.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    @OptIn(SculkExperimental::class)
    public fun update(changes: Map<String, String>): SculkResult<T> = update(sets(changes))

    /**
     * Applies [edits] in order and saves the result as [save] does, failing the same way: values set, and entries of
     * lists and maps inserted, copied, removed, moved and renamed, all or none. Each edit addresses the value as the
     * edits before it left it; see [ConfigEdit]. The result must pass every check a load runs, or nothing changes and
     * the failure names the path that did not, such as `wheel-rewards[2].weight`. The edits are made to the value as
     * it is when the file is held, so concurrent updates never undo one another; put [ConfigCollection.unchanged] first
     * to refuse them instead when an index may have moved since it was read.
     *
     * The operator's comments stay with their entries: an entry moved or renamed keeps its own, a removed entry's go
     * with it, and an inserted entry carries its class's `@Comment` lines, as a generated file would.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    @SculkExperimental
    public fun update(edits: List<ConfigEdit>): SculkResult<T> {
        val saved = synchronized(lock) { edited(edits).flatMap { edited -> write(edited.value, edited.replay) } }
        return saved.onSuccess(::notifyAll)
    }

    /**
     * [update] with [edits] for an editor that keeps out the settings [editable] refuses, which runs holding the file, on
     * this thread. [ConfigPreview.refusal] is asked about the value as it is then, so no reload or save comes between the
     * answer and the write. A failure tells nothing of what is kept out; see [ProtectedSetting] and [WithheldFailure].
     */
    @SculkInternal
    @OptIn(SculkExperimental::class)
    public fun update(edits: List<ConfigEdit>, editable: (ConfigField) -> Boolean): SculkResult<T> {
        val saved = synchronized(lock) {
            val preview = preview(edits, editable)
            val refused = preview.stale ?: preview.refusal
            if (refused != null) {
                refused
            } else {
                val written = edited(edits).flatMap { edited -> write(edited.value, edited.replay) }
                if (written is SculkFailure) preview.told(written) else written
            }
        }
        return saved.onSuccess(::notifyAll)
    }

    /** What an editor that keeps out the settings [editable] refuses draws and decides by; see [ConfigPreview]. */
    @SculkInternal
    @OptIn(SculkExperimental::class)
    public fun preview(edits: List<ConfigEdit>, editable: (ConfigField) -> Boolean): ConfigPreview<T> =
        ConfigPreview(path, serializer, options, snapshot, edits, editable)

    /**
     * The value [update] with [changes] would save, checked by the same rules and failing the same way, without
     * writing the file, changing [value] or running a listener: for an editor that checks a value when it is
     * entered and saves later. Never blocks on file I/O, so it is safe on a tick thread.
     */
    @SculkExperimental
    public fun check(changes: Map<String, String>): SculkResult<T> = check(sets(changes))

    /**
     * The value [update] with [edits] would save, checked by the same rules and failing the same way, without writing
     * the file, changing [value] or running a listener. Never blocks on file I/O, so it is safe on a tick thread.
     */
    @SculkExperimental
    public fun check(edits: List<ConfigEdit>): SculkResult<T> = edited(edits).map { it.value }

    @OptIn(SculkExperimental::class)
    private fun sets(changes: Map<String, String>): List<ConfigEdit> = changes.map { (key, value) -> ConfigEdit.Set(key, value) }

    @OptIn(SculkExperimental::class)
    private fun edited(edits: List<ConfigEdit>): SculkResult<ConfigLoader.Edited<T>> =
        ConfigLoader.edit(path, serializer, options, snapshot.value, edits)

    private fun layout(collect: Boolean): ConfigLayout {
        val loaded = snapshot
        return ConfigLoader.layout(
            serializer,
            options,
            YamlEncoding.encode(serializer, loaded.value, options.module),
            YamlTree.parse(loaded.text),
            collect,
        )
    }

    @OptIn(SculkExperimental::class)
    private fun preview(edits: List<ConfigEdit>): SculkResult<ConfigLayout> {
        val loaded = snapshot
        return ConfigLoader.preview(path, serializer, options, loaded, edits)
    }

    /**
     * Runs [listener] with the new value after every successful reload or save. The file is released first, so when two
     * threads save at once the older value may arrive last: a listener that keeps state reads [value] instead.
     */
    public fun onChange(listener: (T) -> Unit): SculkHandle {
        listeners += listener
        return SculkHandle { listeners -= listener }
    }

    /**
     * Reloads when the file changes on disk, [debounce] after the last change of a burst, so an
     * editor's several writes per save cause one reload. Changes Sculk itself wrote are ignored.
     *
     * The file is read on a watcher thread; listeners and [onFailure] then run in [scope], in
     * [context], or in the scope's home context when it is null: the global region on a server, the
     * plugin executor on a proxy. [onFailure] receives every rejected reload and every exception a
     * listener throws, which does not stop the other listeners.
     *
     * [scope] owns the watcher: it stops when the scope closes, or earlier when the returned handle is
     * closed, and a change that arrives after the scope closed is not delivered. Fails when the platform
     * cannot watch the directory. Watching a [close]d file, or in a closed scope, is a wiring bug and
     * throws, as does a [context] the platform has no thread for.
     */
    public fun watch(
        scope: SculkScope,
        debounce: Duration = DEFAULT_DEBOUNCE,
        context: ExecutionContext? = null,
        onFailure: (SculkFailure) -> Unit,
    ): SculkResult<SculkHandle> = watching(scope, debounce, context, onFailure) {}

    /**
     * [watch], also handing [outcome] each watched reload's result, where the listeners and [onFailure] run, before
     * them: null when the file reloaded, the failure when it was refused.
     */
    internal fun watching(
        scope: SculkScope,
        debounce: Duration,
        context: ExecutionContext?,
        onFailure: (SculkFailure) -> Unit,
        outcome: (SculkFailure?) -> Unit,
    ): SculkResult<SculkHandle> {
        require(!debounce.isNegative() && debounce.isFinite()) { "A debounce must be finite and not negative, but was $debounce." }
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; ${path.name} would never be watched." }
        val dispatcher = context?.let(scope.execution::dispatcher) ?: scope.execution.home
        synchronized(watchers) {
            check(!closed) { "${path.name} is closed and can no longer be watched." }
            return SculkResult.catching("watch ${path.name}") {
                val watcher = ConfigWatcher.start(path, debounce.inWholeMilliseconds) {
                    reloadChanged(onFailure, outcome) { action -> deliver(scope, dispatcher, action) }
                }
                watchers += watcher
                lateinit var handle: SculkHandle
                handle = SculkHandle.once {
                    scope.resources.release(handle)
                    synchronized(watchers) { watchers -= watcher }
                    watcher.close()
                }
                scope.resources.own(handle)
            }
        }
    }

    /** Stops every watcher; later [watch] calls throw. [value] stays readable and [reload] and [save] keep working. */
    override fun close() {
        val open = synchronized(watchers) {
            closed = true
            watchers.toList().also { watchers.clear() }
        }
        SculkHandle.all(open).close()
    }

    private fun refresh(): SculkResult<T> = synchronized(lock) { ConfigLoader.read(path, serializer, options).map(::install) }

    // Caller holds lock, so no reload or other save moves the snapshot between the check and the write.
    private fun write(value: T, prepare: (MappingNode) -> Unit = {}): SculkResult<T> =
        ConfigLoader.save(path, serializer, options, value, snapshot, prepare).map(::install)

    private fun install(loaded: ConfigLoader.Loaded<T>): T {
        snapshot = loaded
        return loaded.value
    }

    private fun reloadChanged(onFailure: (SculkFailure) -> Unit, outcome: (SculkFailure?) -> Unit, deliver: (() -> Unit) -> Unit) {
        try {
            // A watcher queued during a set commit must compare the final contents after any rollback.
            val result = synchronized(lock) {
                val text = path.readIfPresent() ?: return
                if (text == snapshot.text) return
                refresh()
            }
            when (result) {
                is SculkResult.Success -> deliver {
                    outcome(null)
                    notify(result.value) { error -> onFailure(failureOf(error)) }
                }

                is SculkFailure -> deliver {
                    outcome(result)
                    onFailure(result)
                }
            }
        } catch (error: Exception) {
            val failure = failureOf(error)
            deliver {
                outcome(failure)
                onFailure(failure)
            }
        }
    }

    /**
     * A reload of this file read and checked, held back until [ConfigSet] knows every file of the set reloads: then
     * [apply] makes it [value] after all destinations have committed while [holding] every file.
     */
    internal inner class Pending(private val staged: ConfigLoader.Staged<T>) {
        val destination: ConfigCommit get() = staged.destination

        fun apply() {
            install(staged.loaded)
        }

        /** Runs the listeners with the applied value, on the calling thread, after the file is released. */
        fun announce() = notifyAll(staged.loaded.value)
    }

    /** What [reload] would make [value], read and checked without writing or applying it; call it while [holding] the file. */
    internal fun stage(): SculkResult<Pending> = ConfigLoader.stage(path, serializer, options).map(::Pending)

    /** Runs [block] holding this file, so no save, update or reload of it runs meanwhile. */
    internal fun <R> holding(block: () -> R): R = synchronized(lock, block)

    // The scope may close between the check and the launch; a change it no longer wants is dropped either way.
    private fun deliver(scope: SculkScope, dispatcher: CoroutineDispatcher, action: () -> Unit) {
        if (scope.isClosed) return
        try {
            scope.launch(dispatcher) { action() }
        } catch (_: IllegalStateException) {
            return
        }
    }

    private fun failureOf(error: Exception): SculkFailure =
        (error as? SculkFailureException)?.failure ?: SculkFailure.OperationFailed("apply a change to ${path.name}", error)

    private fun notify(value: T, onError: (Exception) -> Unit) {
        for (listener in listeners) {
            try {
                listener(value)
            } catch (error: Exception) {
                onError(error)
            }
        }
    }

    private fun notifyAll(value: T) {
        var first: Exception? = null
        notify(value) { error ->
            val thrown = first
            // Two listeners may throw one shared instance, which cannot be suppressed by itself.
            if (thrown == null) {
                first = error
            } else if (thrown !== error) {
                thrown.addSuppressed(error)
            }
        }
        first?.let { throw it }
    }

    @SculkStable
    public companion object {
        /** How long [watch] waits after the last change of a burst by default. */
        public val DEFAULT_DEBOUNCE: Duration = 500.milliseconds
    }
}

/** Loads typed configuration files. */
@SculkStable
public object SculkConfig {
    /** The key holding a file's schema version. */
    public const val VERSION_KEY: String = "config-version"

    /**
     * Reads [path] into a [ConfigFile], creating it from the type's defaults when it does not exist
     * and adding keys the file lacks. Every property of [T] needs a default so the file can be
     * generated; a type without one is a wiring bug and throws.
     */
    public fun <T : Any> load(
        path: Path,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>.() -> Unit = {},
    ): SculkResult<ConfigFile<T>> {
        val configured = ConfigOptions<T>(path.name).apply(options)
        return ConfigLoader.read(path, serializer, configured).map { loaded -> ConfigFile(path, serializer, configured, loaded) }
    }

    /** Loads [path] as [T] with its serializer found by type; see the overload that takes one for what loading does. */
    public inline fun <reified T : Any> load(path: Path, noinline options: ConfigOptions<T>.() -> Unit = {}): SculkResult<ConfigFile<T>> =
        load(path, serializer<T>(), options)

    /**
     * What [load] would do to [path] with these [options], without writing anything: the migrations
     * it would run, the keys it would add and the unknown keys it would keep. A file that would fail
     * to load fails the same way here. Use it for an upgrade preview or a `--dry-run` command.
     *
     * Blocks on file I/O: never call it on a tick thread.
     */
    @SculkExperimental
    public fun <T : Any> plan(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>.() -> Unit = {}): SculkResult<ConfigPlan> =
        ConfigLoader.plan(path, serializer, ConfigOptions<T>(path.name).apply(options))

    /**
     * The values of the YAML file at [path], read without a type and never written: sections as `Map<String, Any?>` in
     * file order, lists as `List`, and each value as `String`, `Long`, `Double`, `Boolean` or null, as [ConfigSection]
     * reads them. Text is exactly as written, `${NAME}` placeholders unresolved. Use it to read a file another plugin or
     * an older version wrote, before deciding how to import or upgrade it.
     *
     * Fails with [InvalidConfig] for text that is not YAML or whose top level is not a section of text keys, and with
     * [studio.sculk.SculkFailure.OperationFailed] when the file cannot be read, as when it does not exist. Blocks on file
     * I/O: never call it on a tick thread.
     */
    @SculkExperimental
    public fun read(path: Path): SculkResult<Map<String, Any?>> = ConfigLoader.values(path)

    /**
     * Writes [values] to [path] as YAML, the counterpart of [read], for a file there is no type for yet, such as one an
     * importer assembles from an older plugin's: sections as `Map`s with text keys, in their order, lists as any
     * `Collection`, and each value as `String`, any `Number`, `Boolean` or null, laid out as Sculk writes its files,
     * with [header] as comment lines at the top. Text that YAML would read as something else, such as empty text,
     * `null`, `no` or `123`, is quoted, so it reads back as the same text.
     *
     * Text is literal: `${'$'}{NAME}` is written `$${'$'}{NAME}`, so it is never read from the environment. With [fileText] it is
     * written as file text instead, as [read] returns it and a migration's `transform` takes it, so a placeholder stays
     * one and `write(to, read(from).getOrThrow(), fileText = true)` copies a file's values.
     *
     * The write replaces the file in one step where the file system allows, so a crash leaves the old file or the new
     * one. A new file is created readable by its owner alone with [ownerOnly], where POSIX permissions exist; an existing
     * file keeps its permissions. Fails with [studio.sculk.SculkFailure.OperationFailed] when the file cannot be written,
     * and with [InvalidConfig] for a key the YAML writer cannot write back, such as one over 128 characters. A value of
     * any other kind is a programming error and throws [IllegalArgumentException], writing nothing. Blocks on file I/O:
     * never call it on a tick thread.
     */
    @SculkExperimental
    public fun write(
        path: Path,
        values: Map<String, Any?>,
        header: List<String> = emptyList(),
        fileText: Boolean = false,
        ownerOnly: Boolean = false,
    ): SculkResult<Unit> = ConfigLoader.writeValues(path, values, header, fileText, ownerOnly)

    /** [plan] for a reified type. */
    @SculkExperimental
    public inline fun <reified T : Any> plan(path: Path, noinline options: ConfigOptions<T>.() -> Unit = {}): SculkResult<ConfigPlan> =
        plan(path, serializer<T>(), options)
}
