package studio.sculk.data

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.CallableStatement
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.ParameterMetaData
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.ResultSetMetaData
import java.sql.SQLException
import java.sql.Statement
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A pooled connection lent to a `Database.connection` block. Everything reached through it, the
 * statements, result sets and metadata, refuses every call once [end] ran, and none of it hands out the
 * pooled connection itself, so nothing kept past the block can touch a connection another caller holds.
 */
internal class LentConnection(private val target: Connection, private val queryTimeoutSeconds: Int) {
    private val open = AtomicBoolean(true)

    val connection: Connection = guard(target, Connection::class.java)

    /** Ends the loan; the pool's connection is untouched by anything kept from the block. */
    fun end() {
        open.set(false)
    }

    private fun <T : Any> guard(target: T, type: Class<T>): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), Handler(target)))

    private inner class Handler(private val target: Any) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            when (method.name) {
                "equals" -> if (method.parameterCount == 1) return proxy === args?.get(0)
                "hashCode" -> if (method.parameterCount == 0) return System.identityHashCode(proxy)
                "toString" -> if (method.parameterCount == 0) return "Lent($target)"
            }
            if (!open.get()) throw SQLException("This connection was lent to a connection {} block that has returned.", "08003")
            when (method.name) {
                "unwrap" -> throw SQLException("A lent connection does not unwrap to the pooled one.")
                "isWrapperFor" -> return false
                "getConnection" -> return connection
            }
            if (target is Connection && method.name in REFUSED && !(method.name == "rollback" && method.parameterCount == 1)) {
                throw SQLException(
                    "${method.name} is refused on a lent connection: the database owns its transaction and its settings. " +
                        "Use Database.transaction with TransactionOptions instead.",
                )
            }
            val result = try {
                method.invoke(target, *(args ?: EMPTY))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
            if (target is Connection && result is Statement) result.queryTimeout = queryTimeoutSeconds
            return wrap(result, method.returnType)
        }
    }

    // By the declared type, never the runtime one: SQLite's result set is its own ResultSetMetaData, so
    // wrapping getMetaData() by runtime type returned a ResultSet proxy where the caller casts to metadata,
    // and a raw one would hand out the statement and the pooled connection behind it.
    private fun wrap(result: Any?, declared: Class<*>): Any? = when {
        result == null -> null
        declared in GUARDED -> guard(declared, result)
        else -> result
    }

    private fun guard(type: Class<*>, target: Any): Any = Proxy.newProxyInstance(type.classLoader, arrayOf(type), Handler(target))

    private companion object {
        val EMPTY = emptyArray<Any?>()

        // Everything a lent connection hands out that can lead back to a statement or the connection.
        val GUARDED: Set<Class<*>> = setOf(
            Statement::class.java,
            PreparedStatement::class.java,
            CallableStatement::class.java,
            ResultSet::class.java,
            DatabaseMetaData::class.java,
            ResultSetMetaData::class.java,
            ParameterMetaData::class.java,
        )

        // What the pool or the transaction owns. rollback(Savepoint) stays allowed: it undoes part of the block only.
        val REFUSED = setOf(
            "close", "abort", "setAutoCommit", "commit", "rollback", "setReadOnly", "setTransactionIsolation",
            "setCatalog", "setSchema", "setNetworkTimeout", "setHoldability", "setClientInfo", "setTypeMap",
        )
    }
}
