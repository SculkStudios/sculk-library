package studio.sculk.playerdata

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.data.Database
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.Field
import studio.sculk.data.Id
import studio.sculk.data.Repository
import studio.sculk.data.TransactionOptions
import studio.sculk.data.TransactionRetry
import studio.sculk.data.like
import studio.sculk.data.likeLiteral
import studio.sculk.flatMap
import studio.sculk.getOrThrow
import studio.sculk.map
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.time.SculkClock
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import kotlin.time.Duration

/** One profile's lease: who holds it, until when (epoch milliseconds), and how many times it was taken. */
@Serializable
internal class LeaseRow(
    @Id @SerialName("lease_key") val key: String,
    @SerialName("owner") val owner: String?,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("generation") val generation: Long,
)

/** What [PlayerLeases.take] found: the lease taken, with its generation, or held by [owner]. */
internal sealed interface Take {
    class Taken(val generation: Long) : Take

    class Held(val owner: String?) : Take
}

/** Sent when a server lets go of a profile, so a server waiting for it checks at once. */
@Serializable
internal class Released(val player: String)

/** A store whose profiles live in a SQL [database] table, so leases can sit beside them and fence their saves. */
internal interface SqlBacked {
    /** The database that runs this store's repository; null when the store was built without it. */
    val database: Database?
    val table: String

    /** Inside an open transaction on the database the table is in, fails it with [failure] and returns that; null elsewhere. */
    suspend fun refuseInTransaction(failure: () -> SculkFailure): SculkFailure?
}

/**
 * How a save that takes a transaction runs: again after a deadlock, which MySQL and MariaDB can give two new
 * players' first rows saved at once. Its block changes only rows, so running it again is safe.
 */
internal val SAVE_TRANSACTION = TransactionOptions(retry = TransactionRetry(maxAttempts = 3))

/**
 * The leases of one profile table, in `sculk_player_leases` of its database, one row per player keyed
 * `<table>/<uuid>`. A lease is taken only when free, expired or already this server's, and every take
 * adds one to its generation, so a save checking owner and generation fails once anyone else took it.
 * Expiry compares the servers' wall clocks, which must agree to well within [lease].
 */
@SculkInternal
public class PlayerLeases internal constructor(
    private val database: Database,
    private val rows: Repository<LeaseRow, String>,
    table: String,
    /** This server's id in the leases. */
    public val server: String,
    /** How long a lease lasts without renewal. */
    public val lease: Duration,
    internal val network: Network?,
    private val clock: SculkClock,
) {
    private val prefix = "$table/"

    internal val releasedType: MessageType<Released> =
        MessageType("sculk:playerdata/${table.lowercase().take(MAX_TYPE_SUFFIX)}", Released.serializer())

    internal fun key(playerId: UUID): String = prefix + playerId

    private fun expiry(): Long = clock.now().toEpochMilli() + lease.inWholeMilliseconds

    /** Takes the lease of [playerId] when it is free, expired or this server's; one attempt, no waiting. */
    internal suspend fun take(playerId: UUID): SculkResult<Take> {
        val key = key(playerId)
        repeat(ATTEMPTS) {
            val now = clock.now().toEpochMilli()
            val free = (KEY eq key) and (OWNER.isNull() or (OWNER eq server) or (EXPIRES lt now))
            val taken = when (val result = rows.update(free, OWNER setTo server, EXPIRES setTo expiry(), GENERATION plus 1L)) {
                is SculkResult.Success -> result.value
                is SculkFailure -> return result
            }
            val row = when (val result = rows.findById(key)) {
                is SculkResult.Success -> result.value
                is SculkFailure -> return result
            }
            if (taken > 0 && row != null && row.owner == server) return SculkResult.success(Take.Taken(row.generation))
            if (row != null) return SculkResult.success(Take.Held(row.owner))
            when (val inserted = rows.insert(LeaseRow(key, server, expiry(), 1))) {
                is SculkResult.Success -> return SculkResult.success(Take.Taken(1))
                is DatabaseFailure.ConstraintViolated -> Unit
                is SculkFailure -> return inserted
            }
        }
        return SculkResult.success(Take.Held(null))
    }

    /**
     * Runs [block] in one transaction with a check that this server still holds the lease of [playerId]
     * at [generation], renewing it; when it does not, fails with [ProfileOwnedElsewhere] and runs nothing.
     */
    internal suspend fun <R> fenced(data: String, playerId: UUID, generation: Long, block: suspend () -> SculkResult<R>): SculkResult<R> =
        database.transaction(SAVE_TRANSACTION) {
            val key = key(playerId)
            val held = rows.update((KEY eq key) and (OWNER eq server) and (GENERATION eq generation), EXPIRES setTo expiry()).getOrThrow()
            if (held == 0) {
                val owner = rows.findById(key).getOrThrow()?.owner?.takeUnless { it == server }
                throw SculkFailureException(ProfileOwnedElsewhere(data, playerId, owner))
            }
            block().getOrThrow()
        }

    /** Extends every lease of [players] this server still holds. */
    internal suspend fun renew(players: Collection<UUID>): SculkResult<Unit> {
        for (chunk in players.map(::key).chunked(MAX_IN)) {
            val renewed = rows.update((KEY isIn chunk) and (OWNER eq server), EXPIRES setTo expiry())
            if (renewed is SculkFailure) return renewed
        }
        return SculkResult.ok()
    }

    /** Lets go of the lease of [playerId] if this server still holds it at [generation]. */
    internal suspend fun release(playerId: UUID, generation: Long): SculkResult<Unit> =
        rows.update((KEY eq key(playerId)) and (OWNER eq server) and (GENERATION eq generation), OWNER setTo null, EXPIRES setTo 0L)
            .map { }

    /** Lets go of every lease of [players] this server holds; for closing. */
    internal suspend fun releaseAll(players: Collection<UUID>): SculkResult<Unit> {
        for (chunk in players.map(::key).chunked(MAX_IN)) {
            val released = rows.update((KEY isIn chunk) and (OWNER eq server), OWNER setTo null, EXPIRES setTo 0L)
            if (released is SculkFailure) return released
        }
        return SculkResult.ok()
    }

    /** Lets go of every lease of this table this server holds, which only a previous run of it can have taken. */
    internal suspend fun releaseStale(): SculkResult<Unit> =
        rows.update((OWNER eq server) and (KEY like likeLiteral(prefix) + "%"), OWNER setTo null, EXPIRES setTo 0L).map { }

    @SculkInternal
    public companion object {
        /** The table every profile table's leases share. */
        public const val TABLE: String = "sculk_player_leases"

        private const val ATTEMPTS = 3
        private const val MAX_IN = 1000
        private const val MAX_TYPE_SUFFIX = 47
        private const val MAX_HOST = 58

        private val KEY = Field("lease_key", String.serializer())
        private val OWNER = Field("owner", String.serializer().nullable)
        private val EXPIRES = Field("expires_at", Long.serializer())
        private val GENERATION = Field("generation", Long.serializer())

        /**
         * The leases for [store], as [handoff] sets them, for a server listening on [port]; frees the
         * leases a previous run of this server left. Throws [IllegalArgumentException] when [store] is not
         * a SQL store that knows its database. Fails as the database does.
         */
        public suspend fun open(
            store: PlayerStore<*>,
            handoff: PlayerHandoff,
            port: Int,
            clock: SculkClock = SculkClock.SYSTEM,
        ): SculkResult<PlayerLeases> {
            val backed = store as? SqlBacked
            val database = requireNotNull(backed?.database) {
                "Network handoff keeps its leases beside the profiles, so it needs PlayerStore.sql, or PlayerStore.rows given " +
                    "its database; $store is neither."
            }
            val server = handoff.serverId ?: handoff.network?.node ?: defaultServerId(port)
            PlayerHandoff.requireServerId(server)
            return database.repository(LeaseRow.serializer(), String.serializer(), TABLE).flatMap { rows ->
                val leases = PlayerLeases(database, rows, backed.table, server, handoff.lease, handoff.network, clock)
                leases.releaseStale().map { leases }
            }
        }

        private fun defaultServerId(port: Int): String {
            val host = System.getenv("HOSTNAME") ?: System.getenv("COMPUTERNAME")
                ?: try {
                    InetAddress.getLocalHost().hostName
                } catch (_: IOException) {
                    "server"
                }
            // A server id allows ASCII only; a host name of other letters falls back to a fixed name.
            val ascii = host.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.-" }.take(MAX_HOST)
            return "${ascii.ifEmpty { "server" }}:$port"
        }
    }
}
