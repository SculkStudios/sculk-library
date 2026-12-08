package studio.sculk.data

import studio.sculk.annotation.SculkExperimental

/**
 * A snapshot of a database's connection pool, from [Database.stats]. Each count is read at a slightly
 * different instant, so they need not add up exactly while the database is busy.
 *
 * [connections] is the pool's size ([DatabaseSettings.maximumPoolSize]); [active] are lent to a
 * statement or transaction and [idle] are open and free. [waiting] callers wait for a connection now,
 * and [exhausted] is how many waits since opening gave up after [DatabaseSettings.connectionTimeout]
 * with [studio.sculk.SculkFailure.Timeout]. [retries] counts transaction runs repeated after a
 * [DatabaseFailure.Conflict] since opening ([TransactionRetry]). A pool always waiting, or with
 * [exhausted] climbing, needs shorter transactions or more connections.
 */
@SculkExperimental
public class DatabaseStats(
    public val connections: Int,
    public val active: Int,
    public val idle: Int,
    public val waiting: Int,
    public val exhausted: Long,
    public val retries: Long,
) {
    override fun equals(other: Any?): Boolean = other is DatabaseStats &&
        connections == other.connections && active == other.active && idle == other.idle &&
        waiting == other.waiting && exhausted == other.exhausted && retries == other.retries

    override fun hashCode(): Int = listOf(connections, active, idle, waiting, exhausted, retries).hashCode()

    override fun toString(): String =
        "DatabaseStats(connections=$connections, active=$active, idle=$idle, waiting=$waiting, exhausted=$exhausted, retries=$retries)"
}
