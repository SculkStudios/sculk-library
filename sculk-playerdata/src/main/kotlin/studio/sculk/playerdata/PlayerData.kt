package studio.sculk.playerdata

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.UUID

/**
 * One profile of type [T] per player, kept in a [PlayerStore] between sessions and in memory while the
 * player is online, opened by a platform binding (`sculk-playerdata-paper`, `sculk-playerdata-velocity`).
 *
 * A player's profile is loaded while they log in, before they are in the world; a login whose profile
 * cannot be loaded within [PlayerDataSettings.loadTimeout] is refused with
 * [PlayerDataSettings.kickMessage]. From join to quit [get] returns it at once, on any thread. A
 * player with no saved profile gets the default the binding was given.
 *
 * Changes go through [update], which marks the profile changed. A changed profile is saved when its
 * player leaves, every [PlayerDataSettings.autosaveEvery], and when the data closes; saves of one
 * player run one at a time, each writing the newest value, so a later change is never overwritten by
 * an earlier one. A profile that could not be saved stays in memory and is tried again at the next
 * autosave.
 *
 * After its player leaves, a saved profile stays in memory for [PlayerDataSettings.unloadAfter]: a
 * player who comes back, even while their quit save is still running, gets the copy in memory rather
 * than a read of the store. [load] and [edit] reach any player, online or not, through that same copy.
 *
 * One server owns a player's profile at a time. Without [PlayerDataSettings.handoff], that is only safe
 * when each profile is used on one server: on a network where players move between servers that share
 * a store, the server a player joins would read the store before the server they left has saved. With
 * it, the joining server waits for that save and every save checks it still owns the profile
 * ([PlayerHandoff]); on a backend, a player who arrives while the server they left still holds their
 * profile joins at once and their profile follows a moment later, so until then [find] returns null,
 * [get] and [update] throw, and [load] waits for it. [increment] adds to a [PlayerCounter] from any
 * server, online or not, without owning the profile.
 *
 * [edit], [save], [saveAll] and [increment] keep the copy in memory in step with what the store holds,
 * so called inside an open transaction on the database the profiles are in, which may still roll back,
 * they change nothing and fail with `SculkFailure.OperationFailed`, and the transaction with them; call
 * them after it. This covers the stores of [PlayerStore.sql] and [PlayerStore.rows]; a store of your own
 * must not be saved to inside a transaction either.
 *
 * Closing it, directly or with its scope, saves every changed profile, holding the closing thread for
 * at most [PlayerDataSettings.closeTimeout] and only while there is something to save.
 */
@SculkExperimental
public interface PlayerData<T : Any> : SculkHandle {
    /** The name from [PlayerDataSettings.name], used in logs and failures. */
    public val name: String

    public val isClosed: Boolean

    /**
     * The profile of [playerId], who is online. Any thread, no I/O. Throws [IllegalStateException] when
     * no profile of theirs is in memory: they are not online, the data is closed, or, with
     * [PlayerDataSettings.handoff], it is still on its way from the server they left.
     */
    public operator fun get(playerId: UUID): T

    /**
     * The profile of [playerId] in memory, or null when there is none. Every online player's is; that of
     * a player who left, or was read with [load], stays for [PlayerDataSettings.unloadAfter]. No I/O.
     */
    public fun find(playerId: UUID): T?

    /**
     * Replaces the profile of [playerId], who is online, with what [transform] makes of it, marks it to
     * be saved and returns the new value. Any thread, no I/O. Like `MutableStateFlow.update`, [transform]
     * may run more than once when another change races it, so it must only compute the new value:
     * `profiles.update(id) { it.copy(coins = it.coins + 10) }`. Throws as [get] does.
     */
    public fun update(playerId: UUID, transform: (T) -> T): T

    /**
     * The profile of [playerId], online or not: the copy in memory when there is one, otherwise the
     * stored profile, or the default when they have none. Suspends for the store; any context.
     */
    public suspend fun load(playerId: UUID): SculkResult<T>

    /**
     * Changes the profile of [playerId], online or not, as [update] does, and saves it before returning
     * the new value. For an online player the live copy changes; for anyone else the profile is loaded
     * into memory first, so a login meanwhile sees the change. Suspends for the store; any context.
     */
    public suspend fun edit(playerId: UUID, transform: (T) -> T): SculkResult<T>

    /**
     * Runs [handler] once for every session of a player whose profile is in memory for it: when they join
     * with a profile loaded at login, when a profile that was still on its way from another server
     * arrives ([PlayerHandoff]), and at once for players already playing with theirs when it is added,
     * so a handler added after `open`, or after a reload, still meets everyone once. The place for join
     * logic that reads the profile, such as a welcome message or applying stats. It never runs for a
     * login that ended before the join, nor for a player who left before their profile arrived.
     *
     * Context: the player's own; see the binding. On Paper and Folia that is the player's thread,
     * inside the `PlayerJoinEvent` at `LOWEST` when the profile is there at join, so [handler] may touch
     * the player; on Velocity the thread of `PostLoginEvent`. [handler] must not block. One that throws
     * is reported as a failed save is, to the log on a server, and does not stop the other handlers.
     *
     * Closing the returned handle, [scope] or this data removes [handler]. Throws
     * [IllegalStateException] when [scope] is closed.
     */
    public fun onReady(scope: SculkScope, handler: (playerId: UUID, profile: T) -> Unit): SculkHandle

    /** Saves the profile of [playerId] now if it changed since its last save. Suspends for the store. */
    public suspend fun save(playerId: UUID): SculkResult<Unit>

    /**
     * Saves every changed profile now, up to [PlayerDataSettings.savesAtOnce] players side by side and
     * never two saves of one player at once. Fails with [ProfilesNotSaved] naming every player whose
     * profile could not be saved; those stay in memory for the next autosave, except one another server
     * took over ([PlayerHandoff]), whose changes here are lost: then `kept` is false.
     */
    public suspend fun saveAll(): SculkResult<Unit>

    /**
     * Adds [by], which may be negative, to [counter] of [playerId]'s profile in the store, as one
     * `column = column + by` in the database, whether they are online on this server, on another or
     * nowhere, and returns once it is stored. An online player's live copy here changes with it; a copy
     * on another server takes it in at its next save. A player with no stored profile gets the default
     * with [by] added. Suspends for the store; any context.
     *
     * Throws [IllegalArgumentException] when [counter] is not one of the counters the store was given
     * ([PlayerStore.rows] with a database).
     */
    public suspend fun increment(playerId: UUID, counter: PlayerCounter<T>, by: Long): SculkResult<Unit>

    /** Opened by a platform binding, such as `PlayerData.open(scope, settings, store, runtime) { Profile() }`. */
    @SculkExperimental
    public companion object
}
