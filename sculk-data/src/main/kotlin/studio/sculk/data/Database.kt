package studio.sculk.data

import kotlinx.coroutines.future.future
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.map
import java.sql.Connection
import java.util.concurrent.CompletableFuture
import java.util.function.Function

/**
 * A pool of connections to one database, and the repositories over its tables.
 *
 * Every function suspends from any context, runs its JDBC on the database's own threads and resumes
 * in the caller's context; no tick thread ever waits for a connection or a statement. At most
 * [DatabaseSettings.maximumPoolSize] statements run at once, and a caller waits without blocking a
 * thread for a free connection, up to [DatabaseSettings.connectionTimeout].
 *
 * Closing it, directly or with the scope it was opened in, closes the pool and waits up to five
 * seconds for it to shut down, so a scope closing on a tick thread never waits longer; a pool still
 * closing then finishes in the background and the database's `onFailure` hears of it. Calls made afterwards return
 * [studio.sculk.SculkFailure.Closed]; a statement still running is cut off.
 */
@SculkExperimental
public interface Database : SculkHandle {
    /** The name failures and diagnostics use, from [DatabaseSettings.name]. */
    public val name: String

    public val isClosed: Boolean

    /**
     * The engine this database runs on, for the SQL a repository cannot express, such as `VACUUM INTO`
     * on SQLite; null for a driver that names none ([DatabaseDriver.engine]).
     */
    public val engine: DatabaseEngine? get() = null

    /**
     * [identifier] quoted as this database's engine quotes a table or column name, so a reserved word
     * such as `order` is taken as a name: backticks on MySQL, MariaDB and SQLite, double quotes elsewhere.
     * On SQLite a quoted name that matches no column is an error, never a string. For names in SQL given
     * to [connection]; values go in as parameters, never quoted into the text.
     *
     * Throws [IllegalArgumentException] when [identifier] is not a plain identifier: ASCII letters,
     * digits and underscores, starting with a letter or underscore, at most 63 characters.
     */
    public fun quote(identifier: String): String {
        EntitySchema.identifier(identifier, "identifier")
        val mark = when (engine) {
            DatabaseEngine.MYSQL, DatabaseEngine.MARIADB, DatabaseEngine.SQLITE -> '`'
            DatabaseEngine.POSTGRESQL, null -> '"'
        }
        return DriverSupport.quote(identifier, mark)
    }

    /**
     * A repository of [entity] rows in [table], keyed by the property marked [Id], whose type [id]
     * serialises. The table is created when missing and given a column for each property it lacks
     * ([SchemaMode.EVOLVE]); nothing is ever dropped or retyped, and what cannot be migrated is
     * reported to the database's `onFailure` as [DatabaseFailure.SchemaDrift]. A table with rows that
     * lacks a property with no default is refused with [DatabaseFailure.SchemaRefused], changing
     * nothing, since no row could be read once the column was added.
     *
     * Open repositories before a [transaction] that uses them. MySQL and MariaDB commit a transaction
     * when a schema changes, so there one opened inside a transaction is refused with
     * [DatabaseFailure.SchemaRefused] when its table needs any change, and the transaction rolls back.
     *
     * Throws [IllegalArgumentException] when [entity] cannot be stored: it is not a class, has a
     * property that is not a boolean, number, character, string, enum or a value class over one of
     * those, has a name that is not a plain identifier, or does not have exactly one [Id] property of
     * [id]'s type. Fails with [DatabaseFailure] when the table cannot be read or changed.
     */
    public suspend fun <T : Any, K : Any> repository(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
    ): SculkResult<Repository<T, K>>

    /**
     * [repository] with [options]: the indexes its table declares, how it treats a table that differs
     * from [entity] ([SchemaMode]), and the column each property is stored in ([ColumnNaming]).
     *
     * Each declared index the table lacks is created, under a name derived from the table and its
     * properties; one already there is left as it is, and an index no longer declared is never dropped.
     * On MySQL and MariaDB a text column the table already has as unbounded `TEXT` is changed to
     * `VARCHAR(255)` before an index over it is created; one holding longer values, or with a default,
     * is refused naming the change to make by hand.
     *
     * The whole change is planned before any of it runs, and when any part of it would be refused,
     * none runs and the repository fails with [DatabaseFailure.SchemaRefused] listing every reason; a
     * unique index over rows that already repeat fails with [DatabaseFailure.ConstraintViolated], also
     * before anything runs. On engines whose schema changes roll back (PostgreSQL and SQLite) the plan
     * runs in one transaction, so a failure part-way leaves the table as it was. MySQL and MariaDB
     * commit each schema change on its own, so a failure there part-way, such as a lost connection,
     * leaves the steps before it applied; opening the repository again finishes the plan.
     *
     * Throws [IllegalArgumentException] as [repository] does; for an index over a property the entity
     * lacks, over the key alone, over more text properties than [TableIndex.MAX_TEXT_PROPERTIES], wider
     * than [TableIndex.MAX_KEY_BYTES], or declared twice; and when [ColumnNaming] gives a name that is
     * not a plain identifier or two that differ only in case. A [Database] that cannot honour [options]
     * fails with [studio.sculk.SculkFailure.UnsupportedCapability].
     */
    public suspend fun <T : Any, K : Any> repository(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
        options: RepositoryOptions,
    ): SculkResult<Repository<T, K>> = when {
        options.schema != SchemaMode.EVOLVE || options.columnNames !== ColumnNaming.PROPERTY ->
            SculkFailure.UnsupportedCapability("repository options", "$this supports only the default schema mode and column names")

        options.indexes.isNotEmpty() -> SculkFailure.UnsupportedCapability("table indexes", "$this does not create indexes")

        else -> repository(entity, id, table)
    }

    /**
     * What [repository] with [options] would do to [table], without doing it: the statements it would
     * run, the drift it would report and why it would refuse. Reads only the table's metadata and, when
     * the plan depends on them, whether it has rows and whether a unique index would repeat values.
     *
     * Throws [IllegalArgumentException] as [repository] does. Fails with [DatabaseFailure] when the
     * table cannot be read.
     */
    public suspend fun <T : Any, K : Any> plan(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
        options: RepositoryOptions = RepositoryOptions.DEFAULT,
    ): SculkResult<SchemaPlan> = SculkFailure.UnsupportedCapability("schema plans", "$this does not plan schema changes")

    /**
     * The table named [table] as the engine reports it through JDBC metadata: its columns, types,
     * nullability, primary key and indexes; null when there is no such table. Reads only metadata and
     * changes nothing, so it is safe on a table another program owns. The name is matched as given,
     * then in lower and in upper case, as engines fold unquoted names differently.
     *
     * Throws [IllegalArgumentException] when [table] is blank. Fails with [DatabaseFailure] when the
     * metadata cannot be read.
     */
    public suspend fun inspect(table: String): SculkResult<TableShape?> =
        SculkFailure.UnsupportedCapability("table inspection", "$this does not inspect tables")

    /**
     * Whether a table named [table] exists, matched as [inspect] matches it. Reads only metadata.
     *
     * Throws [IllegalArgumentException] when [table] is blank. Fails with [DatabaseFailure] when the
     * metadata cannot be read.
     */
    public suspend fun tableExists(table: String): SculkResult<Boolean> = inspect(table).map { it != null }

    /**
     * How many rows [table] holds, any table, whether a repository maps it or not. Inside [transaction]
     * it counts what the transaction sees.
     *
     * Throws [IllegalArgumentException] when [table] is not a plain identifier, as [quote] does. Fails
     * with [DatabaseFailure.QueryFailed] when there is no such table.
     */
    public suspend fun rowCount(table: String): SculkResult<Long> =
        SculkFailure.UnsupportedCapability("row counts", "$this does not count the rows of a table by name")

    /**
     * Renames each table of [renames], from its first name to its second, in order, all or none: on
     * SQLite and PostgreSQL in one transaction, on MySQL and MariaDB in one `RENAME TABLE`. A chain,
     * such as `"a" to "spare", "b" to "a", "spare" to "b"`, swaps two tables. Rows, columns and indexes
     * move with each table. An index named as [TableIndex] names it after the old table is renamed after
     * the new one, so a repository opened on the old name can create its own; on SQLite and PostgreSQL,
     * where every index name of a schema is unique, it could not otherwise. A repository opened before
     * names the old table; open it again.
     *
     * Fails with [studio.sculk.SculkFailure.InvalidInput], renaming nothing, when a table to rename does
     * not exist or a new name is taken when its turn comes, and with [DatabaseFailure] when the engine
     * refuses. Throws [IllegalArgumentException] for no renames, a name that is not a plain identifier,
     * or a table renamed to its own name; and [IllegalStateException] inside [transaction] on MySQL and
     * MariaDB, whose schema changes commit the transaction.
     */
    public suspend fun renameTables(vararg renames: Pair<String, String>): SculkResult<Unit> =
        SculkFailure.UnsupportedCapability("table renames", "$this does not rename tables")

    /**
     * Runs [block] in one transaction: every repository of this database called inside it, from any
     * context, uses the transaction's connection. [block] itself runs in the caller's context.
     *
     * Commits when [block] returns and no operation inside it failed. Rolls back, and returns the
     * failure, when an operation inside it failed or was refused (even if [block] carried on), when [block] throws,
     * or when the commit fails; a [studio.sculk.SculkFailureException] thrown by
     * [studio.sculk.getOrThrow] becomes its own failure. Rolls back and rethrows when the caller is
     * cancelled or [block] ends in an [Error]. A transaction started inside another on the same
     * database joins it; one that failed, or was cancelled part-way, fails the one it joined.
     *
     * What it returns is what the database holds: once the commit succeeded the result is a success,
     * even for a caller cancelled meanwhile, and a commit whose outcome the driver could not tell, such
     * as one cut off by a lost connection, is a [DatabaseFailure.QueryFailed] and is never retried.
     *
     * Holds one connection until it ends; with a pool of one, as on SQLite, a repository call from a
     * coroutine outside the transaction waits until it ends.
     *
     * [options] set the isolation, read-only, a timeout and retries ([TransactionOptions]). A
     * transaction started inside another joins it and keeps the outer one's options; a conflict inside
     * it fails the outer transaction, which retries only if the outer options say so.
     *
     * Isolation is the engine's default unless [options] say otherwise, and none of the defaults stops a lost update on its own: MySQL and
     * MariaDB give REPEATABLE READ and PostgreSQL READ COMMITTED, so two transactions that both read a
     * balance of 100 and both write back 40 both commit. MariaDB 11.6.2 and later instead fails the
     * second with [DatabaseFailure.Conflict]: with its `innodb_snapshot_isolation`, a transaction that
     * has read anything cannot change a row committed since. On a row many transactions change at once,
     * such as a shared counter, that can use up every retry, so use [Isolation.READ_COMMITTED] there.
     * Only SQLite runs transactions one at a time
     * (each takes the write lock when it begins). For balances, stock and anything else spent, change
     * the value in the engine with a guard, a compare-and-set:
     * `accounts.update((id eq player) and (balance ge price), balance minus price)` returns 1 for the
     * one spend that succeeded and 0 for the rest. To read, decide and then write, lock the rows first
     * with [Query.forUpdate] inside the transaction. Never [Repository.upsert] a row read earlier: it
     * writes every column back and undoes whatever changed them in between.
     */
    public suspend fun <R> transaction(options: TransactionOptions, block: suspend () -> R): SculkResult<R>

    /** [transaction] with [TransactionOptions.DEFAULT]: the engine's isolation, no timeout and no retry. */
    public suspend fun <R> transaction(block: suspend () -> R): SculkResult<R> = transaction(TransactionOptions.DEFAULT, block)

    /**
     * Runs [block] with a JDBC connection, for SQL a repository cannot express. Inside a [transaction]
     * it is the transaction's connection, and a failure rolls the transaction back; outside one each
     * statement commits on its own, and once the block has a connection it runs to the end even if the
     * caller is cancelled. [block] runs on the database's threads, never the caller's, and must not
     * suspend or wait for other database calls.
     *
     * The connection is lent: closing it, changing its transaction or settings (`commit`, `rollback`
     * without a savepoint, `setAutoCommit`, `setReadOnly`, `setTransactionIsolation`, `setSchema` and
     * the like) and `unwrap` throw [java.sql.SQLException], and it and every statement and result set
     * made from it refuse every call once the block returns, so keeping one past the block cannot reach
     * the pooled connection. Each statement made from it starts with [DatabaseSettings.queryTimeout].
     * Values go in as parameters of a prepared statement, never into the SQL text.
     *
     * An [java.sql.SQLException] from the block becomes the failure its dialect names, as for
     * repositories; anything else it throws becomes [DatabaseFailure.QueryFailed].
     */
    public suspend fun <R> connection(block: (Connection) -> R): SculkResult<R>

    /** The pool's connections, waiters and counters now; after [close], every connection reads as gone. */
    public fun stats(): DatabaseStats

    /**
     * Applies each of [scripts] not yet recorded in the [history] table, in version order, and records
     * it with its checksum; the table is created when missing. Each script and its record commit
     * together. Call it once at startup, before the repositories whose tables the scripts change.
     *
     * Two servers starting on one database take turns through the engine's lock (`GET_LOCK` on MySQL
     * and MariaDB, an advisory lock on PostgreSQL, the one writer on SQLite), waiting up to two
     * minutes, then fail with [studio.sculk.SculkFailure.Timeout]. Fails with
     * [DatabaseFailure.MigrationRefused], running nothing, when an applied script was edited or is
     * missing, a new script is older than one applied, or a script failed earlier on MySQL or
     * MariaDB, whose schema changes cannot roll back. Fails with [DatabaseFailure.QueryFailed] when a
     * script fails; the scripts before it stay applied.
     *
     * Throws [IllegalArgumentException] when two scripts share a version or [history] is not a plain
     * identifier, and [IllegalStateException] when called inside [transaction].
     */
    public suspend fun migrate(scripts: List<MigrationScript>, history: String = "sculk_schema_history"): SculkResult<MigrationReport>

    /** [connection] for Java: runs in [scope] and completes the future with its result; cancelling the future cancels the call. */
    public fun <R> connectionAsync(scope: SculkScope, block: Function<Connection, R>): CompletableFuture<SculkResult<R>> =
        scope.future { connection { block.apply(it) } }

    /** [migrate] into the default history table, for Java, as [connectionAsync] runs [connection]. */
    public fun migrateAsync(scope: SculkScope, scripts: List<MigrationScript>): CompletableFuture<SculkResult<MigrationReport>> =
        scope.future { migrate(scripts) }

    /** [migrate] for Java, as [connectionAsync] runs [connection]. */
    public fun migrateAsync(
        scope: SculkScope,
        scripts: List<MigrationScript>,
        history: String,
    ): CompletableFuture<SculkResult<MigrationReport>> = scope.future { migrate(scripts, history) }

    @SculkExperimental
    public companion object {
        /**
         * Opens a pool for [settings] owned by [scope], and checks it can connect: the database closes
         * with the scope at the latest, and may be closed earlier. [onFailure] receives every schema
         * change a repository could not make, such as a rename or a type change, as
         * [DatabaseFailure.SchemaDrift], and a pool still closing after five seconds as a
         * [studio.sculk.SculkFailure.Timeout]; by default the scope's [SculkScope.failures] logs them.
         *
         * Fails with [studio.sculk.SculkFailure.MissingIntegration] when the driver is not on the
         * classpath, and with [DatabaseFailure.ConnectionFailed] when the database cannot be reached.
         * Throws [IllegalStateException] when [scope] is already closed.
         */
        public suspend fun open(
            scope: SculkScope,
            settings: DatabaseSettings,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<Database> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a database opened in it would never close." }
            return JdbcDatabase.open(settings, scope.resources, onFailure)
        }

        /** [open] for Java: runs in [scope] and completes the future with the database or why it could not open. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            settings: DatabaseSettings,
            onFailure: FailureReporter = scope.failures,
        ): CompletableFuture<SculkResult<Database>> = scope.future { open(scope, settings, onFailure) }
    }
}

/** [Database.repository] with the serializers of [T] and [K]. */
@SculkExperimental
public suspend inline fun <reified T : Any, reified K : Any> Database.repository(table: String): SculkResult<Repository<T, K>> =
    repository(serializer<T>(), serializer<K>(), table)

/**
 * [Database.repository] with the serializers of [T] and [K] and [options]:
 * `database.repository<VotePlayer, String>("vote_players", RepositoryOptions(schema = SchemaMode.STRICT))`.
 */
@SculkExperimental
public suspend inline fun <reified T : Any, reified K : Any> Database.repository(
    table: String,
    options: RepositoryOptions,
): SculkResult<Repository<T, K>> = repository(serializer<T>(), serializer<K>(), table, options)

/** [Database.plan] with the serializers of [T] and [K]. */
@SculkExperimental
public suspend inline fun <reified T : Any, reified K : Any> Database.plan(
    table: String,
    options: RepositoryOptions = RepositoryOptions.DEFAULT,
): SculkResult<SchemaPlan> = plan(serializer<T>(), serializer<K>(), table, options)
