@file:OptIn(SculkExperimental::class)

package studio.sculk.placeholder

import kotlinx.coroutines.CoroutineExceptionHandler
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.execution.SculkScope
import studio.sculk.runtime.Outage
import studio.sculk.runtime.SculkLog
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A plugin's placeholders, rendered as MiniMessage tags: `shop:balance` is `<shop_balance>`, with
 * arguments as `<shop_balance:formatted>`. Pass a [resolver] to `Text.render`:
 *
 * ```kotlin
 * val balance = placeholders.audience("shop:balance", Refresh.UntilInvalidated) { bank.balance(uniqueId) }
 * text.render("<primary>Balance: <shop_balance>", placeholders.resolver(player))
 * balance.invalidate(player) // after a payment
 * ```
 *
 * A value is shown as its string form, unparsed, or as a component the placeholder builds itself;
 * neither a value nor an argument is ever parsed as MiniMessage.
 *
 * Threading: a synchronous resolver runs on whichever thread renders, which on Folia is any region
 * thread, several at once. It must be thread-safe, must not block and must not touch the world;
 * anything slow is an async placeholder, whose resolver runs in `ExecutionContext.Async` while renders
 * show the last value. Every member of the registry may be called from any thread.
 *
 * A resolver or format that throws while rendering leaves its tag as written and is reported to
 * the scope's failure handler, at most once a minute per placeholder. A failed async load is reported once, and
 * not again until a load of that placeholder succeeds, so a database outage writes one line, not one per retry;
 * a registry made with a log also writes there when the placeholder loads again.
 *
 * Kept values are bounded per placeholder, least recently used first out: [cacheSize] for a global
 * or audience placeholder, and [relationalCacheSize] for a relational one, whose values are kept per
 * viewer and target pair. Every placeholder and change listener belongs to [scope] and ends with it;
 * closing the registry ends them sooner. Registering a key twice is a wiring bug and throws.
 */
@SculkStable
public class PlaceholderRegistry(
    internal val scope: SculkScope,
    internal val clock: SculkClock = SculkClock.SYSTEM,
    /** Values kept per global or audience placeholder. */
    public val cacheSize: Int = DEFAULT_CACHE_SIZE,
    /** Values kept per relational placeholder, one per viewer and target pair. */
    public val relationalCacheSize: Int = DEFAULT_RELATIONAL_CACHE_SIZE,
) : SculkHandle {
    /**
     * A registry that also writes to [log]: a placeholder's first failed load as a warning, and a line when it
     * loads again after failing. Without a log the first failure goes to the scope's failure handler and the
     * recovery is not logged.
     */
    @SculkExperimental
    public constructor(
        scope: SculkScope,
        log: SculkLog,
        clock: SculkClock = SculkClock.SYSTEM,
        cacheSize: Int = DEFAULT_CACHE_SIZE,
        relationalCacheSize: Int = DEFAULT_RELATIONAL_CACHE_SIZE,
    ) : this(scope, clock, cacheSize, relationalCacheSize) {
        outageLog = log
    }

    @Volatile
    private var outageLog: SculkLog = ScopeFailureLog(scope)

    private val lock = Any()
    private val byTag = ConcurrentHashMap<String, SculkPlaceholder<*>>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val registrations = CopyOnWriteArrayList<Registration>()
    private val snapshots = CopyOnWriteArrayList<AudienceSnapshot<*>>()
    private var closed = false

    init {
        require(cacheSize > 0) { "A placeholder cache holds at least one value, but cacheSize was $cacheSize." }
        require(relationalCacheSize > 0) { "A relational cache holds at least one pair, but was $relationalCacheSize." }
        scope.resources.own(this)
    }

    /** Every open placeholder, ordered by tag: for listing, or for a bridge to another placeholder plugin. */
    public val registered: List<SculkPlaceholder<*>> get() = ArrayList(byTag.values).sortedBy { it.key.tag }

    /** Global placeholders only, for templates with no audience such as a console line or a server list message. */
    public fun resolver(): TagResolver = BoundResolver(this, Bound(null, null, null))

    /** Global placeholders, and audience placeholders for [audience]. */
    public fun resolver(audience: Audience): TagResolver = BoundResolver(this, Bound(audience, null, null))

    /**
     * For a line about [target] as [viewer] sees it, such as a nametag or a chat message: global
     * placeholders, audience placeholders for the target, and relational placeholders for the pair.
     */
    public fun resolver(viewer: Audience, target: Audience): TagResolver = BoundResolver(this, Bound(target, viewer, target))

    /**
     * Calls [listener] with every [PlaceholderChange], on the thread that caused it: the one that
     * invalidated, or the async thread that loaded a new value. It must be quick and thread-safe;
     * one that throws is reported to the scope's failure handler and the others still run. It ends when
     * the returned handle, the registry or its scope closes; a closed registry refuses it.
     */
    public fun onChange(listener: (PlaceholderChange) -> Unit): SculkHandle = synchronized(lock) {
        check(!closed) { "The placeholder registry of '${scope.name}' is closed; the change listener was not registered." }
        val registered = Listener(null, listener)
        // The handle leaves the scope as it closes, so listeners made and ended per player never pile up there.
        val handle = scope.resources.ownedHandle { listeners -= registered }
        registered.handle = handle
        listeners += registered
        handle
    }

    /**
     * Calls [listener] with each placeholder registered from now on, on the thread that registered it and once
     * [registered] holds it: for a bridge to a plugin that must be told every name. It must be thread-safe; one that
     * throws is reported to the scope's failure handler and the placeholder stays registered. It ends when the returned
     * handle, the registry or its scope closes; a closed registry refuses it.
     */
    @SculkExperimental
    public fun onRegister(listener: (SculkPlaceholder<*>) -> Unit): SculkHandle = synchronized(lock) {
        check(!closed) { "The placeholder registry of '${scope.name}' is closed; the registration listener was not registered." }
        val registration = Registration(listener)
        val handle = scope.resources.ownedHandle { registrations -= registration }
        registration.handle = handle
        registrations += registration
        handle
    }

    /**
     * Registers a global placeholder computed by [resolve] on the rendering thread.
     *
     * [format] turns a value into what is shown; by default a component is inserted as built and
     * anything else as its string form, unparsed. A null value shows as nothing.
     */
    public fun <T : Any> global(
        key: String,
        refresh: Refresh = Refresh.Live,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: PlaceholderContext.() -> T?,
    ): GlobalPlaceholder<T> =
        register(GlobalPlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Sync(resolve)))

    /** Registers a placeholder computed per audience by [resolve] on the rendering thread; see [global] for [format]. */
    public fun <T : Any> audience(
        key: String,
        refresh: Refresh = Refresh.Live,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: AudienceContext.() -> T?,
    ): AudiencePlaceholder<T> =
        register(AudiencePlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Sync(resolve)))

    /**
     * [audience], also answering for an audience known only by its id when [offline]: an offline
     * player that PlaceholderAPI asks about, or [AudiencePlaceholder.value] by id. Choose it for a
     * value read from stored data by [AudienceContext.uniqueId]; its resolver then must not need the
     * live audience, which [AudienceContext.isOnline] tells apart.
     */
    @SculkExperimental
    public fun <T : Any> audience(
        key: String,
        refresh: Refresh = Refresh.Live,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        offline: Boolean,
        resolve: AudienceContext.() -> T?,
    ): AudiencePlaceholder<T> =
        register(AudiencePlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Sync(resolve), offline))

    /** Registers a placeholder computed per viewer and target by [resolve] on the rendering thread; see [global] for [format]. */
    public fun <T : Any> relational(
        key: String,
        refresh: Refresh = Refresh.Live,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: RelationalContext.() -> T?,
    ): RelationalPlaceholder<T> =
        register(RelationalPlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Sync(resolve)))

    /**
     * Registers a global placeholder loaded by [resolve] in `ExecutionContext.Async`, for values
     * behind a database or the network. A render never waits: it shows the last loaded value, or
     * [initial] before the first, and starts a load when [refresh] says the value is stale and none
     * is running. A load that delivers a different value signals a change.
     *
     * A failed load is reported to the scope's failure handler; the last value stays shown and the
     * next attempt waits five seconds unless the placeholder is invalidated first.
     */
    public fun <T : Any> globalAsync(
        key: String,
        refresh: Refresh,
        initial: T? = null,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: suspend PlaceholderContext.() -> T?,
    ): GlobalPlaceholder<T> =
        register(GlobalPlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Async(resolve, initial)))

    /** Registers a placeholder loaded per audience by [resolve] in `ExecutionContext.Async`, as [globalAsync] describes. */
    public fun <T : Any> audienceAsync(
        key: String,
        refresh: Refresh,
        initial: T? = null,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: suspend AudienceContext.() -> T?,
    ): AudiencePlaceholder<T> =
        register(AudiencePlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Async(resolve, initial)))

    /** [audienceAsync], also answering for an audience known only by its id when [offline], as that overload of [audience] describes. */
    @SculkExperimental
    public fun <T : Any> audienceAsync(
        key: String,
        refresh: Refresh,
        initial: T? = null,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        offline: Boolean,
        resolve: suspend AudienceContext.() -> T?,
    ): AudiencePlaceholder<T> = register(
        AudiencePlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Async(resolve, initial), offline),
    )

    /** Registers a placeholder loaded per viewer and target by [resolve] in `ExecutionContext.Async`, as [globalAsync] describes. */
    public fun <T : Any> relationalAsync(
        key: String,
        refresh: Refresh,
        initial: T? = null,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: suspend RelationalContext.() -> T?,
    ): RelationalPlaceholder<T> =
        register(RelationalPlaceholder(PlaceholderKey.parse(key), refresh, arguments, format, this, ValueSource.Async(resolve, initial)))

    /**
     * A value per player loaded once by [load] in `ExecutionContext.Async` and shared by every placeholder
     * [AudienceSnapshot.audience] makes from it, kept by [refresh]; see [AudienceSnapshot]. [key] names it in the
     * log. With [offline], its placeholders also answer for an offline player, as [audience] describes.
     */
    @SculkExperimental
    public fun <S : Any> audienceSnapshot(
        key: String,
        refresh: Refresh,
        offline: Boolean = true,
        load: suspend (uniqueId: UUID) -> S?,
    ): AudienceSnapshot<S> {
        val snapshot = AudienceSnapshot(PlaceholderKey.parse(key), refresh, offline, this, load)
        synchronized(lock) {
            if (!closed) {
                snapshots += snapshot
                return snapshot
            }
        }
        snapshot.close()
        error("The placeholder registry of '${scope.name}' is closed; the snapshot $key was not made.")
    }

    /** Unregisters every placeholder and listener. The scope does this when it closes; closing twice does nothing. */
    override fun close() {
        val open = synchronized(lock) {
            if (closed) return
            closed = true
            // Not toList(), which reads the size first and fails when the only element leaves before it reads that.
            ArrayList(byTag.values)
        }
        val listening = ArrayList(listeners).map { it.handle } + ArrayList(registrations).map { it.handle }
        listeners.clear()
        registrations.clear()
        listening.forEach { it?.close() }
        snapshots.forEach(AudienceSnapshot<*>::close)
        open.forEach(SculkPlaceholder<*>::close)
        scope.resources.release(this)
    }

    private fun <P : SculkPlaceholder<*>> register(placeholder: P): P {
        synchronized(lock) {
            check(!closed) { "The placeholder registry of '${scope.name}' is closed; ${placeholder.key} was not registered." }
            val existing = byTag.putIfAbsent(placeholder.key.tag, placeholder)
            check(existing == null) { "Placeholder ${placeholder.key} is already registered; register each key once." }
        }
        // Outside the lock: a listener calls into another plugin.
        for (registration in registrations) {
            try {
                registration.call(placeholder)
            } catch (failure: Exception) {
                report(failure)
            }
        }
        return placeholder
    }

    internal fun forget(snapshot: AudienceSnapshot<*>) {
        snapshots -= snapshot
    }

    internal fun find(tag: String): SculkPlaceholder<*>? = byTag[tag]

    internal fun unregister(placeholder: SculkPlaceholder<*>) {
        byTag.remove(placeholder.key.tag, placeholder)
    }

    internal fun <C : PlaceholderContext, T : Any> store(
        name: String,
        refresh: Refresh,
        source: ValueSource<C, T>,
        relational: Boolean,
        changed: (Slot) -> Unit,
    ): ValueStore<C, T> {
        val capacity = if (relational) relationalCacheSize else cacheSize
        return ValueStore(refresh, source, capacity, clock, scope, Outage(outageLog, name, clock), changed)
    }

    /** Guards the links between this registry's placeholders, so checking for a cycle and adding a link are one step. */
    internal val links: Any = Any()

    /** Calls [listener] with the changes of [source] itself, never those of a later placeholder under the same key. */
    internal fun listen(source: SculkPlaceholder<*>, listener: (PlaceholderChange) -> Unit): SculkHandle {
        val registered = Listener(source, listener)
        listeners += registered
        return SculkHandle.once { listeners -= registered }
    }

    internal fun signal(source: SculkPlaceholder<*>, change: PlaceholderChange) {
        for (listener in listeners) {
            if (listener.source != null && listener.source !== source) continue
            try {
                listener.call(change)
            } catch (failure: Exception) {
                report(failure)
            }
        }
    }

    /** A change listener: of every placeholder when [source] is null. [handle] is how the scope owns a public one. */
    private class Listener(val source: SculkPlaceholder<*>?, val call: (PlaceholderChange) -> Unit) {
        var handle: SculkHandle? = null
    }

    /** A listener of [onRegister]; [handle] is how the scope owns it. */
    private class Registration(val call: (SculkPlaceholder<*>) -> Unit) {
        var handle: SculkHandle? = null
    }

    /** Hands [failure] to the scope's failure handler. */
    internal fun report(failure: Exception) {
        val handler = scope.coroutineContext[CoroutineExceptionHandler] ?: throw failure
        handler.handleException(scope.coroutineContext, failure)
    }

    @SculkStable
    public companion object {
        /** Values kept per placeholder: enough for every player on a large server with a few argument lists each. */
        public const val DEFAULT_CACHE_SIZE: Int = 1024

        /** Pairs kept per relational placeholder: 128 players each seeing 128 others, or more players seeing fewer. */
        public const val DEFAULT_RELATIONAL_CACHE_SIZE: Int = 16_384
    }
}

/** A component as built; anything else as its string form, which is never parsed. */
internal fun <T : Any> defaultFormat(value: T): ComponentLike = value as? ComponentLike ?: Component.text(value.toString())
