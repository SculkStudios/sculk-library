package studio.sculk.placeholder

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.map
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.minutes

/**
 * A registered placeholder: global, per audience, or relational. Values of type [T] are kept and
 * refreshed by its [refresh] policy, and shown through its format, so a value is never parsed as
 * MiniMessage unless the placeholder itself builds a component from it.
 *
 * Closing it unregisters it; the registry's scope closes it too. Thread-safe.
 */
@SculkStable
public sealed class SculkPlaceholder<T : Any>(
    /** The key it was registered under, whose [PlaceholderKey.tag] templates write. */
    public val key: PlaceholderKey,
    /** How long a value is kept before it is computed or loaded again. */
    public val refresh: Refresh,
    /** True when values load in the async context while renders show the last one. */
    public val isAsync: Boolean,
    arguments: List<PlaceholderArgument<*>>,
    private val format: (T) -> ComponentLike,
    internal val registry: PlaceholderRegistry,
) : SculkHandle {
    /** The arguments its tag takes, in order. */
    public val arguments: List<PlaceholderArgument<*>> = arguments.toList()

    private val closed = AtomicBoolean()

    // Every link this placeholder is an end of, as source or as dependent. Guarded by the registry's links lock.
    private val links = ArrayList<Link>()
    private val nextFailureReport = AtomicLong(Long.MIN_VALUE)
    private val heldFailures = AtomicInteger()

    init {
        require(this.arguments.distinctBy { it.name }.size == this.arguments.size) { "<${key.tag}> declares two arguments with one name." }
        require(this.arguments.dropWhile { !it.isOptional }.all { it.isOptional }) {
            "<${key.tag}> declares a required argument after an optional one."
        }
    }

    /** True once closed, by [close] or with the registry's scope; a closed placeholder no longer resolves. */
    public val isClosed: Boolean get() = closed.get()

    /** [value] as this placeholder shows it; null shows as nothing. */
    public fun render(value: T?): Component = value?.let { format(it).asComponent() } ?: Component.empty()

    /** Marks every value stale and signals [PlaceholderChange.Everyone]. */
    public abstract fun invalidate()

    /**
     * Invalidates this placeholder whenever [source] signals a change: for the same audience or
     * pair when both placeholders are of the same kind, for everyone otherwise. For a value derived
     * from another placeholder's. Lasts until either is closed; a placeholder registered later under
     * the same key is a new source and needs a link of its own. Linking across registries, in a cycle
     * or with a closed placeholder is a wiring bug and throws.
     */
    public fun invalidateWith(source: SculkPlaceholder<*>) {
        require(source.registry === registry) { "${source.key} belongs to another placeholder registry." }
        synchronized(registry.links) {
            check(!isClosed) { "$key is closed, so nothing can invalidate it." }
            check(!source.isClosed) { "${source.key} is closed, so it will never invalidate $key." }
            require(!source.reaches(this)) { "Invalidating $key with ${source.key} would form a cycle." }
            val link = Link(source, this, registry.listen(source, ::invalidateFor))
            links += link
            source.links += link
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(registry.links) {
            for (link in links) {
                val other = if (link.source === this) link.dependent else link.source
                other.links -= link
                link.subscription.close()
            }
            links.clear()
        }
        values.close()
        registry.unregister(this)
    }

    override fun toString(): String = "${this::class.simpleName}($key)"

    internal abstract fun accepts(bound: Bound): Boolean

    internal abstract fun component(bound: Bound, arguments: List<String>): SculkResult<Component>

    internal abstract fun invalidateFor(change: PlaceholderChange)

    internal abstract val values: ValueStore<*, T>

    internal fun signal(change: PlaceholderChange) {
        if (!isClosed) registry.signal(this, change)
    }

    /**
     * Reports a render that threw [failure] to the registry, at most once per [FAILURE_REPORT_INTERVAL]
     * with a count of those held back since, so a broken tag on a scoreboard does not log every tick.
     */
    internal fun renderFailed(failure: Exception) {
        val now = registry.clock.monotonicNanos()
        val due = nextFailureReport.get()
        if (now < due || !nextFailureReport.compareAndSet(due, now + FAILURE_REPORT_INTERVAL.inWholeNanoseconds)) {
            heldFailures.incrementAndGet()
            return
        }
        val held = heldFailures.getAndSet(0)
        val heldBack = if (held == 0) "" else "; $held similar failures since the last report were held back"
        registry.report(IllegalStateException("<${key.tag}> failed to render and was left as written$heldBack.", failure))
    }

    private fun reaches(other: SculkPlaceholder<*>): Boolean =
        this === other || links.any { it.dependent === this && it.source.reaches(other) }

    /** [dependent] is invalidated with [source] through [subscription]. */
    private class Link(val source: SculkPlaceholder<*>, val dependent: SculkPlaceholder<*>, val subscription: SculkHandle)

    /**
     * What [read] gives for [arguments], as written and parsed. It gets a copy: the written ones become part of a kept
     * value's key, and a caller may go on to change the list it passed.
     */
    internal inline fun <R> reading(arguments: List<String>, read: (written: List<String>, parsed: List<Any>) -> R): SculkResult<R> {
        val written = if (arguments.isEmpty()) emptyList() else java.util.List.copyOf(arguments)
        return parse(written).map { read(written, it) }
    }

    /** The tag's [raw] arguments read against [arguments]; a missing, extra or invalid one is a failure naming it. */
    internal fun parse(raw: List<String>): SculkResult<List<Any>> {
        // Most tags take no arguments, and every render of one passes here.
        if (raw.isEmpty() && arguments.isEmpty()) return NO_ARGUMENTS
        if (raw.size > arguments.size) {
            return SculkFailure.InvalidInput("<${key.tag}>", "at most ${arguments.size} arguments", "${raw.size}")
        }
        val parsed = arguments.mapIndexed { index, argument ->
            val text = raw.getOrNull(index)
            val value = if (text == null) argument.default else argument.parse(text)
            value
                ?: return SculkFailure.InvalidInput(
                    "<${key.tag}> argument $argument",
                    argument.expected,
                    text?.let {
                        "'$it'"
                    } ?: "nothing",
                )
        }
        return SculkResult.success(parsed)
    }
}

/**
 * A placeholder with one value for everyone, such as the number of players online. Its tag
 * resolves in every template.
 */
@SculkStable
public class GlobalPlaceholder<T : Any> internal constructor(
    key: PlaceholderKey,
    refresh: Refresh,
    arguments: List<PlaceholderArgument<*>>,
    format: (T) -> ComponentLike,
    registry: PlaceholderRegistry,
    source: ValueSource<PlaceholderContext, T>,
) : SculkPlaceholder<T>(key, refresh, source is ValueSource.Async, arguments, format, registry) {
    override val values: ValueStore<PlaceholderContext, T> =
        registry.store("Placeholder <${key.tag}>", refresh, source, relational = false) { signal(PlaceholderChange.Everyone(key)) }

    /**
     * The value for [arguments] under the refresh policy: computed now, kept, or for an async
     * placeholder the last loaded value while a newer one loads. Invalid arguments are a failure.
     */
    public fun value(arguments: List<String> = emptyList()): SculkResult<T?> =
        reading(arguments) { written, parsed -> values.read(Slot(null, null, written), PlaceholderContext(key, this.arguments, parsed)) }

    override fun invalidate() {
        values.invalidate(null)
        signal(PlaceholderChange.Everyone(key))
    }

    override fun accepts(bound: Bound): Boolean = true

    override fun component(bound: Bound, arguments: List<String>): SculkResult<Component> = value(arguments).map(::render)

    override fun invalidateFor(change: PlaceholderChange): Unit = invalidate()
}

/**
 * A placeholder with a value per audience, such as a player's balance. Its tag resolves where a
 * template is rendered for an audience; elsewhere it is left as written.
 */
@SculkStable
public class AudiencePlaceholder<T : Any> internal constructor(
    key: PlaceholderKey,
    refresh: Refresh,
    arguments: List<PlaceholderArgument<*>>,
    format: (T) -> ComponentLike,
    registry: PlaceholderRegistry,
    source: ValueSource<AudienceContext, T>,
    offline: Boolean = false,
) : SculkPlaceholder<T>(key, refresh, source is ValueSource.Async, arguments, format, registry) {
    override val values: ValueStore<AudienceContext, T> =
        registry.store("Placeholder <${key.tag}>", refresh, source, relational = false) { signal(changeOf(it.subject)) }

    /**
     * Whether it answers for an audience known only by its id, such as an offline player: registered
     * with `offline = true`, because its resolver needs no more than [AudienceContext.uniqueId].
     */
    @SculkExperimental
    public val answersOffline: Boolean = offline

    /** The value for [audience] and [arguments] under the refresh policy, as [GlobalPlaceholder.value] describes. */
    public fun value(audience: Audience, arguments: List<String> = emptyList()): SculkResult<T?> = reading(arguments) { written, parsed ->
        values.read(Slot(identity(audience), null, written), AudienceContext(key, this.arguments, parsed, audience))
    }

    /**
     * The value for the audience with [uniqueId], such as an offline player, whose [name] is known or
     * null, as [GlobalPlaceholder.value] describes. The resolver sees an [AudienceContext] whose
     * [AudienceContext.isOnline] is false, and the value is kept with the same audience's online one.
     * A placeholder that does not [answersOffline] fails with [SculkFailure.UnsupportedCapability],
     * as its resolver may need the live audience.
     */
    @SculkExperimental
    public fun value(uniqueId: UUID, name: String? = null, arguments: List<String> = emptyList()): SculkResult<T?> {
        if (!answersOffline) {
            return SculkFailure.UnsupportedCapability(
                "<${key.tag}> for an audience known only by its id",
                "it was not registered with offline = true",
            )
        }
        val audience = OfflineAudience(uniqueId, name)
        return reading(arguments) { written, parsed ->
            values.read(Slot(uniqueId, null, written), AudienceContext(key, this.arguments, parsed, audience, false))
        }
    }

    override fun invalidate() {
        values.invalidate(null)
        signal(PlaceholderChange.Everyone(key))
    }

    /** Marks [audience]'s values stale and signals the change, such as after a payment. */
    public fun invalidate(audience: Audience): Unit = invalidateSubject(identity(audience))

    /** Marks the values of the audience with [uniqueId] stale, for changes known only by id, such as an offline payment. */
    public fun invalidate(uniqueId: UUID): Unit = invalidateSubject(uniqueId)

    private fun invalidateSubject(subject: Any) {
        if (arguments.isEmpty()) values.invalidate(Slot(subject, null, emptyList())) else values.invalidate { it.subject == subject }
        signal(changeOf(subject))
    }

    private fun changeOf(subject: Any?): PlaceholderChange =
        if (subject is UUID) PlaceholderChange.Audience(key, subject) else PlaceholderChange.Everyone(key)

    override fun accepts(bound: Bound): Boolean = bound.audience != null

    override fun component(bound: Bound, arguments: List<String>): SculkResult<Component> =
        value(checkNotNull(bound.audience) { "<${key.tag}> needs an audience." }, arguments).map(::render)

    override fun invalidateFor(change: PlaceholderChange): Unit = when (change) {
        is PlaceholderChange.Audience -> invalidate(change.uniqueId)
        is PlaceholderChange.Everyone, is PlaceholderChange.Relation -> invalidate()
    }
}

/**
 * A placeholder with a value per viewer and target, such as a nametag colour that depends on
 * whether the viewer and the target share a team. Its tag resolves where a template is rendered
 * for a viewer and a target; elsewhere it is left as written.
 */
@SculkStable
public class RelationalPlaceholder<T : Any> internal constructor(
    key: PlaceholderKey,
    refresh: Refresh,
    arguments: List<PlaceholderArgument<*>>,
    format: (T) -> ComponentLike,
    registry: PlaceholderRegistry,
    source: ValueSource<RelationalContext, T>,
) : SculkPlaceholder<T>(key, refresh, source is ValueSource.Async, arguments, format, registry) {
    override val values: ValueStore<RelationalContext, T> =
        registry.store("Placeholder <${key.tag}>", refresh, source, relational = true) { signal(changeOf(it.subject, it.target)) }

    /** The value for [viewer] seeing [target] with [arguments], as [GlobalPlaceholder.value] describes. */
    public fun value(viewer: Audience, target: Audience, arguments: List<String> = emptyList()): SculkResult<T?> =
        reading(arguments) { written, parsed ->
            values.read(Slot(identity(viewer), identity(target), written), RelationalContext(key, this.arguments, parsed, viewer, target))
        }

    override fun invalidate() {
        values.invalidate(null)
        signal(PlaceholderChange.Everyone(key))
    }

    /** Marks the values for [viewer] seeing [target] stale and signals the change. */
    public fun invalidate(viewer: Audience, target: Audience): Unit = invalidatePair(identity(viewer), identity(target))

    private fun invalidatePair(viewer: Any, target: Any) {
        if (arguments.isEmpty()) {
            values.invalidate(Slot(viewer, target, emptyList()))
        } else {
            values.invalidate { it.subject == viewer && it.target == target }
        }
        signal(changeOf(viewer, target))
    }

    private fun changeOf(viewer: Any?, target: Any?): PlaceholderChange =
        if (viewer is UUID && target is UUID) PlaceholderChange.Relation(key, viewer, target) else PlaceholderChange.Everyone(key)

    override fun accepts(bound: Bound): Boolean = bound.viewer != null && bound.target != null

    override fun component(bound: Bound, arguments: List<String>): SculkResult<Component> {
        val viewer = checkNotNull(bound.viewer) { "<${key.tag}> needs a viewer." }
        val target = checkNotNull(bound.target) { "<${key.tag}> needs a target." }
        return value(viewer, target, arguments).map(::render)
    }

    override fun invalidateFor(change: PlaceholderChange): Unit = when (change) {
        is PlaceholderChange.Relation -> invalidatePair(change.viewer, change.target)
        is PlaceholderChange.Everyone, is PlaceholderChange.Audience -> invalidate()
    }
}

private val FAILURE_REPORT_INTERVAL = 1.minutes

private val NO_ARGUMENTS: SculkResult<List<Any>> = SculkResult.success(emptyList())
