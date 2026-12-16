package studio.sculk.playerdata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** One player's profile as last changed; [version] counts changes, and an [unloaded] snapshot takes no more of them. */
internal class Snapshot<T : Any>(val value: T, val version: Long, val unloaded: Boolean = false)

/** One player's profile in memory. [holders], [idleSince] and [joins] change only inside the map's `compute` for [id]. */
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

    /** Completes once its load found the lease held by another server and began waiting for it. */
    val handingOver = CompletableDeferred<Unit>()

    /**
     * When a wait for another server's lease gives up, by [SculkClock.monotonicNanos]: [Long.MAX_VALUE]
     * while a login holds it and its player has not joined, since that server lets go only once they did.
     */
    @Volatile var deadline = Long.MAX_VALUE

    /** When the wait of each player who joined before their profile arrived gives up; changes only inside the map's `compute`. */
    val joins = ArrayList<Long>()

    /** Sets [deadline] to the earliest of [joins], which a login still before its join never extends. */
    fun followJoins() {
        deadline = joins.firstOrNull() ?: Long.MAX_VALUE
    }

    /** Set inside the map's `compute` once nothing holds an entry still waiting for its lease, so the wait stops. */
    @Volatile var abandoned = false

    /** Set once another server took the profile over: nothing of this copy is saved again. */
    @Volatile var lost: SculkFailure? = null

    /**
     * Set once closing has tried to save it for the last time. From then on the profile may have another owner, so
     * nothing of this copy is written again, by whoever still holds it.
     */
    @Volatile var retired = false

    /** The profile as the store last held it, which a counting store's save measures counter changes from. */
    @Volatile var base: T? = null

    val isDirty: Boolean get() = state.get()?.let { it.version > savedVersion } ?: false

    val needsSave: Boolean get() = isDirty && lost == null
}

/**
 * The engine behind every [PlayerData]: profiles in memory, held by claims, saved one save at a time per
 * player. A platform binding drives it: [claimLogin] (or [claim]) in a login preload, [attach] at join
 * and [detach] at quit, keyed by the platform's player object, and [adopt] for players already online
 * when it opens.
 *
 * An entry stays in memory while anything holds it, then for [PlayerDataSettings.unloadAfter] once it is
 * saved. With [leases] (network mode) an entry is loaded only once its lease is taken, every save is
 * fenced by that lease, and an entry nobody holds is saved, unloaded and its lease let go at once. An
 * entry whose lease another server holds may be held before it loaded, by [claimLogin] and [attach].
 * Background work runs in [scope] on [work], and so does every save, whoever asks for it, though not in [scope];
 * [scope] belongs to this engine, which closes it.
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
    /**
     * Runs work for a player object the binding gave [attach] or [adopt] on the thread [PlayerData.onReady]
     * promises for it, and never once that player has left; by default here and now.
     */
    private val deliver: (player: Any, work: () -> Unit) -> Unit = { _, work -> work() },
) : PlayerData<T> {
    private val entries = ConcurrentHashMap<UUID, Entry<T>>()

    /** One player object's session, from [attach] or [adopt] to [detach]; [ready] changes only under [lock]. */
    private class Session(val playerId: UUID, val claim: SculkHandle) {
        var ready = false
    }

    private class ReadyHandler<T : Any>(val action: (UUID, T) -> Unit) {
        @Volatile var active = true
    }

    // Player objects, by identity: a player who logs in again gets a new object while the old one may
    // still be leaving, and each object's join and quit come as a pair.
    private val lock = Any()
    private val playing = IdentityHashMap<Any, Session>()

    // Changed under lock with every session's ready flag, so each handler meets each session exactly once.
    private val readyHandlers = ArrayList<ReadyHandler<T>>()
    private val departed = IdentityHashMap<Any, Unit>()
    private var adopting = 0

    // A store counts the profiles it stores, so one given as a PlayerStore<T> is a CountingStore<T>.
    // Its counters are read once, here: a save that is already stored must not depend on the store's code again.
    @Suppress("UNCHECKED_CAST")
    private val counters: List<PlayerCounter<T>> = (store as? CountingStore<T>)?.counters.orEmpty().toList()

    @Suppress("UNCHECKED_CAST")
    private val counting: CountingStore<T>? = (store as? CountingStore<T>)?.takeIf { counters.isNotEmpty() }

    private val savesAtOnce: Int = savesAtOnce(settings, store)

    // Loads waiting for another server to let go of a profile, woken by its network message or a join here.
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
                saveChanged().notSaved(kept = true)?.let(onFailure::report)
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
            // Apart, so a slow save or handover never keeps the leases of everyone else from being renewed.
            scope.launch(work) { renewLeases(leases) }
            scope.launch(work) { handOffIdle(leases) }
            leases.network?.let { network ->
                scope.resources.own(
                    network.listen(leases.releasedType, ExecutionContext.Async) { _, message ->
                        val id = try {
                            UUID.fromString(message.player)
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                        id?.let(::wake)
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

    /**
     * Claims [playerId]'s profile for a login on a backend server, as [claim] does, except that in network
     * mode it does not wait for a lease another server holds. A proxy disconnects the player from the
     * server they leave only after the login here has finished, so that server lets go only after they
     * joined here; the returned handle then holds the profile while it is still on its way, and [attach]
     * lets the player in to wait for it. Fails as [claim] does.
     */
    public suspend fun claimLogin(playerId: UUID): SculkResult<SculkHandle> {
        if (leases == null) return claim(playerId)
        while (true) {
            if (closed) return closedFailure()
            val entry = entryOf(playerId)
            val loaded = select {
                entry.ready.onAwait { true }
                entry.handingOver.onAwait { false }
            }
            if (loaded) {
                entry.ready.await()?.let { return it }
                if (holdLoaded(entry)) return SculkResult.success(Claim(entry))
            } else if (holdPending(entry, join = null)) {
                return SculkResult.success(Claim(entry))
            }
            // Loaded and unloaded again, or ended, between the load and this claim: claim it again.
        }
    }

    private suspend fun acquire(playerId: UUID): SculkResult<Claim> {
        while (true) {
            if (closed) return closedFailure()
            val entry = entryOf(playerId)
            entry.ready.await()?.let { return it }
            // Not held: the entry was unloaded between its load and this claim, so load it again.
            if (holdLoaded(entry)) return SculkResult.success(Claim(entry))
        }
    }

    /** The entry of [playerId], starting its load when there is none. */
    private fun entryOf(playerId: UUID): Entry<T> {
        var created: Entry<T>? = null
        val entry = entries.computeIfAbsent(playerId) { id -> Entry<T>(id).also { created = it } }
        created?.let(::startLoad)
        return entry
    }

    /** Adds a holder to [entry], which loaded, unless it is no longer its player's entry. */
    private fun holdLoaded(entry: Entry<T>): Boolean {
        var held = false
        entries.computeIfPresent(entry.id) { _, current ->
            if (current === entry) {
                current.holders++
                held = true
            }
            current
        }
        return held
    }

    /**
     * Adds a holder to [entry] while it waits for another server's lease: a player who joined, whose wait
     * gives up at [join], or a login, which waits for its join. False once the entry loaded, failed or left
     * the map, or when it is not waiting for a lease.
     */
    private fun holdPending(entry: Entry<T>, join: Long?): Boolean {
        var held = false
        entries.computeIfPresent(entry.id) { _, current ->
            if (current === entry && current.handingOver.isCompleted && !current.ready.isCompleted) {
                current.holders++
                current.abandoned = false
                if (join != null) current.joins += join
                current.followJoins()
                held = true
            }
            current
        }
        return held
    }

    /**
     * [player], [playerId] on the platform, joined: holds their profile until [detach]. False when no
     * profile of theirs is in memory, so the binding must disconnect them. No I/O; any thread.
     *
     * In network mode a player whose profile is still on its way from the server they left, after
     * [claimLogin], is let in: the wait for it gives up within [PlayerDataSettings.loadTimeout] from now, and
     * when it does, or the load fails, [refused] runs once, on a background thread, if they are still
     * attached, so the binding disconnects them.
     */
    public fun attach(player: Any, playerId: UUID, refused: (SculkFailure) -> Unit = {}): Boolean {
        var loaded = hold(playerId)
        val arriving = if (loaded == null) holdArriving(playerId) else null
        // Neither loaded nor on its way: it may have arrived between the two looks.
        if (loaded == null && arriving == null) loaded = hold(playerId)
        val claim = loaded ?: arriving ?: return false
        val session = Session(playerId, claim)
        synchronized(lock) { playing.put(player, session) }?.claim?.close()
        if (loaded != null) {
            ready(player, session)
            return true
        }
        // The wait runs from the join rather than the login: the server they left lets go only after it.
        wake(playerId)
        background {
            when (val failure = claim.entry.ready.await()) {
                null -> ready(player, session)
                else -> if (synchronized(lock) { playing[player] === session }) refused(failure)
            }
        }
        return true
    }

    private fun holdArriving(playerId: UUID): Claim? {
        if (leases == null || closed) return null
        val entry = entries[playerId] ?: return null
        val join = clock.monotonicNanos() + settings.loadTimeout.inWholeNanoseconds
        return if (holdPending(entry, join)) Claim(entry, join) else null
    }

    /** [session] of [player] has its profile: runs every ready handler for it, unless the player left. */
    private fun ready(player: Any, session: Session) {
        val handlers = synchronized(lock) {
            if (playing[player] !== session) return
            session.ready = true
            readyHandlers.toList()
        }
        if (handlers.isNotEmpty()) deliver(player) { handlers.forEach { runReady(it, player, session) } }
    }

    private fun runReady(handler: ReadyHandler<T>, player: Any, session: Session) {
        if (!handler.active || synchronized(lock) { playing[player] !== session }) return
        val profile = find(session.playerId) ?: return
        try {
            handler.action(session.playerId, profile)
        } catch (failure: Exception) {
            onFailure.report(SculkFailure.OperationFailed("run a '$name' ready handler for ${session.playerId}", failure))
        }
    }

    override fun onReady(scope: SculkScope, handler: (playerId: UUID, profile: T) -> Unit): SculkHandle {
        val registered = ReadyHandler(handler)
        val handle = scope.resources.ownedHandle {
            registered.active = false
            synchronized(lock) { readyHandlers.remove(registered) }
        }
        val waiting = synchronized(lock) {
            if (closed) return handle
            readyHandlers += registered
            playing.entries.filter { it.value.ready }.map { it.key to it.value }
        }
        for ((player, session) in waiting) deliver(player) { runReady(registered, player, session) }
        return handle
    }

    /** [player] left: releases what [attach] or [adopt] held for them. No I/O; any thread. */
    public fun detach(player: Any) {
        val session = synchronized(lock) {
            playing.remove(player) ?: run {
                if (adopting > 0) departed[player] = Unit
                null
            }
        }
        session?.claim?.close()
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
            val session = Session(playerId, claim)
            val kept = synchronized(lock) {
                if (player in playing || player in departed || !isOnline()) {
                    false
                } else {
                    playing[player] = session
                    true
                }
            }
            if (kept) ready(player, session) else claim.close()
            return SculkResult.ok()
        } finally {
            synchronized(lock) { if (--adopting == 0) departed.clear() }
        }
    }

    override fun get(playerId: UUID): T {
        find(playerId)?.let { return it }
        check(!closed) { "'$name' player data is closed." }
        check(entries[playerId]?.let { it.handingOver.isCompleted && it.state.get() == null } != true) {
            "The '$name' profile of $playerId is still held by another server, such as the one they just left: find " +
                "returns null and load waits for it until it arrives."
        }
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
        refusedInTransaction("edit the '$name' profile of $playerId")?.let { return it }
        val claim = when (val result = acquire(playerId)) {
            is SculkResult.Success -> result.value
            is SculkFailure -> return result
        }
        try {
            val entry = claim.entry
            while (true) {
                val before = claim.current()
                if (before.unloaded) return closedFailure()
                val next = transform(before.value)
                if (entry.state.compareAndSet(before, Snapshot(next, before.version + 1))) {
                    return when (val saved = apart { save(entry) }) {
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
        refusedInTransaction("save the '$name' profile of $playerId")?.let { return it }
        return entries[playerId]?.let { entry -> apart { save(entry) } } ?: SculkResult.ok()
    }

    override suspend fun saveAll(): SculkResult<Unit> {
        if (closed) return closedFailure()
        refusedInTransaction("save the '$name' profiles")?.let { return it }
        val unsaved = apart { saveChanged() }
        val reason = unsaved.reason ?: unsaved.lostReason ?: return SculkResult.ok()
        return ProfilesNotSaved(name, unsaved.failed + unsaved.lost, reason, kept = unsaved.lost.isEmpty(), lost = unsaved.lost)
    }

    // The copy in memory would count as saved while the caller's transaction can still roll the save back.
    private suspend fun refusedInTransaction(operation: String): SculkFailure? = (store as? SqlBacked)?.refuseInTransaction {
        SculkFailure.OperationFailed(
            operation,
            IllegalStateException("it was called inside a transaction on the profiles' database, which may still roll back"),
            "Call it after Database.transaction has returned.",
        )
    }

    override suspend fun increment(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Unit> {
        val counting = counting
        require(counting != null && counters.any { it === counter }) {
            "$counter is not a counter of the '$name' store; give it to PlayerStore.rows with the database."
        }
        if (closed) return closedFailure()
        refusedInTransaction("add to ${counter.column} of the '$name' profile of $playerId")?.let { return it }
        val entry = entries[playerId]?.takeIf { it.state.get()?.unloaded == false }
            ?: return addStored(counting, playerId, counter, by, default(playerId))
        // Under the save lock, so the store's row, the base a save measures from and the live copy move together.
        return apart {
            entry.saving.withLock {
                val base = entry.base ?: default(playerId)
                addStored(counting, playerId, counter, by, base).also { added ->
                    if (added is SculkResult.Success) matchStore(entry, { counter.add(base, by) }) { adjust(entry) { counter.add(it, by) } }
                }
            }
        }
    }

    /**
     * Runs [block], which takes save locks, on [work] rather than on the caller's dispatcher: closing may block the thread
     * a caller resumes on, and would wait in vain for a lock that is let go only there.
     */
    private suspend fun <R> apart(block: suspend () -> R): R = withContext(work) { block() }

    override fun close(): Unit = scope.close()

    override fun toString(): String = "PlayerData($name)"

    /** Holds [entry] until closed; [join] is when the wait of a player who joined before it arrived gives up. */
    private inner class Claim(val entry: Entry<T>, private val join: Long? = null) : SculkHandle {
        private val released = AtomicBoolean()

        // A held entry is loaded, so its state is present, and only closing unloads it.
        fun current(): Snapshot<T> = checkNotNull(entry.state.get())

        override fun close() {
            if (released.compareAndSet(false, true)) release(entry, join)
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
        return held?.let { Claim(it) }
    }

    private fun release(entry: Entry<T>, join: Long?) {
        var last = false
        var waiting = false
        entries.computeIfPresent(entry.id) { _, current ->
            if (current === entry) {
                current.holders--
                if (join != null) {
                    current.joins.remove(join)
                    current.followJoins()
                }
                if (current.holders == 0) {
                    current.idleSince = clock.monotonicNanos()
                    last = true
                    if (current.state.get() == null) {
                        current.abandoned = true
                        waiting = true
                    }
                }
            }
            current
        }
        if (!last) return
        if (waiting) {
            wake(entry.id)
            return
        }
        if (leases != null || entry.isDirty) background { letGo(entry) }
    }

    /**
     * Saves [entry], which nobody holds any more, and hands it over. A quit handler that suspended first may change it
     * while the save runs, so it is saved again until no change is left, it is held again or a save fails; after
     * [LAST_SAVES] the periodic saves take over, so code that never stops changing it cannot keep this running.
     */
    private suspend fun letGo(entry: Entry<T>) {
        repeat(LAST_SAVES) {
            val saved = !entry.needsSave || quitSave(entry)
            handOff(entry)
            if (!saved || entry.holders != 0 || !entry.needsSave) return
        }
    }

    private suspend fun quitSave(entry: Entry<T>): Boolean {
        val result = save(entry)
        if (result is SculkFailure) {
            onFailure.report(ProfilesNotSaved(name, listOf(entry.id), result, kept = result !is ProfileOwnedElsewhere))
        }
        return result is SculkResult.Success
    }

    private fun startLoad(entry: Entry<T>) {
        entry.deadline = clock.monotonicNanos() + settings.loadTimeout.inWholeNanoseconds
        val loading = background { load(entry) } ?: return fail(entry, closedFailure())
        // A job cancelled before it began never runs, and an Error ends it: whoever waits for the profile hears of either.
        loading.invokeOnCompletion { cause ->
            if (entry.ready.isCompleted) return@invokeOnCompletion
            val closing = cause == null || cause is CancellationException
            fail(entry, if (closing) closedFailure() else SculkFailure.OperationFailed("load the '$name' profile of ${entry.id}", cause))
        }
    }

    private suspend fun load(entry: Entry<T>) {
        val outcome: SculkResult<Snapshot<T>> = try {
            leases?.let { takeLease(it, entry) } ?: run {
                // A login that waited for the lease before its join has not used up the time to read.
                val left = minOf(timeLeft(entry), settings.loadTimeout)
                val loaded = if (left.isPositive()) withTimeoutOrNull(left) { store.load(entry.id) } else null
                when (loaded) {
                    null -> SculkFailure.Timeout("Loading the '$name' profile of ${entry.id}", settings.loadTimeout)
                    is SculkResult.Success -> SculkResult.success(Snapshot(loaded.value ?: default(entry.id), 0))
                    is SculkFailure -> loaded
                }
            }
        } catch (cancelled: CancellationException) {
            fail(entry, closedFailure(), closing = true)
            throw cancelled
        } catch (failure: Exception) {
            SculkFailure.OperationFailed("load the '$name' profile of ${entry.id}", failure)
        }
        when (outcome) {
            is SculkResult.Success -> {
                entry.base = outcome.value.value
                entry.state.set(outcome.value)
                // Closing seals what is loaded by then. Whichever comes second, this or that, finds the other done, so no
                // copy is handed out that can still be changed once closing has begun its last saves.
                if (closed) seal(entry)
                entry.ready.complete(null)
                // The login that waited for it left meanwhile: let go now rather than at the next renewal.
                if (leases != null && entry.abandoned) background { handOff(entry) }
            }

            is SculkFailure -> {
                fail(entry, outcome)
                // Taken, then the read failed: let go at once rather than make the next server wait out the lease.
                if (leases != null && entry.generation != 0L) background { leases.release(entry.id, entry.generation) }
            }
        }
    }

    /**
     * Takes the lease of [entry], waiting while another server holds it, until its [Entry.deadline] or
     * until nothing holds it while it waits. Null once taken; the failure otherwise. Each attempt runs to
     * its end, so a lease is never taken by an attempt this gave up on.
     */
    private suspend fun takeLease(leases: PlayerLeases, entry: Entry<T>): SculkFailure? {
        var wait = FIRST_WAIT
        try {
            while (true) {
                // Registered before the attempt, so a release or a join that lands during it is not missed.
                val signal = released.computeIfAbsent(entry.id) { CompletableDeferred() }
                // To its end also when closing cancels this: a lease taken without its generation would stay until it expires.
                val take = when (val result = withContext(NonCancellable) { leases.take(entry.id) }) {
                    is SculkResult.Success -> result.value
                    is SculkFailure -> return result
                }
                when (take) {
                    is Take.Taken -> {
                        entry.generation = take.generation
                        return null
                    }

                    is Take.Held -> {
                        entry.handingOver.complete(Unit)
                        if (entry.abandoned) return SculkFailure.Closed("The login waiting for the '$name' profile of ${entry.id}", null)
                        val left = timeLeft(entry)
                        if (!left.isPositive()) {
                            return SculkFailure.Timeout(
                                "Waiting for server '${take.owner}' to hand over the '$name' profile of ${entry.id}",
                                settings.loadTimeout,
                                "That server holds it while the player is on it and until its last save of them ends; a server " +
                                    "that stopped lets go within ${leases.lease}.",
                            )
                        }
                        val woken = withTimeoutOrNull(minOf(wait, left)) { signal.await() } != null
                        if (woken) released.remove(entry.id, signal)
                        // After a release, or a join here, the lease is likely free soon: check often again.
                        wait = if (woken) FIRST_WAIT else minOf(wait * 2, poll)
                    }
                }
            }
        } finally {
            released.remove(entry.id)
        }
    }

    private fun timeLeft(entry: Entry<T>): Duration {
        val deadline = entry.deadline
        // Monotonic time may be negative, so the open deadline is never subtracted from.
        return if (deadline == Long.MAX_VALUE) Duration.INFINITE else (deadline - clock.monotonicNanos()).nanoseconds
    }

    /** Wakes the load of [playerId] waiting for a lease, if one is, to check it at once. */
    private fun wake(playerId: UUID) {
        released.remove(playerId)?.complete(Unit)
    }

    /** Ends the load of [entry] with [failure]. While [closing], one with a lease stays in memory, where [flush] finds the lease. */
    private fun fail(entry: Entry<T>, failure: SculkFailure, closing: Boolean = closed) {
        if (!closing || entry.generation == 0L) entries.remove(entry.id, entry)
        entry.ready.complete(failure)
    }

    /**
     * Writes the newest value of [entry] when it changed since its last save; one save at a time per entry. After the
     * [last] one, whatever came of it, the entry is retired before the next can have the lock.
     */
    private suspend fun save(entry: Entry<T>, last: Boolean = false): SculkResult<Unit> = entry.saving.withLock {
        try {
            saveLocked(entry)
        } finally {
            if (last) entry.retired = true
        }
    }

    private suspend fun saveLocked(entry: Entry<T>): SculkResult<Unit> {
        entry.lost?.let { return it }
        val snapshot = entry.state.get()
        if (snapshot == null || snapshot.version <= entry.savedVersion) return SculkResult.ok()
        if (entry.retired) return closedFailure()
        return when (val result = answer(entry, snapshot.value)) {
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

    /**
     * Has the store write [value] and returns its answer, or why it gave none. An answer counts whatever was cancelled
     * by then: a counter written and not recorded as written would be added again by the next save.
     */
    private suspend fun answer(entry: Entry<T>, value: T): SculkResult<T?> {
        var answer: SculkResult<T?>? = null
        // No timeout here: a save given up on could still land after a newer one and undo it.
        val failure = try {
            // In a job of its own, so a store that cancels the job it runs in ends this save and not the round it is part of.
            coroutineScope { answer = write(entry, value) }
            null
        } catch (fatal: VirtualMachineError) {
            throw fatal
        } catch (failure: Throwable) {
            // An Error too, such as a class missing from a jar replaced while the server ran: thrown on, it would
            // stop the other players' saves and keep the leases.
            failure
        }
        answer?.let { return it }
        // Cancelled by this save's caller, or by the store, such as with a timeout of its own: then that save failed.
        if (failure is CancellationException) currentCoroutineContext().ensureActive()
        return SculkFailure.OperationFailed("save the '$name' profile of ${entry.id}", checkNotNull(failure))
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
        // What was saved is the base until the copy has the rest too: the next save then writes only newer changes.
        entry.base = saved
        matchStore(entry, { stored }) {
            val added = counters.map { it to it.get(stored) - it.get(saved) }.filter { it.second != 0L }
            adjust(entry) { value -> added.fold(value) { changed, (counter, delta) -> counter.add(changed, delta) } }
        }
    }

    /**
     * Moves the base of [entry] to what [base] gives once [change] brought the live copy there, for a change the store already has.
     * The plugin's counters run in it, so a failure is reported and is no failed write: base and copy then stay as they
     * were together, and the next save takes in what they miss.
     */
    private fun matchStore(entry: Entry<T>, base: () -> T, change: () -> Unit) {
        try {
            val moved = base()
            change()
            entry.base = moved
        } catch (fatal: VirtualMachineError) {
            throw fatal
        } catch (failure: Throwable) {
            onFailure.report(
                SculkFailure.OperationFailed("bring the counters of the '$name' profile of ${entry.id} up to date with the store", failure),
            )
        }
    }

    /**
     * Changes the live copy of [entry] to match a change the store already has, so it stays as saved as it was. Also
     * after [seal], since the last save measures the counters of that copy from the same base.
     */
    private fun adjust(entry: Entry<T>, change: (T) -> T) {
        while (true) {
            val current = entry.state.get() ?: return
            if (entry.state.compareAndSet(current, Snapshot(change(current.value), current.version, current.unloaded))) return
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

    /** The changed profiles a round of saves left unsaved: those whose save [failed], and those another server took over. */
    private class Unsaved(val failed: List<UUID>, val reason: SculkFailure?, val lost: List<UUID>, val lostReason: SculkFailure?)

    private fun Unsaved.notSaved(kept: Boolean): ProfilesNotSaved? = reason?.let { ProfilesNotSaved(name, failed, it, kept) }

    // Not by toList, which reads the size first and then fails when the only entry leaves before it is read.
    private fun inMemory(): List<Entry<T>> = ArrayList(entries.values)

    /** What saving [id] gave, and whether its profile was [known] to be lost before. */
    private class Outcome(val id: UUID, val known: Boolean, val result: SculkResult<Unit>)

    /**
     * Saves every changed profile, [savesAtOnce] players at a time, and returns once none of those saves runs any
     * more. Reports a profile as lost once, the first time a save finds it taken over. With [last], none is saved after it.
     */
    private suspend fun saveChanged(last: Boolean = false): Unsaved {
        val round = inMemory()
        // By position rather than by who finished first, so the same failures are always named in the same order.
        val outcomes = arrayOfNulls<Outcome>(round.size)
        val next = AtomicInteger()
        coroutineScope {
            repeat(minOf(savesAtOnce, round.size)) {
                launch {
                    while (true) {
                        val index = next.getAndIncrement()
                        val entry = round.getOrNull(index) ?: break
                        if (entry.isDirty) outcomes[index] = Outcome(entry.id, entry.lost != null, save(entry, last))
                    }
                }
            }
        }
        val failed = mutableListOf<UUID>()
        var first: SculkFailure? = null
        val lost = mutableListOf<UUID>()
        var lostReason: SculkFailure? = null
        val found = mutableListOf<UUID>()
        for (outcome in outcomes.filterNotNull()) {
            when (val result = outcome.result) {
                is SculkResult.Success -> Unit

                is ProfileOwnedElsewhere -> {
                    lost += outcome.id
                    if (!outcome.known) found += outcome.id
                    if (lostReason == null) lostReason = result
                }

                is SculkFailure -> {
                    failed += outcome.id
                    if (first == null) first = result
                }
            }
        }
        if (found.isNotEmpty()) lostReason?.let { onFailure.report(ProfilesNotSaved(name, found, it, kept = false)) }
        return Unsaved(failed, first, lost, lostReason)
    }

    private fun unloadIdle() {
        val now = clock.monotonicNanos()
        val after = settings.unloadAfter.inWholeNanoseconds
        for (entry in inMemory()) {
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
        // Only a hint, as the next server also checks by itself, so nothing waits for it and it is given up on soon.
        leases.network?.let { network ->
            background { withTimeoutOrNull(HINT_TIMEOUT) { network.broadcast(leases.releasedType, Released(entry.id.toString())) } }
        }
    }

    /** Network mode: renews the leases of the profiles in memory. */
    private suspend fun renewLeases(leases: PlayerLeases) {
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
        }
    }

    /** Network mode: saves and hands over the profiles nobody holds any more that their quit did not. */
    private suspend fun handOffIdle(leases: PlayerLeases) {
        while (true) {
            delay(leases.lease / RENEWALS_PER_LEASE)
            for (entry in inMemory()) {
                if (entry.holders != 0 || entry.state.get() == null) continue
                // A quit save that failed is tried again here, quietly; the autosave reports failures.
                if (entry.needsSave) save(entry)
                handOff(entry)
            }
        }
    }

    /**
     * Ends the changes to [entry]: one that was made before this is in the copy the last save writes, and one still
     * being computed finds the copy unloaded and is refused, so no change is accepted and then not saved.
     */
    private fun seal(entry: Entry<T>) {
        while (true) {
            val current = entry.state.get() ?: return
            if (current.unloaded || entry.state.compareAndSet(current, Snapshot(current.value, current.version, unloaded = true))) return
        }
    }

    // Runs on the closing thread after this scope's coroutines were cancelled, so the last saves run on a
    // pool of their own; it waits only while something changed or a lease is held, and at most closeTimeout.
    private fun flush() {
        closed = true
        // Only after closed is set, by which a load that ends too late for this seals its copy itself.
        entries.values.forEach(::seal)
        synchronized(lock) {
            playing.clear()
            readyHandlers.clear()
        }
        val arriving = if (leases == null) emptyList() else entries.values.filter { !it.ready.isCompleted }
        if (arriving.isNotEmpty() || entries.values.any { it.needsSave || it.generation != 0L }) {
            val saving = CoroutineScope(Dispatchers.IO).async {
                val failure = saveChanged(last = true).notSaved(kept = false)
                if (leases != null) {
                    // A load that closing cancelled may have been taking its lease.
                    arriving.forEach { it.ready.await() }
                    val released = leases.releaseAll(entries.values.filter { it.generation != 0L }.map { it.id })
                    if (released is SculkFailure) onFailure.report(released)
                }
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
        // Also those that closeTimeout left no attempt for.
        entries.values.forEach { it.retired = true }
        entries.clear()
    }

    /** Starts [block] in this engine's scope; null when the scope is closed and nothing started. */
    private fun background(block: suspend () -> Unit): Job? {
        if (closed) return null
        return try {
            scope.launch(work) { block() }
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun closedFailure(): SculkFailure = SculkFailure.Closed("'$name' player data")

    private companion object {
        val FIRST_WAIT = 50.milliseconds
        val HINT_TIMEOUT = 1.seconds
        const val RENEWALS_PER_LEASE = 3
        const val LAST_SAVES = 5
        const val ATTEMPTS = 3
    }
}

// The most profiles a round of saves writes at once unless the settings ask for more.
private const val MAX_SAVES_AT_ONCE = 4

/** How many players' profiles a round of saves into [store] writes at once, as [PlayerDataSettings.savesAtOnce] describes. */
internal fun savesAtOnce(settings: PlayerDataSettings, store: PlayerStore<*>): Int {
    val asked = settings.savesAtOnce
    val connections = (store as? SqlBacked)?.database?.stats()?.connections ?: return asked ?: 1
    // More saves than connections would only queue behind each other, and in front of a login's load.
    return (asked ?: (connections / 2).coerceAtMost(MAX_SAVES_AT_ONCE)).coerceIn(1, maxOf(1, connections))
}
