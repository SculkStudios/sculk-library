package studio.sculk.data

import java.sql.Connection

/**
 * One JDBC transaction on [connection]: [begin], then [commit] or not, then [end], which rolls back what
 * was not committed and makes the connection ready for its next user. When any of that fails the state
 * of the connection is unknown, so it goes to [discard]: switching auto-commit back on over an open
 * transaction would commit it.
 */
internal class JdbcTransaction private constructor(
    val connection: Connection,
    private val readOnly: Dialect?,
    private val discard: (Connection) -> Unit,
) {
    private val sqlite = connection.metaData.databaseProductName == "SQLite"
    private var committed = false
    private var ended = false

    fun commit() {
        // sqlite-jdbc's commit() also begins the next transaction and reports that BEGIN's refusal as the commit's.
        if (sqlite) connection.autoCommit = true else connection.commit()
        committed = true
    }

    /** Null, or why the connection was discarded; a second call does nothing. */
    fun end(): Exception? {
        if (ended) return null
        ended = true
        return try {
            if (!committed) connection.rollback()
            readOnly?.endReadOnly(connection)
            connection.autoCommit = true
            null
        } catch (error: Exception) {
            discard(connection)
            error
        }
    }

    companion object {
        /** Begins on [connection], which is in auto-commit, at [isolation] when given and refusing writes as [readOnly] does it. */
        fun begin(
            connection: Connection,
            discard: (Connection) -> Unit,
            isolation: Int? = null,
            readOnly: Dialect? = null,
        ): JdbcTransaction {
            try {
                isolation?.let { connection.transactionIsolation = it }
                connection.autoCommit = false
                readOnly?.beginReadOnly(connection)
                return JdbcTransaction(connection, readOnly, discard)
            } catch (error: Throwable) {
                // sqlite-jdbc keeps auto-commit off after a refused BEGIN, so the next transaction would not begin at all.
                discard(connection)
                throw error
            }
        }
    }
}

/** Runs [block] in a transaction of its own on this connection: committed once it returns, rolled back when it throws. */
internal fun <R> Connection.transacting(discard: (Connection) -> Unit, block: () -> R): R {
    val transaction = JdbcTransaction.begin(this, discard)
    try {
        return block().also { transaction.commit() }
    } catch (error: Throwable) {
        transaction.end()?.let(error::addSuppressed)
        throw error
    } finally {
        transaction.end()
    }
}
