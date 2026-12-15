package studio.sculk.network.valkey

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.map
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.valkey.ValkeyKeys
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Which server of [network] each player is on, kept in [keys] as `presence:<uuid>` holding the node
 * name, so any server can find a player and message the server they are on.
 *
 * A server records a player with [joined] from its join event and forgets them with [left] from its
 * quit event, and [keepAlive] renews its players every third of [ttl]. A record lives for [ttl] past
 * its last renewal, so a server that crashed stops claiming its players within [ttl]. A record only
 * ever moves to the server the player joined last: [left] and the renewals change a record only while
 * it names this server, so a player who moved on before the old server noticed stays on the new one.
 *
 * Presence is a hint, read and written without a lock: for up to [ttl] after a crash, or for a
 * moment during a move, [serverOf] may name a server the player has just left, and [sendToPlayer]
 * is then a message that arrives where the player no longer is. Messages are at most once (see
 * [Network.send]); move state, such as a reward, through a database rather than through presence.
 * Every function suspends from any context without blocking a thread. [keepAlive] renews in
 * [renewContext], `Dispatchers.Default` unless a test gives its own dispatcher. Test it with
 * `FakeValkey` and `FakeNetwork`.
 */
@SculkExperimental
public class NetworkPresence(
    private val network: Network,
    private val keys: ValkeyKeys,
    /** How long a record lives past its last renewal; at least [MIN_TTL]. */
    public val ttl: Duration = DEFAULT_TTL,
    private val renewContext: CoroutineContext = Dispatchers.Default,
) {
    init {
        require(ttl >= MIN_TTL && ttl.isFinite()) { "A presence ttl is at least $MIN_TTL and finite, not $ttl." }
    }

    /** This server's name on the network, the value every record of its players holds. */
    public val node: String get() = network.node

    /** Records that [player] is on this server, replacing where they were before. Call it from the join event. */
    public suspend fun joined(player: UUID): SculkResult<Unit> = keys.set(key(player), node, ttl)

    /**
     * Forgets [player] while the record still names this server, and returns whether it did; a record
     * another server wrote since is left alone. Call it from the quit event.
     */
    public suspend fun left(player: UUID): SculkResult<Boolean> = keys.compareAndDelete(key(player), node)

    /** The server [player] is on, or null when no server has recorded them within [ttl]. */
    public suspend fun serverOf(player: UUID): SculkResult<String?> = keys.find(key(player))

    /**
     * Sends [message] to the server [player] is on, this one included, and returns that server's name,
     * or null when the player is on no server and nothing was sent. Fails as [Network.send] and
     * [ValkeyKeys] do.
     */
    public suspend fun <T : Any> sendToPlayer(player: UUID, type: MessageType<T>, message: T): SculkResult<String?> {
        val server = when (val found = serverOf(player)) {
            is SculkFailure -> return found
            is SculkResult.Success -> found.value ?: return SculkResult.success(null)
        }
        return network.send(server, type, message).map { server }
    }

    /**
     * Renews the record of every player in [online] that names this server, and records one that has
     * none, such as after an outage let it expire; a record that names another server is left alone.
     * Writes [BATCH] records at once. Stops at the first failure and returns it.
     */
    public suspend fun renew(online: Collection<UUID>): SculkResult<Unit> {
        for (batch in online.chunked(BATCH)) {
            val written = coroutineScope { batch.map { player -> async { renewOne(player) } }.awaitAll() }
            written.firstOrNull { it is SculkFailure }?.let { return it }
        }
        return SculkResult.ok()
    }

    /**
     * Runs [renew] with what [online] returns every third of [ttl] in [scope] until the scope closes or
     * the returned handle is closed. [online] is called off the game threads, so it returns a copy that
     * is safe to read there, such as a set the join and quit events keep. A failed renewal is reported
     * to the scope's [SculkScope.failures] and tried again at the next one.
     */
    public fun keepAlive(scope: SculkScope, online: () -> Collection<UUID>): SculkHandle {
        val job = scope.launch(renewContext) {
            while (isActive) {
                delay(ttl / RENEWALS_PER_TTL)
                val renewed = renew(online())
                if (renewed is SculkFailure) scope.failures.report(renewed)
            }
        }
        return SculkHandle.once { job.cancel() }
    }

    private suspend fun renewOne(player: UUID): SculkResult<Unit> {
        val key = key(player)
        val kept = when (val expired = keys.compareAndExpire(key, node, ttl)) {
            is SculkFailure -> return expired
            is SculkResult.Success -> expired.value
        }
        return if (kept) SculkResult.ok() else keys.setIfAbsent(key, node, ttl).map { }
    }

    private fun key(player: UUID): String = "presence:$player"

    override fun toString(): String = "NetworkPresence($node, ${keys.prefix})"

    @SculkExperimental
    public companion object {
        /** A record's default life past its last renewal. */
        public val DEFAULT_TTL: Duration = 90.seconds

        /** The shortest ttl accepted: renewals every third of it must have time to reach Valkey. */
        public val MIN_TTL: Duration = 3.seconds

        /** Records [renew] writes at once, so a full server costs a few round trips rather than one per player. */
        public const val BATCH: Int = 64

        private const val RENEWALS_PER_TTL = 3
    }
}
