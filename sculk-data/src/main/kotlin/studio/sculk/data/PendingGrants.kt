package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.StringFormat
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.flatMap
import studio.sculk.map
import studio.sculk.time.SculkClock
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * One row of a [PendingGrants] queue: what [owner] is owed, encoded by the queue's [GrantCodec] in
 * [payload], why in [reason], and when it was queued in [createdAt], epoch milliseconds.
 */
@SculkExperimental
@Serializable
public data class GrantRow(
    @Id public val id: String,
    public val owner: String,
    public val reason: String,
    public val payload: String,
    public val createdAt: Long,
) {
    @SculkExperimental
    public companion object
}

/**
 * How a [PendingGrants] queue stores what a grant pays as text and reads it back. [decode] fails for
 * text it cannot read, such as a reward a later version removed; the queue then keeps that row and
 * never pays or deletes it.
 */
@SculkExperimental
public interface GrantCodec<T> {
    /** [value] as the text stored in [GrantRow.payload]. */
    public fun encode(value: T): String

    /** [payload] as a [T], or why it cannot be read. */
    public fun decode(payload: String): SculkResult<T>

    @SculkExperimental
    public companion object {
        /** [serializer] in [format], such as `Json`: a payload that does not decode fails with [SculkFailure.InvalidInput]. */
        public fun <T> of(format: StringFormat, serializer: KSerializer<T>): GrantCodec<T> = object : GrantCodec<T> {
            override fun encode(value: T): String = format.encodeToString(serializer, value)

            override fun decode(payload: String): SculkResult<T> = try {
                SculkResult.success(format.decodeFromString(serializer, payload))
            } catch (error: SerializationException) {
                SculkFailure.InvalidInput("grant payload", "a ${serializer.descriptor.serialName}", payload.take(PREVIEW), error.message)
            } catch (error: IllegalArgumentException) {
                SculkFailure.InvalidInput("grant payload", "a ${serializer.descriptor.serialName}", payload.take(PREVIEW), error.message)
            }
        }

        private const val PREVIEW = 120
    }
}

/** A queued grant whose payload decoded: [value] is what it pays. */
@SculkExperimental
public class Grant<out T> internal constructor(internal val row: GrantRow, public val value: T) {
    public val id: String get() = row.id
    public val owner: String get() = row.owner
    public val reason: String get() = row.reason
    public val createdAt: Instant get() = Instant.ofEpochMilli(row.createdAt)

    override fun toString(): String = "Grant($id, owner=$owner, reason=$reason, value=$value)"
}

/** A queued row whose payload did not decode, and why. It stays in the queue, never paid and never deleted by it. */
@SculkExperimental
public class UndecodableGrant internal constructor(public val row: GrantRow, public val failure: SculkFailure) {
    override fun toString(): String = "UndecodableGrant(${row.id}, owner=${row.owner}, reason=${row.reason}: ${failure.message})"
}

/** One owner's queue, oldest first: what can be paid, and what is kept back because it does not decode. */
@SculkExperimental
public class GrantBatch<out T> internal constructor(public val grants: List<Grant<T>>, public val undecodable: List<UndecodableGrant>) {
    override fun toString(): String = "GrantBatch(grants=$grants, undecodable=$undecodable)"
}

/** The whole queue read without changing it: how many rows it holds and which of them do not decode. */
@SculkExperimental
public class GrantAudit internal constructor(public val rows: Long, public val undecodable: List<UndecodableGrant>) {
    override fun toString(): String = "GrantAudit(rows=$rows, undecodable=$undecodable)"
}

/** What [PendingGrants.redeem] did with a grant that was still queued, or that it found taken. */
@SculkExperimental
public sealed interface Redemption<out R> {
    /** This call took the grant and delivered it; [value] is what the delivery returned. */
    @SculkExperimental
    public class Delivered<out R> internal constructor(public val value: R) : Redemption<R> {
        override fun toString(): String = "Delivered($value)"
    }

    /** Another caller had taken the grant first, so this one delivered nothing. */
    @SculkExperimental
    public data object Taken : Redemption<Nothing>
}

/**
 * The grant [PendingGrants.redeem] took is not queued any more and not known to be delivered: lost, never
 * paid twice. [row] holds everything needed to queue it again by hand, [delivery] what the delivery
 * failed with and [requeue] why it was not put back. Either the delivery did not happen and the database
 * refused the row, or whether it happened is unknown, so queuing it again could pay it twice; [hint] says
 * which. In the second case check with whoever pays, such as the economy, before queuing [row] again.
 */
@SculkExperimental
public class GrantNotRequeued(public val row: GrantRow, public val delivery: SculkFailure, public val requeue: SculkFailure) :
    SculkFailure() {
    override val message: String
        get() = if (requeue is DeliveryUnknown) {
            "Grant ${row.id} for ${row.owner} (${row.reason}) was taken, and whether it was delivered is unknown " +
                "(${delivery.message}), so it was not queued again."
        } else {
            "Grant ${row.id} for ${row.owner} (${row.reason}) was taken but not delivered (${delivery.message}), " +
                "and could not be queued again (${requeue.message})."
        }
    override val hint: String
        get() = if (requeue is DeliveryUnknown) {
            "Check whether ${row.owner} received it, and queue its row again only if they did not."
        } else {
            "Queue its row again once the database is back; it was not paid."
        }
}

/** Why a grant whose delivery may have happened is not put back. */
internal object DeliveryUnknown : SculkFailure() {
    override val message: String get() = "The delivery may have happened, so queuing the grant again could pay it twice."
}

/**
 * A durable pay-later queue: what an owner, such as a player, is owed while they cannot be paid, kept
 * in [rows] until they can. [codec] stores each grant's value as text.
 *
 * **Never paid twice.** Paying starts with [take], which deletes the row: the engine deletes a row
 * once, so of any number of callers on any number of servers, only the one whose delete removed it
 * gets true and pays. [redeem] takes, delivers and, when the delivery failed for certain, puts the grant
 * back; one that may have happened, such as a payment that timed out, it never puts back.
 *
 * **On a crash.** A grant is gone from the queue once taken. A crash after [take] and before the
 * delivery finished loses it rather than risk paying it twice: at most once. When the delivery is
 * itself a write to the same database, such as a balance, call [redeem] inside
 * [Database.transaction]: the delete and the delivery then commit together or not at all, so the
 * grant is paid exactly once whenever the crash comes.
 *
 * **Never inside a transaction for anything else.** A [redeem] whose delivery touches anything outside
 * the database, such as a player's inventory, a Vault balance, a command or a message to another
 * server, must not run inside [Database.transaction]. A rollback puts the row back after the delivery
 * already happened, and a [TransactionRetry], `onConstraint` included, runs the block again: either
 * pays the grant twice.
 *
 * Every call joins an open [Database.transaction], so [enqueue] commits with the change that earned
 * the grant. Thread-safe; it keeps no state of its own.
 */
@SculkExperimental
public class PendingGrants<T>(
    private val rows: Repository<GrantRow, String>,
    private val codec: GrantCodec<T>,
    private val clock: SculkClock = SculkClock.SYSTEM,
) {
    /**
     * Queues [value] for [owner], with [reason] saying why, such as `vote:site`, and returns the grant
     * under its new random id. Inside a transaction the row commits with it, so a rolled-back or retried
     * run leaves no row behind and only the run that commits queues one.
     */
    public suspend fun enqueue(owner: String, reason: String, value: T): SculkResult<Grant<T>> {
        val row = GrantRow(UUID.randomUUID().toString(), owner, reason, codec.encode(value), clock.now().toEpochMilli())
        return rows.insert(row).map { Grant(row, value) }
    }

    /** [owner]'s queue, oldest first, without changing it. */
    public suspend fun pending(owner: String): SculkResult<GrantBatch<T>> =
        rows.select(Query.where(OWNER eq owner).orderBy(CREATED.ascending(), ID.ascending())).map { found ->
            val grants = mutableListOf<Grant<T>>()
            val undecodable = mutableListOf<UndecodableGrant>()
            found.forEach { row -> decode(row, grants, undecodable) }
            GrantBatch(grants, undecodable)
        }

    /** How many rows [owner] has queued, decodable or not. */
    public suspend fun count(owner: String): SculkResult<Long> = rows.count(OWNER eq owner)

    /**
     * Deletes the row [id]: true when this call deleted it, and so alone may pay it; false when it was
     * not there, because another caller took it first or it was never queued. The delete is the claim,
     * so no two callers ever both get true for one row. Pay only after a true, and [requeue] the grant
     * when paying it then fails.
     */
    public suspend fun take(id: String): SculkResult<Boolean> = rows.deleteById(id)

    /**
     * Puts back a grant [take] removed and that was then not paid, unchanged, under the same id; true
     * when it was put back, false when a row with its id is already queued, so a second requeue of one
     * grant never queues it twice. Never requeue a grant that may have been paid.
     */
    public suspend fun requeue(grant: Grant<T>): SculkResult<Boolean> = rows.insertIfAbsent(grant.row)

    /**
     * Takes [grant] and runs [deliver] with its value: [Redemption.Delivered] with what it returned,
     * or [Redemption.Taken], delivering nothing, when another caller took the grant first. Exactly one
     * of any number of concurrent redemptions of one grant delivers it.
     *
     * When [deliver] fails or throws, the grant is put back under its id and the failure returned; if
     * putting it back fails too, [GrantNotRequeued] says so and holds the row. A failure that leaves
     * open whether the payment happened is never put back, and [GrantNotRequeued] holds the row for you to
     * settle: a [SculkFailure.Timeout], a [SculkFailure.OperationFailed] of the call [deliver] made, such
     * as an economy that crashed while it paid, or a [DatabaseFailure.QueryFailed] of a lost connection,
     * whether returned or thrown by [studio.sculk.getOrThrow]. Any other exception [deliver] throws counts
     * as not delivered, so let nothing throw after the payment. When the caller is cancelled while
     * [deliver] runs, whether it delivered is unknown, so the grant is not put back and the cancellation
     * propagates: lost rather than paid twice. See the class for crashes, and for why
     * a delivery that reaches outside the database must never run inside [Database.transaction].
     */
    public suspend fun <R> redeem(grant: Grant<T>, deliver: suspend (T) -> SculkResult<R>): SculkResult<Redemption<R>> =
        take(grant.id).flatMap { won ->
            if (!won) return@flatMap SculkResult.success(Redemption.Taken)
            val delivered = try {
                deliver(grant.value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: SculkFailureException) {
                refused.failure
            } catch (error: Exception) {
                return@flatMap putBack(grant, SculkFailure.OperationFailed("deliver grant ${grant.id}", error))
            }
            when (delivered) {
                is SculkResult.Success -> SculkResult.success(Redemption.Delivered(delivered.value))

                is SculkFailure -> if (mayHavePaid(delivered)) {
                    GrantNotRequeued(grant.row, delivered, DeliveryUnknown)
                } else {
                    putBack(grant, delivered)
                }
            }
        }

    private suspend fun putBack(grant: Grant<T>, delivery: SculkFailure): SculkFailure = when (val back = requeue(grant)) {
        is SculkResult.Success -> delivery
        is SculkFailure -> GrantNotRequeued(grant.row, delivery, back)
    }

    // These say the call was made and not how it ended; any other failure says it was refused.
    private fun mayHavePaid(delivery: SculkFailure): Boolean = when (delivery) {
        is SculkFailure.Timeout, is SculkFailure.OperationFailed -> true
        is DatabaseFailure.QueryFailed -> (delivery.cause as? SQLException)?.sqlState?.startsWith(CONNECTION_LOST) == true
        else -> false
    }

    /** Reads every row, a page at a time, and returns how many there are and which do not decode; changes nothing. */
    public suspend fun audit(): SculkResult<GrantAudit> {
        val undecodable = mutableListOf<UndecodableGrant>()
        val ignored = mutableListOf<Grant<T>>()
        return rows.forEachPage(pageSize = AUDIT_PAGE) { page ->
            page.forEach { row -> decode(row, ignored, undecodable) }
            ignored.clear()
        }.map { total -> GrantAudit(total, undecodable) }
    }

    private fun decode(row: GrantRow, grants: MutableList<Grant<T>>, undecodable: MutableList<UndecodableGrant>) {
        when (val decoded = codec.decode(row.payload)) {
            is SculkResult.Success -> grants += Grant(row, decoded.value)
            is SculkFailure -> undecodable += UndecodableGrant(row, decoded)
        }
    }

    override fun toString(): String = "PendingGrants(${rows.table})"

    @SculkExperimental
    public companion object {
        private const val AUDIT_PAGE = 500

        // SQLState class 08, connection exception.
        private const val CONNECTION_LOST = "08"
        private val OWNER = field<String>("owner")
        private val CREATED = field<Long>("createdAt")
        private val ID = field<String>("id")

        /** The index [pending] reads an owner's queue through, oldest first; declare it on a repository opened by hand. */
        public val INDEXES: List<TableIndex> = tableIndexes { index("owner", "createdAt") }
    }
}

/**
 * A [PendingGrants] queue in [table], created when missing with its [PendingGrants.INDEXES], storing
 * values with [codec]. Fails as [Database.repository] does.
 */
@SculkExperimental
public suspend fun <T> Database.pendingGrants(
    table: String,
    codec: GrantCodec<T>,
    clock: SculkClock = SculkClock.SYSTEM,
): SculkResult<PendingGrants<T>> =
    repository<GrantRow, String>(table, RepositoryOptions(indexes = PendingGrants.INDEXES)).map { PendingGrants(it, codec, clock) }
