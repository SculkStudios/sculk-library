package studio.sculk.playerdata.testing

import kotlinx.coroutines.CompletableDeferred
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.playerdata.CountingStore
import studio.sculk.playerdata.PlayerCounter
import studio.sculk.playerdata.PlayerStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Profiles in memory, for tests: seed profiles with [put], read what was saved with [saved], make loads
 * or saves fail with [failLoads] and [failSaves], and hold them in flight with [holdLoads] and
 * [holdSaves] to stage a race. Thread-safe.
 *
 * Given [counters], it keeps them as [studio.sculk.playerdata.PlayerStore.rows] with a database does:
 * [studio.sculk.playerdata.PlayerData.increment] adds to the stored profile, and a save writes each counter
 * as its change since the profile was last read or written.
 *
 * ```kotlin
 * val store = FakePlayerStore<Profile>()
 * store.put(steve, Profile(coins = 50))
 * val held = store.holdSaves()
 * ```
 */
@SculkExperimental
public class FakePlayerStore<T : Any>(override val counters: List<PlayerCounter<T>> = emptyList()) :
    PlayerStore<T>,
    CountingStore<T> {
    private val profiles = ConcurrentHashMap<UUID, T>()
    private val loadGate = AtomicReference<CompletableDeferred<Unit>?>(null)
    private val saveGate = AtomicReference<CompletableDeferred<Unit>?>(null)
    private val loadCount = AtomicInteger()
    private val saveCount = AtomicInteger()

    /** While set, every load fails with it. */
    @Volatile public var failLoads: SculkFailure? = null

    /** While set, every save fails with it and stores nothing. */
    @Volatile public var failSaves: SculkFailure? = null

    /** How many loads were asked for, finished or not. */
    public val loads: Int get() = loadCount.get()

    /** How many saves were asked for, finished or not. */
    public val saves: Int get() = saveCount.get()

    /** Every profile stored now. */
    public val all: Map<UUID, T> get() = profiles.toMap()

    /** Stores [profile] for [playerId], as if a save had written it. */
    public fun put(playerId: UUID, profile: T) {
        profiles[playerId] = profile
    }

    /** What is stored for [playerId], or null. */
    public fun saved(playerId: UUID): T? = profiles[playerId]

    /** Makes every load wait, after counting it, until the returned handle closes. */
    public fun holdLoads(): SculkHandle = hold(loadGate)

    /** Makes every save wait, after counting it and before storing, until the returned handle closes. */
    public fun holdSaves(): SculkHandle = hold(saveGate)

    override suspend fun load(playerId: UUID): SculkResult<T?> {
        loadCount.incrementAndGet()
        loadGate.get()?.await()
        failLoads?.let { return it }
        return SculkResult.success(profiles[playerId])
    }

    override suspend fun save(playerId: UUID, profile: T): SculkResult<Unit> {
        saveCount.incrementAndGet()
        saveGate.get()?.await()
        failSaves?.let { return it }
        profiles[playerId] = profile
        return SculkResult.ok()
    }

    override suspend fun saveCounted(playerId: UUID, profile: T, base: T): SculkResult<T> {
        saveCount.incrementAndGet()
        saveGate.get()?.await()
        failSaves?.let { return it }
        val stored = profiles.compute(playerId) { _, current ->
            if (current == null) {
                profile
            } else {
                counters.fold(profile) { merged, counter ->
                    counter.set(merged, counter.get(current) + counter.get(profile) - counter.get(base))
                }
            }
        }
        return SculkResult.success(checkNotNull(stored))
    }

    override suspend fun add(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Boolean> {
        failSaves?.let { return it }
        val added = profiles.computeIfPresent(playerId) { _, current -> counter.set(current, counter.get(current) + by) }
        return SculkResult.success(added != null)
    }

    override suspend fun create(playerId: UUID, profile: T): SculkResult<Boolean> {
        failSaves?.let { return it }
        return SculkResult.success(profiles.putIfAbsent(playerId, profile) == null)
    }

    private fun hold(gate: AtomicReference<CompletableDeferred<Unit>?>): SculkHandle {
        val held = CompletableDeferred<Unit>()
        check(gate.compareAndSet(null, held)) { "These calls are already held; close that handle first." }
        return SculkHandle {
            gate.compareAndSet(held, null)
            held.complete(Unit)
        }
    }
}
