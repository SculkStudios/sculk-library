package studio.sculk.playerdata.testing

import kotlinx.coroutines.Dispatchers
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.PlayerSessions
import studio.sculk.playerdata.PlayerStore
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

/**
 * [PlayerData] for tests, with no server and no database: the same engine a server runs, over [store],
 * driven by [join] and [quit] in place of logins. Owned by a child of [scope], closed with it or with
 * [close]. [work] runs its background saves and timers; pass a test dispatcher to drive them with
 * virtual time, and a [clock] that reads the same time.
 *
 * It models one session per player: joining a player who is already online throws, as a second login
 * on a real server replaces the first rather than adding one. [join] runs the [onReady] handlers for the
 * player on the calling thread before it returns, and adding a handler runs it at once for every player
 * already joined, so a test drives ready logic with [join] alone.
 *
 * ```kotlin
 * val profiles = FakePlayerData(scope, FakePlayerStore<Profile>()) { Profile() }
 * profiles.join(steve).getOrThrow()
 * profiles.update(steve) { it.copy(coins = 50) }
 * profiles.quit(steve)
 * ```
 */
@SculkExperimental
public class FakePlayerData<T : Any> private constructor(
    private val sessions: PlayerSessions<T>,
    /** Where the profiles are kept. */
    public val store: PlayerStore<T>,
) : PlayerData<T> by sessions {
    public constructor(
        scope: SculkScope,
        store: PlayerStore<T> = FakePlayerStore(),
        settings: PlayerDataSettings = PlayerDataSettings("test"),
        onFailure: FailureReporter = scope.failures,
        work: CoroutineContext = Dispatchers.IO,
        clock: SculkClock = SculkClock.SYSTEM,
        default: (UUID) -> T,
    ) : this(PlayerSessions(scope.child("playerdata/${settings.name}"), settings, store, default, onFailure, work, clock), store)

    private class Session(val login: SculkHandle, val player: Any)

    private val online = ConcurrentHashMap<UUID, Session>()

    /** The players who joined and have not quit. */
    public val players: Set<UUID> get() = online.keys.toSet()

    /**
     * Logs [playerId] in and joins them, as a server would: their profile loads first, and a load that
     * fails or times out refuses them with the failure, leaving them offline.
     */
    public suspend fun join(playerId: UUID): SculkResult<Unit> {
        check(!online.containsKey(playerId)) { "$playerId is already online; quit them first." }
        val login = when (val claimed = sessions.claim(playerId)) {
            is SculkResult.Success -> claimed.value
            is SculkFailure -> return claimed
        }
        val player = Any()
        check(sessions.attach(player, playerId)) { "The profile of $playerId was unloaded while it was held." }
        online[playerId] = Session(login, player)
        return SculkResult.ok()
    }

    /** [playerId] leaves: their profile is saved if it changed, and unloaded later. Throws when they are not online. */
    public fun quit(playerId: UUID) {
        val session = checkNotNull(online.remove(playerId)) { "$playerId is not online." }
        sessions.detach(session.player)
        session.login.close()
    }

    override fun toString(): String = "FakePlayerData($name)"
}
