package studio.sculk.data.testing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.Database
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.EntitySchema
import studio.sculk.data.Repository
import studio.sculk.data.Row
import studio.sculk.data.RowException
import java.sql.SQLException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * A [Database] in memory, for tests of code that uses repositories, without a database server.
 * Entities map, encode and decode exactly as on a real engine and fail the same way: a taken key is
 * [DatabaseFailure.ConstraintViolated], a text key over 255 characters is
 * [SculkFailure.InvalidInput], a closed database is [DatabaseFailure.Closed]. Transactions commit or
 * roll back as [Database.transaction] describes, one at a time.
 *
 * It has no isolation to model: a repository call from outside the open transaction throws
 * [IllegalStateException], as does mapping two different entities onto one table. It has no SQL,
 * so migration, column types and engine collations are tested on a real engine. Thread-safe.
 */
@SculkExperimental
public class FakeDatabase(override val name: String = "fake") : Database {
    private val closed = AtomicBoolean()
    private val tables = ConcurrentHashMap<String, FakeTable>()
    private val transactions = Mutex()
    private val key = FakeTransactionKey()
    private val open = AtomicReference<FakeTransaction?>()

    override val isClosed: Boolean get() = closed.get()

    override suspend fun <T : Any, K : Any> repository(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
    ): SculkResult<Repository<T, K>> {
        val schema = EntitySchema.of(entity, id, table)
        if (isClosed) return DatabaseFailure.Closed(name)
        val stored = tables.computeIfAbsent(table.lowercase()) { FakeTable(entity.descriptor.serialName) }
        check(stored.entity == entity.descriptor.serialName) {
            "FakeDatabase cannot model ${entity.descriptor.serialName} and ${stored.entity} sharing table $table; " +
                "test a shared table on a real engine."
        }
        return SculkResult.success(FakeRepository(this, schema, id, stored))
    }

    override suspend fun <R> transaction(block: suspend () -> R): SculkResult<R> {
        currentCoroutineContext()[key]?.let { return join(it, block) }
        if (isClosed) return DatabaseFailure.Closed(name)
        return transactions.withLock {
            val transaction = FakeTransaction(key, snapshot())
            open.set(transaction)
            try {
                run(transaction, block)
            } finally {
                open.set(null)
            }
        }
    }

    private suspend fun <R> run(transaction: FakeTransaction, block: suspend () -> R): SculkResult<R> {
        val value = try {
            withContext(transaction) { block() }
        } catch (cancelled: CancellationException) {
            restore(transaction.snapshot)
            throw cancelled
        } catch (error: Exception) {
            restore(transaction.snapshot)
            return blockFailure(error)
        }
        transaction.failure?.let { failure ->
            restore(transaction.snapshot)
            return failure
        }
        return SculkResult.success(value)
    }

    private suspend fun <R> join(transaction: FakeTransaction, block: suspend () -> R): SculkResult<R> {
        val value = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return blockFailure(error).also(transaction::fail)
        }
        return transaction.failure ?: SculkResult.success(value)
    }

    /** Runs [block] as one repository operation, refusing it from outside an open transaction. */
    internal suspend fun <R> access(operation: String, block: () -> R): SculkResult<R> {
        if (isClosed) return DatabaseFailure.Closed(name)
        val inside = currentCoroutineContext()[key]
        val active = open.get()
        check(active == null || inside === active) {
            "FakeDatabase cannot model isolation: '$operation' ran outside the transaction that is open. " +
                "Run it inside the transaction, after it, or test the overlap on a real engine."
        }
        return try {
            SculkResult.success(block())
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            failureOf(operation, error).also { failure -> inside?.fail(failure) }
        }
    }

    // A block that throws is the caller's code failing, not a statement.
    private fun blockFailure(error: Exception): SculkFailure =
        (error as? SculkFailureException)?.failure ?: SculkFailure.OperationFailed("run a transaction on database $name", error)

    private fun failureOf(operation: String, error: Exception): SculkFailure = when (error) {
        is RowException -> SculkFailure.InvalidInput(error.column, error.expected, error.received, error.hint)
        is SQLException -> DatabaseFailure.ConstraintViolated(name, operation, error)
        else -> DatabaseFailure.QueryFailed(name, operation, error)
    }

    private fun snapshot(): Map<FakeTable, LinkedHashMap<Any, Row>> = tables.values.associateWith { it.copy() }

    private fun restore(snapshot: Map<FakeTable, LinkedHashMap<Any, Row>>) {
        tables.values.forEach { table -> table.replace(snapshot[table] ?: LinkedHashMap()) }
    }

    override fun close() {
        closed.set(true)
    }

    override fun toString(): String = "FakeDatabase($name)"
}

/** One table's rows by key, in insertion order. */
internal class FakeTable(val entity: String) {
    private var rows = LinkedHashMap<Any, Row>()

    fun <R> read(block: (Map<Any, Row>) -> R): R = synchronized(this) { block(rows) }

    /** Applies [block] to a copy and keeps it only when [block] returns, so a failed batch leaves nothing behind. */
    fun <R> write(block: (LinkedHashMap<Any, Row>) -> R): R = synchronized(this) {
        val copy = LinkedHashMap(rows)
        block(copy).also { rows = copy }
    }

    fun copy(): LinkedHashMap<Any, Row> = synchronized(this) { LinkedHashMap(rows) }

    fun replace(contents: LinkedHashMap<Any, Row>) = synchronized(this) { rows = contents }
}

private class FakeTransactionKey : CoroutineContext.Key<FakeTransaction>

private class FakeTransaction(key: FakeTransactionKey, val snapshot: Map<FakeTable, LinkedHashMap<Any, Row>>) :
    AbstractCoroutineContextElement(key) {
    private val firstFailure = AtomicReference<SculkFailure?>()

    val failure: SculkFailure? get() = firstFailure.get()

    fun fail(failure: SculkFailure) {
        firstFailure.compareAndSet(null, failure)
    }
}
