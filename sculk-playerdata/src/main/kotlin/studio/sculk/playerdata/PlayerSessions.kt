package studio.sculk.playerdata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/** One player's profile as last changed; [version] counts changes, and an [unloaded] snapshot is never changed again. */
internal class Snapshot<T : Any>(val value: T, val version: Long, val unloaded: Boolean = false)

/** One player's profile in memory. [holders] and [idleSince] change only inside the map's `compute` for [id]. */
internal class Entry<T : Any>(val id: UUID) {
    /** Completes once the load ended: with null when [state] holds the profile, or with why it failed. */
    val ready = CompletableDeferred<SculkFailure?>()
    val state = AtomicReference<Snapshot<T>?>(null)
    val saving = Mutex()

    @Volatile var savedVersion = 0L
    var holders = 0
    var idleSince = 0L

    val isDirty: Boolean get() = state.get()?.let { it.version > savedVersion } ?: false
}

/**
 * The engine behind every [PlayerData]: profiles in memory, held by claims, saved one save at a time per
 * player. A platform binding drives it: [claim] in a login preload, [attach] at join and [detach] at
 * quit, keyed by the platform's player object, and [adopt] for players already online when it opens.
 *
 * An entry stays in memory while anything holds it, then for [PlayerDataSettings.unloadAfter] once it is
 * saved. Background work runs in [scope] on [work]; [scope] belongs to this engine, which closes it.
 */
@SculkInternal
public class PlayerSessions<T : Any>(
    private val scope: SculkScope,
    private val settings: PlayerDataSettings,
    private val store: PlayerStore<T>,
    private val default: (UUID) -> T,
    private val onFailure: FailureReporter = scope.failures,
    private val work: CoroutineContext = Dispatchers.IO,
    private val clock: SculkClock = SculkClock.SYSTEM,
) : PlayerData<T> {
    private val entries = ConcurrentHashMap<UUID, Entry<T>>()

    // Player objects, by identity: a player who logs in again gets a new object while the old one may
    // still be leaving, and each object's join and quit come as a pair.
    private val lock = Any()
    private val playing = IdentityHashMap<Any, SculkHandle>()
    private val departed = IdentityHashMap<Any, Unit>()
    private var adopting = 0

    @Volatile private var closed = false

    override val name: String get() = settings.name

    override val isClosed: Boolean get() = closed

    init {
        scope.resources.onClosing { closed = true }
        scope.resources.onClose(::flush)
        scope.launch(work) {
            while (true) {
                delay(settings.autosaveEvery)
                saveChanged(kept = true)?.let(onFailure::report)
            }
        }
        scope.launch(work) {
            while (true) {
                delay(settings.unloadAfter / 2)
                unloadIdle()
            }
        }
    }

    /**
     * Keeps [playerId]'s profile in memory until the returned handle closes, loading it when it is not
     * there yet. Concurrent claims of one player share one load. Fails as the store does, with
     * [SculkFailure.Timeout] past [PlayerDataSettings.loadTimeout], or [SculkFailure.Closed].
     */
    public suspend fun claim(playerId: UUID): SculkResult<SculkHandle> = acquire(playerId)

    private suspend fun acquire(playerId: UUID): SculkResult<Claim> {
        while (true) {
            if (closed) return closedFailure()
            var created: Entry<T>? = null
            val entry = entries.computeIfAbsent(playerId) { id -> Entry<T>(id).also { created = it } }
            created?.let(::startLoad)
            entry.ready.await()?.let { return it }
            var held = false
            entries.computeIfPresent(playerId) { _, current ->
                if (current === entry) {
                    current.holders++
                    held = true
                }
                current
            }
            // Not held: the entry was unloaded between its load and this claim, so load it again.
            if (held) return SculkResult.success(Claim(entry))
        }
    }

    /**
     * [player], [playerId] on the platform, joined: holds their profile until [detach]. False when no
     * profile of theirs is in memory, so the binding must disconnect them. No I/O; any thread.
     */
    public fun attach(player: Any, playerId: UUID): Boolean {
        val claim = hold(playerId) ?: return false
        synchronized(lock) { playing.put(player, claim) }?.close()
        return true
    }

    /** [player] left: releases what [attach] or [adopt] held for them. No I/O; any thread. */
    public fun detach(player: Any) {
        val claim = synchronized(lock) {
            playing.remove(player) ?: run {
                if (adopting > 0) departed[player] = Unit
                null
            }
        }
        claim?.close()
    }

    /**
     * Loads and holds the profile of [player], who was online before this opened, unless [isOnline] says
     * they left meanwhile or [attach] already holds it. Fails as [claim] does.
     */
    public suspend fun adopt(player: Any, playerId: UUID, isOnline: () -> Boolean): SculkResult<Unit> {
        synchronized(lock) { adopting++ }
        try {
            val claim = when (val result = claim(playerId)) {
                is SculkResult.Success -> result.value
                is SculkFailure -> return result
            }
            val kept = synchronized(lock) {
                if (player in playing || player in departed || !isOnline()) {
                    false
                } else {
                    playing[player] = claim
                    true
                }
            }
            if (!kept) claim.close()
            return SculkResult.ok()
        } finally {
            synchronized(lock) { if (--adopting == 0) departed.clear() }
        }
    }

    override fun get(playerId: UUID): T {
        find(playerId)?.let { return it }
        check(!closed) { "'$name' player data is closed." }
        error("No '$name' profile of $playerId is in memory: they are not online. Use load or edit for offline players.")
    }

    override fun find(playerId: UUID): T? {
        if (closed) return null
        return entries[playerId]?.state?.get()?.takeUnless { it.unloaded }?.value
    }

    override fun update(playerId: UUID, transform: (T) -> T): T {
        while (true) {
            val entry = entries[playerId]
            val current = entry?.state?.get()
            if (closed || entry == null || current == null || current.unloaded) {
                // Throws unless a profile was loaded meanwhile, which the next pass changes.
                get(playerId)
                continue
            }
            val next = transform(current.value)
            if (entry.state.compareAndSet(current, Snapshot(next, current.version + 1))) return next
        }
    }

    override suspend fun load(playerId: UUID): SculkResult<T> {
        val claim = when (val result = acquire(playerId)) {
            is SculkResult.Success -> result.value
            is SculkFailure -> return result
        }
        try {
            return SculkResult.success(claim.current().value)
        } finally {
            claim.close()
        }
    }

    override suspend fun edit(playerId: UUID, transform: (T) -> T): SculkResult<T> {
        val claim = when (val result = acquire(playerId)) {
            is SculkResult.Success -> result.value
            is SculkFailure -> return result
        }
        try {
            val entry = claim.entry
            while (true) {
                val before = claim.current()
                val next = transform(before.value)
                if (entry.state.compareAndSet(before, Snapshot(next, before.version + 1))) {
                    return when (val saved = save(entry)) {
                        is SculkResult.Success -> SculkResult.success(next)
                        is SculkFailure -> saved
                    }
                }
            }
        } finally {
            claim.close()
        }
    }

    override suspend fun save(playerId: UUID): SculkResult<Unit> {
        if (closed) return closedFailure()
        return entries[playerId]?.let { save(it) } ?: SculkResult.ok()
    }

    override suspend fun saveAll(): SculkResult<Unit> {
        if (closed) return closedFailure()
        return saveChanged(kept = true) ?: SculkResult.ok()
    }

    override fun close(): Unit = scope.close()

    override fun toString(): String = "PlayerData($name)"

    private inner class Claim(val entry: Entry<T>) : SculkHandle {
        private val released = AtomicBoolean()

        // A held entry is loaded and never unloaded, so its state is present.
        fun current(): Snapshot<T> = checkNotNull(entry.state.get())

        override fun close() {
            if (released.compareAndSet(false, true)) release(entry)
        }
    }

    private fun hold(playerId: UUID): Claim? {
        if (closed) return null
        var held: Entry<T>? = null
        entries.computeIfPresent(playerId) { _, entry ->
            if (entry.state.get()?.unloaded == false) {
                entry.holders++
                held = entry
            }
            entry
        }
        return held?.let(::Claim)
    }

    private fun release(entry: Entry<T>) {
        var last = false
        entries.computeIfPresent(entry.id) { _, current ->
            if (current === entry) {
                current.holders--
                if (current.holders == 0) {
                    current.idleSince = clock.monotonicNanos()
                    last = true
                }
            }
            current
        }
        if (last && entry.isDirty) background { quitSave(entry) }
    }

    private suspend fun quitSave(entry: Entry<T>) {
        val result = save(entry)
        if (result is SculkFailure) onFailure.report(ProfilesNotSaved(name, listOf(entry.id), result, kept = true))
    }

    private fun startLoad(entry: Entry<T>) {
        if (!background { load(entry) }) fail(entry, closedFailure())
    }

    private suspend fun load(entry: Entry<T>) {
        val outcome: SculkResult<Snapshot<T>> = try {
            val loaded = withTimeoutOrNull(settings.loadTimeout) { store.load(entry.id) }
                ?: SculkFailure.Timeout("Loading the '$name' profile of ${entry.id}", settings.loadTimeout)
            when (loaded) {
                is SculkResult.Success -> SculkResult.success(Snapshot(loaded.value ?: default(entry.id), 0))
                is SculkFailure -> loaded
            }
        } catch (cancelled: CancellationException) {
            fail(entry, closedFailure())
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("load the '$name' profile of ${entry.id}", failure)
        }
        when (outcome) {
            is SculkResult.Success -> {
                entry.state.set(outcome.value)
                entry.ready.complete(null)
            }

            is SculkFailure -> fail(entry, outcome)
        }
    }

    private fun fail(entry: Entry<T>, failure: SculkFailure) {
        entries.remove(entry.id, entry)
        entry.ready.complete(failure)
    }

    /** Writes the newest value of [entry] when it changed since its last save; one save at a time per entry. */
    private suspend fun save(entry: Entry<T>): SculkResult<Unit> = entry.saving.withLock {
        val snapshot = entry.state.get()
        if (snapshot == null || snapshot.version <= entry.savedVersion) return SculkResult.ok()
        // No timeout here: a save given up on could still land after a newer one and undo it.
        val result = try {
            store.save(entry.id, snapshot.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("save the '$name' profile of ${entry.id}", failure)
        }
        if (result is SculkResult.Success) entry.savedVersion = snapshot.version
        result
    }

    /** Saves every changed profile in turn; the failure names each one that did not save. */
    private suspend fun saveChanged(kept: Boolean): ProfilesNotSaved? {
        val failed = mutableListOf<UUID>()
        var first: SculkFailure? = null
        for (entry in entries.values.toList()) {
            if (!entry.isDirty) continue
            val result = save(entry)
            if (result is SculkFailure) {
                failed += entry.id
                if (first == null) first = result
            }
        }
        return first?.let { ProfilesNotSaved(name, failed, it, kept) }
    }

    private fun unloadIdle() {
        val now = clock.monotonicNanos()
        val after = settings.unloadAfter.inWholeNanoseconds
        for (id in entries.keys.toList()) {
            entries.computeIfPresent(id) { _, entry ->
                val snapshot = entry.state.get()
                val idle = snapshot != null && entry.holders == 0 && now - entry.idleSince >= after
                if (idle && snapshot.version <= entry.savedVersion &&
                    entry.state.compareAndSet(snapshot, Snapshot(snapshot.value, snapshot.version, unloaded = true))
                ) {
                    null
                } else {
                    entry
                }
            }
        }
    }

    // Runs on the closing thread after this scope's coroutines were cancelled, so the last saves run on a
    // pool of their own; it waits only while something changed, and at most closeTimeout.
    private fun flush() {
        closed = true
        synchronized(lock) { playing.clear() }
        if (entries.values.any { it.isDirty }) {
            val saving = CoroutineScope(Dispatchers.IO).async { saveChanged(kept = false) }
            val failure = try {
                saving.asCompletableFuture().get(settings.closeTimeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                saving.cancel()
                ProfilesNotSaved(
                    name,
                    entries.values.filter { it.isDirty }.map { it.id },
                    SculkFailure.Timeout("Saving '$name' profiles while closing", settings.closeTimeout),
                    kept = false,
                )
            } catch (interrupted: InterruptedException) {
                saving.cancel()
                Thread.currentThread().interrupt()
                ProfilesNotSaved(
                    name,
                    entries.values.filter { it.isDirty }.map { it.id },
                    SculkFailure.OperationFailed("save '$name' profiles while closing", interrupted),
                    kept = false,
                )
            }
            failure?.let(onFailure::report)
        }
        entries.clear()
    }

    /** Starts [block] in this engine's scope; false when the scope is closed and nothing started. */
    private fun background(block: suspend () -> Unit): Boolean {
        if (closed) return false
        return try {
            scope.launch(work) { block() }
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun closedFailure(): SculkFailure = SculkFailure.Closed("'$name' player data")
}
