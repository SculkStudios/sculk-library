package studio.sculk.placeholder

import net.kyori.adventure.text.ComponentLike
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One value per player, loaded in `ExecutionContext.Async` and shared by every placeholder made from it, so a
 * dozen tags about one player's stored row cost one load, not twelve. Get one with
 * [PlaceholderRegistry.audienceSnapshot]:
 *
 * ```kotlin
 * val voter = placeholders.audienceSnapshot("votes:voter", Refresh.Every(30.seconds)) { id -> voters.find(id).getOrNull() }
 * voter.audience("votes:total") { it?.total ?: 0 }
 * voter.audience("votes:streak") { it?.streak ?: 0 }
 * voter.prime(player.uniqueId) // on join, so the first render already has it
 * ```
 *
 * A read never waits: it returns the last loaded value, or null before the first, and starts a load when
 * [refresh] says the value is stale and none is running. A load that brings a different value signals a change
 * for every placeholder made from the snapshot. A failed load keeps the last value and is reported as an async
 * placeholder's is: once, until a load succeeds again. Values are kept like an audience placeholder's, bounded
 * by the registry's cache size.
 *
 * Belongs to the registry: closing either closes the snapshot and the placeholders made from it. Thread-safe.
 */
@SculkExperimental
public class AudienceSnapshot<S : Any> internal constructor(
    /** Names the snapshot in the log; it is not a tag. */
    public val key: PlaceholderKey,
    /** How long a loaded value is kept before the next read loads it again. */
    public val refresh: Refresh,
    /** Whether the placeholders made from it answer for an audience known only by its id, such as an offline player. */
    public val answersOffline: Boolean,
    private val registry: PlaceholderRegistry,
    load: suspend (UUID) -> S?,
) : SculkHandle {
    private val closed = AtomicBoolean()
    private val dependents = CopyOnWriteArrayList<AudiencePlaceholder<*>>()
    private val values: ValueStore<SnapshotContext, S> = registry.store<SnapshotContext, S>(
        "Placeholder snapshot $key",
        refresh,
        ValueSource.Async<SnapshotContext, S>({ load(uniqueId) }, null),
        relational = false,
    ) { slot -> (slot.subject as? UUID)?.let(::signal) }

    /** True once closed, by [close] or with the registry. */
    public val isClosed: Boolean get() = closed.get()

    /**
     * The value for the player with [uniqueId]: the last loaded one, or null before the first load or when the
     * load found nothing. A stale value starts a load in the background; this never waits.
     */
    public fun read(uniqueId: UUID): S? = values.read(Slot(uniqueId, null, emptyList()), SnapshotContext(key, uniqueId))

    /** Starts loading [uniqueId]'s value now unless a fresh one is kept, as when the player joins. Never waits. */
    public fun prime(uniqueId: UUID) {
        read(uniqueId)
    }

    /** Marks [uniqueId]'s value stale, as after the stored row changed; the next read loads it again and shows the old one meanwhile. */
    public fun invalidate(uniqueId: UUID) {
        values.invalidate(Slot(uniqueId, null, emptyList()))
        signal(uniqueId)
    }

    /** Marks every value stale, as after a reload. */
    public fun invalidate() {
        values.invalidate(null)
        dependents.forEach { it.signal(PlaceholderChange.Everyone(it.key)) }
    }

    /**
     * Registers an audience placeholder [key] whose value [resolve] computes from the player's snapshot, null
     * before it has loaded or when it is absent. [resolve] runs on the rendering thread and must only read the
     * snapshot; see [PlaceholderRegistry.global] for [format]. The audience is [AudienceContext.audience]; the
     * console and other audiences without an id get null.
     */
    public fun <T : Any> audience(
        key: String,
        arguments: List<PlaceholderArgument<*>> = emptyList(),
        format: (T) -> ComponentLike = ::defaultFormat,
        resolve: AudienceContext.(snapshot: S?) -> T?,
    ): AudiencePlaceholder<T> {
        check(!isClosed) { "The snapshot $this is closed; <$key> was not registered." }
        val placeholder = registry.audience(key, Refresh.Live, arguments, format, offline = answersOffline) {
            resolve(uniqueId?.let(::read))
        }
        dependents += placeholder
        return placeholder
    }

    /** Stops loading and closes every placeholder made from the snapshot. Closing twice does nothing. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        dependents.forEach(SculkPlaceholder<*>::close)
        dependents.clear()
        values.close()
        registry.forget(this)
    }

    override fun toString(): String = "AudienceSnapshot($key)"

    private fun signal(uniqueId: UUID) {
        dependents.forEach { it.signal(PlaceholderChange.Audience(it.key, uniqueId)) }
    }
}

/** What a snapshot's load sees: the id of the player it loads for. */
internal class SnapshotContext(key: PlaceholderKey, val uniqueId: UUID) : PlaceholderContext(key, emptyList(), emptyList())
