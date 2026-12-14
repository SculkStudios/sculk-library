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
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.map
import studio.sculk.time.SculkClock
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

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

    /** The lease generation this server took for it, in network mode; 0 before it took one. */
    @Volatile var generation = 0L

    /** Set once another server took the profile over: nothing of this copy is saved again. */
    @Volatile var lost: SculkFailure? = null

    /** The profile as the store last held it, which a counting store's save measures counter changes from. */
    @Volatile var base: T? = null

    val isDirty: Boolean get() = state.get()?.let { it.version > savedVersion } ?: false

    val needsSave: Boolean get() = isDirty && lost == null
}

/**
 * The engine behind every [PlayerData]: profiles in memory, held by claims, saved one save at a time per
 * player. A platform binding drives it: [claim] in a login preload, [attach] at join and [detach] at
 * quit, keyed by the platform's player object, and [adopt] for players already online when it opens.
 *
 * An entry stays in memory while anything holds it, then for [PlayerDataSettings.unloadAfter] once it is
 * saved. With [leases] (network mode) an entry is loaded only once its lease is taken, every save is
 * fenced by that lease, and an entry nobody holds is saved, unloaded and its lease let go at once.
 * Background work runs in [scope] on [work]; [scope] belongs to this engine, which closes it.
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
    /** The leases of network mode, required exactly when [PlayerDataSettings.handoff] is set. */
    private val leases: PlayerLeases? = null,
    /** The longest wait between two checks of a lease another server holds. */
    private val poll: Duration = 1.seconds,
) : PlayerData<T> {
    private val entries = ConcurrentHashMap<UUID, Entry<T>>()

    // Player objects, by identity: a player who logs in again gets a new object while the old one may
    // still be leaving, and each object's join and quit come as a pair.
    private val lock = Any()
    private val playing = IdentityHashMap<Any, SculkHandle>()
    private val departed = IdentityHashMap<Any, Unit>()
    private var adopting = 0

    // A store counts the profiles it stores, so one given as a PlayerStore<T> is a CountingStore<T>.
    @Suppress("UNCHECKED_CAST")
    private val counting: CountingStore<T>? = (store as? CountingStore<T>)?.takeIf { it.counters.isNotEmpty() }

    // Logins waiting for another server to let go of a profile, woken by its network message.
    private val released = ConcurrentHashMap<UUID, CompletableDeferred<Unit>>()

    @Volatile private var closed = false

    override val name: String get() = settings.name

    override val isClosed: Boolean get() = closed

    init {
        require((settings.handoff == null) == (leases == null)) {
            if (leases == null) {
                "'${settings.name}' asks for network handoff, which needs a platform binding's PlayerData.open; " +
                    "FakePlayerData does not model it, so test handoff against SQLite."
            } else {
                "Leases were given to '${settings.name}', whose settings have no handoff."
            }
        }
        scope.resources.onClosing { closed = true }
        scope.resources.onClose(::flush)
        scope.launch(work) {
            while (true) {
                delay(settings.autosaveEvery)
                saveChanged(kept = true)?.let(onFailure::report)
            }
        }
        if (leases == null) {
            scope.launch(work) {
                while (true) {
                    delay(settings.unloadAfter / 2)
                    unloadIdle()
                }
            }
        } else {
            scope.launch(work) { keepLeases(leases) }
            leases.network?.let { network ->
                scope.resources.own(
                    network.listen(leases.releasedType, ExecutionContext.Async) { _, message ->
                        val id = try {
                            UUID.fromString(message.player)
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                        id?.let { released.remove(it)?.complete(Unit) }
                    },
                )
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

    override suspend fun increment(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Unit> {
        val counting = counting
        require(counting != null && counting.counters.any { it === counter }) {
            "$counter is not a counter of the '$name' store; give it to PlayerStore.rows with the database."
        }
        if (closed) return closedFailure()
        val entry = entries[playerId]?.takeIf { it.state.get()?.unloaded == false }
            ?: return addStored(counting, playerId, counter, by, default(playerId))
        // Under the save lock, so the store's row, the base a save measures from and the live copy move together.
        return entry.saving.withLock {
            val base = entry.base ?: default(playerId)
            addStored(counting, playerId, counter, by, base).also { added ->
                if (added is SculkResult.Success) {
                    entry.base = counter.add(base, by)
                    adjust(entry) { counter.add(it, by) }
                }
            }
        }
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
        if (!last) return
        if (leases != null) {
            background {
                if (entry.needsSave) quitSave(entry)
                handOff(entry)
            }
        } else if (entry.isDirty) {
            background { quitSave(entry) }
        }
    }

    private suspend fun quitSave(entry: Entry<T>) {
        val result = save(entry)
        if (result is SculkFailure) {
            onFailure.report(ProfilesNotSaved(name, listOf(entry.id), result, kept = result !is ProfileOwnedElsewhere))
        }
    }

    private fun startLoad(entry: Entry<T>) {
        if (!background { load(entry) }) fail(entry, closedFailure())
    }

    private suspend fun load(entry: Entry<T>) {
        val started = clock.monotonicNanos()
        val outcome: SculkResult<Snapshot<T>> = try {
            leases?.let { takeLease(it, entry, started) } ?: run {
                val left = settings.loadTimeout - (clock.monotonicNanos() - started).nanoseconds
                val loaded = if (left.isPositive()) withTimeoutOrNull(left) { store.load(entry.id) } else null
                when (loaded) {
                    null -> SculkFailure.Timeout("Loading the '$name' profile of ${entry.id}", settings.loadTimeout)
                    is SculkResult.Success -> SculkResult.success(Snapshot(loaded.value ?: default(entry.id), 0))
                    is SculkFailure -> loaded
                }
            }
        } catch (cancelled: CancellationException) {
            fail(entry, closedFailure())
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("load the '$name' profile of ${entry.id}", failure)
        }
        when (outcome) {
            is SculkResult.Success -> {
                entry.base = outcome.value.value
                entry.state.set(outcome.value)
                entry.ready.complete(null)
            }

            is SculkFailure -> {
                fail(entry, outcome)
                // Taken, then the read failed: let go at once rather than make the next server wait out the lease.
                if (leases != null && entry.generation != 0L) background { leases.release(entry.id, entry.generation) }
            }
        }
    }

    /**
     * Takes the lease of [entry], waiting while another server holds it, until [PlayerDataSettings.loadTimeout]
     * from [started]. Null once taken; the failure otherwise. Each attempt runs to its end, so a lease is
     * never taken by an attempt this gave up on.
     */
    private suspend fun takeLease(leases: PlayerLeases, entry: Entry<T>, started: Long): SculkFailure? {
        var wait = FIRST_WAIT
        try {
            while (true) {
                val take = when (val result = leases.take(entry.id)) {
                    is SculkResult.Success -> result.value
                    is SculkFailure -> return result
                }
                when (take) {
                    is Take.Taken -> {
                        entry.generation = take.generation
                        return null
                    }

                    is Take.Held -> {
                        val left = settings.loadTimeout - (clock.monotonicNanos() - started).nanoseconds
                        if (!left.isPositive()) {
                            return SculkFailure.Timeout(
                                "Waiting for server '${take.owner}' to hand over the '$name' profile of ${entry.id}",
                                settings.loadTimeout,
                                "That server holds it while the player is on it and until its last save of them ends; a server " +
                                    "that stopped lets go within ${leases.lease}.",
                            )
                        }
                        awaitRelease(leases, entry.id, minOf(wait, left))
                        wait = minOf(wait * 2, poll)
                    }
                }
            }
        } finally {
            released.remove(entry.id)
        }
    }

    private suspend fun awaitRelease(leases: PlayerLeases, playerId: UUID, limit: Duration) {
        if (leases.network == null) {
            delay(limit)
        } else {
            val signal = released.computeIfAbsent(playerId) { CompletableDeferred() }
            withTimeoutOrNull(limit) { signal.await() }
        }
    }

    private fun fail(entry: Entry<T>, failure: SculkFailure) {
        entries.remove(entry.id, entry)
        entry.ready.complete(failure)
    }

    /** Writes the newest value of [entry] when it changed since its last save; one save at a time per entry. */
    private suspend fun save(entry: Entry<T>): SculkResult<Unit> = entry.saving.withLock {
        entry.lost?.let { return it }
        val snapshot = entry.state.get()
        if (snapshot == null || snapshot.version <= entry.savedVersion) return SculkResult.ok()
        // No timeout here: a save given up on could still land after a newer one and undo it.
        val result = try {
            write(entry, snapshot.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("save the '$name' profile of ${entry.id}", failure)
        }
        when (result) {
            is SculkResult.Success -> {
                entry.savedVersion = snapshot.version
                result.value?.let { stored -> takeIn(entry, snapshot.value, stored) }
                SculkResult.ok()
            }

            is ProfileOwnedElsewhere -> {
                entry.lost = result
                result
            }

            is SculkFailure -> result
        }
    }

    /** Stores [value]: with counters as changes from the entry's base, and in network mode only while its lease holds. */
    private suspend fun write(entry: Entry<T>, value: T): SculkResult<T?> {
        val counting = counting
        val base = entry.base
        val write: suspend () -> SculkResult<T?> = if (counting != null && base != null) {
            { counting.saveCounted(entry.id, value, base) }
        } else {
            { store.save(entry.id, value).map { null } }
        }
        return leases?.fenced(name, entry.id, entry.generation, write) ?: write()
    }

    /** After [saved] was stored as [stored], moves the base and adds to the live copy what other writers added to its counters. */
    private fun takeIn(entry: Entry<T>, saved: T, stored: T) {
        entry.base = stored
        val counters = counting?.counters ?: return
        val added = counters.map { it to it.get(stored) - it.get(saved) }.filter { it.second != 0L }
        if (added.isNotEmpty()) adjust(entry) { value -> added.fold(value) { changed, (counter, delta) -> counter.add(changed, delta) } }
    }

    /** Changes the live copy of [entry] to match a change the store already has, so it stays as saved as it was. */
    private fun adjust(entry: Entry<T>, change: (T) -> T) {
        while (true) {
            val current = entry.state.get() ?: return
            if (current.unloaded) return
            if (entry.state.compareAndSet(current, Snapshot(change(current.value), current.version))) return
        }
    }

    private suspend fun addStored(
        counting: CountingStore<T>,
        playerId: UUID,
        counter: PlayerCounter<T>,
        by: Long,
        from: T,
    ): SculkResult<Unit> {
        repeat(ATTEMPTS) {
            when (val added = counting.add(playerId, counter, by)) {
                is SculkResult.Success -> if (added.value) return SculkResult.ok()
                is SculkFailure -> return added
            }
            when (val created = counting.create(playerId, counter.add(from, by))) {
                is SculkResult.Success -> if (created.value) return SculkResult.ok()
                is SculkFailure -> return created
            }
        }
        return SculkFailure.OperationFailed(
            "add to ${counter.column} of the '$name' profile of $playerId",
            IllegalStateException("its row kept appearing and disappearing"),
        )
    }

    /** Saves every changed profile in turn; the failure names each one that did not save. Lost profiles are reported apart. */
    private suspend fun saveChanged(kept: Boolean): ProfilesNotSaved? {
        val failed = mutableListOf<UUID>()
        var first: SculkFailure? = null
        val lost = mutableListOf<UUID>()
        var lostReason: SculkFailure? = null
        for (entry in entries.values.toList()) {
            if (!entry.needsSave) continue
            when (val result = save(entry)) {
                is SculkResult.Success -> Unit

                is ProfileOwnedElsewhere -> {
                    lost += entry.id
                    if (lostReason == null) lostReason = result
                }

                is SculkFailure -> {
                    failed += entry.id
                    if (first == null) first = result
                }
            }
        }
        lostReason?.let { onFailure.report(ProfilesNotSaved(name, lost, it, kept = false)) }
        return first?.let { ProfilesNotSaved(name, failed, it, kept) }
    }

    private fun unloadIdle() {
        val now = clock.monotonicNanos()
        val after = settings.unloadAfter.inWholeNanoseconds
        for (entry in entries.values.toList()) {
            unload(entry) { it.holders == 0 && now - it.idleSince >= after && !it.isDirty }
        }
    }

    /** Takes [entry] out of memory when it is still the entry of its player and [idle] holds; true when it did. */
    private fun unload(entry: Entry<T>, idle: (Entry<T>) -> Boolean): Boolean {
        var unloaded = false
        entries.computeIfPresent(entry.id) { _, current ->
            val snapshot = current.state.get()
            if (current === entry && snapshot != null && !snapshot.unloaded && idle(current) &&
                current.state.compareAndSet(snapshot, Snapshot(snapshot.value, snapshot.version, unloaded = true))
            ) {
                unloaded = true
                null
            } else {
                current
            }
        }
        return unloaded
    }

    /** Network mode: unloads [entry] if nobody holds it and nothing is left to save, then lets go of its lease. */
    private suspend fun handOff(entry: Entry<T>) {
        val leases = leases ?: return
        // Under the save lock, so no save of this copy can still be running once another server may take it.
        val unloaded = entry.saving.withLock { unload(entry) { it.holders == 0 && !it.needsSave } }
        if (!unloaded) return
        val released = leases.release(entry.id, entry.generation)
        if (released is SculkFailure) {
            onFailure.report(released)
            return
        }
        leases.network?.broadcast(leases.releasedType, Released(entry.id.toString()))
    }

    /** Network mode: renews the leases of profiles in memory, and saves and hands over those nobody holds. */
    private suspend fun keepLeases(leases: PlayerLeases) {
        var failing = false
        while (true) {
            delay(leases.lease / RENEWALS_PER_LEASE)
            val held = entries.values.filter { it.generation != 0L && it.lost == null }.map { it.id }
            if (held.isNotEmpty()) {
                val renewed = leases.renew(held)
                // Once per outage: every save reports its own failure meanwhile.
                if (renewed is SculkFailure && !failing) onFailure.report(renewed)
                failing = renewed is SculkFailure
            }
            for (entry in entries.values.toList()) {
                if (entry.holders != 0 || entry.state.get() == null) continue
                // A quit save that failed is tried again here, quietly; the autosave reports failures.
                if (entry.needsSave) save(entry)
                handOff(entry)
            }
        }
    }

    // Runs on the closing thread after this scope's coroutines were cancelled, so the last saves run on a
    // pool of their own; it waits only while something changed or a lease is held, and at most closeTimeout.
    private fun flush() {
        closed = true
        synchronized(lock) { playing.clear() }
        val leased = leases?.let { entries.values.filter { entry -> entry.generation != 0L }.map { it.id } }.orEmpty()
        if (entries.values.any { it.needsSave } || leased.isNotEmpty()) {
            val saving = CoroutineScope(Dispatchers.IO).async {
                val failure = saveChanged(kept = false)
                leases?.releaseAll(leased)?.let { if (it is SculkFailure) onFailure.report(it) }
                failure
            }
            val failure = try {
                saving.asCompletableFuture().get(settings.closeTimeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                saving.cancel()
                ProfilesNotSaved(
                    name,
                    entries.values.filter { it.needsSave }.map { it.id },
                    SculkFailure.Timeout("Saving '$name' profiles while closing", settings.closeTimeout),
                    kept = false,
                )
            } catch (interrupted: InterruptedException) {
                saving.cancel()
                Thread.currentThread().interrupt()
                ProfilesNotSaved(
                    name,
                    entries.values.filter { it.needsSave }.map { it.id },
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

    private companion object {
        val FIRST_WAIT = 50.milliseconds
        const val RENEWALS_PER_LEASE = 3
        const val ATTEMPTS = 3
    }
}
