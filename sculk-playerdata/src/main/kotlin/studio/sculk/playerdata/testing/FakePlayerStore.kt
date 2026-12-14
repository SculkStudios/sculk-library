package studio.sculk.playerdata.testing

import kotlinx.coroutines.CompletableDeferred
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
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
 * ```kotlin
 * val store = FakePlayerStore<Profile>()
 * store.put(steve, Profile(coins = 50))
 * val held = store.holdSaves()
 * ```
 */
@SculkExperimental
public class FakePlayerStore<T : Any> : PlayerStore<T> {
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

    private fun hold(gate: AtomicReference<CompletableDeferred<Unit>?>): SculkHandle {
        val held = CompletableDeferred<Unit>()
        check(gate.compareAndSet(null, held)) { "These calls are already held; close that handle first." }
        return SculkHandle {
            gate.compareAndSet(held, null)
            held.complete(Unit)
        }
    }
}
