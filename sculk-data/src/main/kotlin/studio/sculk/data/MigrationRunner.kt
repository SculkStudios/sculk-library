package studio.sculk.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.time.SculkClock
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration.Companion.minutes

/** One applied, or on engines without transactional DDL failed, script in the history table. */
@Serializable
internal class HistoryRow(
    @Id val version: Int,
    val description: String,
    val checksum: String,
    @SerialName("installed_by") val installedBy: String?,
    @SerialName("installed_on") val installedOn: Long,
    @SerialName("execution_ms") val executionMillis: Long,
    val success: Boolean,
)

/** Decides which scripts run, from the scripts given and the history recorded; the engines and the fake share it. */
internal object MigrationPlan {
    val LOCK_WAIT = 2.minutes

    /** The history table's schema. Throws [IllegalArgumentException] for a [table] that is not a plain identifier. */
    fun schema(table: String): EntitySchema<HistoryRow> = EntitySchema.of(HistoryRow.serializer(), Int.serializer(), table)

    /** Throws [IllegalArgumentException] when two scripts share a version. */
    fun checkScripts(scripts: List<MigrationScript>) {
        val duplicate = scripts.groupBy { it.version }.values.firstOrNull { it.size > 1 }
        require(duplicate == null) { "Migration scripts share version ${duplicate?.first()?.version}: $duplicate." }
    }

    /** The scripts still to run, in version order, or why the history and the scripts disagree. */
    fun pending(
        database: String,
        table: String,
        scripts: List<MigrationScript>,
        history: List<HistoryRow>,
    ): SculkResult<List<MigrationScript>> {
        val byVersion = scripts.associateBy { it.version }
        for (row in history.sortedBy { it.version }) {
            val script = byVersion[row.version]
            when {
                !row.success -> return DatabaseFailure.MigrationRefused(
                    database,
                    row.version,
                    "migration ${row.version} (${row.description}) failed part-way and may be partly applied",
                    "Repair the schema by hand, delete the row for version ${row.version} from $table, and start again.",
                )

                script == null -> return DatabaseFailure.MigrationRefused(
                    database,
                    row.version,
                    "migration ${row.version} (${row.description}) is applied but this plugin has no such script, " +
                        "so a newer version of the plugin has used this database",
                    "Run the plugin version that applied it, or restore a backup taken before it.",
                )

                script.checksum != row.checksum -> return DatabaseFailure.MigrationRefused(
                    database,
                    row.version,
                    "migration ${row.version} (${row.description}) was edited after it was applied",
                    "Restore the script as it was applied, and put the change in a new script with a higher version.",
                )
            }
        }
        val latest = history.maxOfOrNull { it.version } ?: 0
        val pending = scripts.filter { script -> history.none { it.version == script.version } }.sortedBy { it.version }
        pending.firstOrNull { it.version < latest }?.let { script ->
            return DatabaseFailure.MigrationRefused(
                database,
                script.version,
                "migration ${script.version} (${script.description}) is new but older than version $latest, which is applied",
                "Give it a version above $latest.",
            )
        }
        return SculkResult.success(pending)
    }
}

/**
 * Runs versioned scripts on one connection, which it holds throughout: takes the engine's migration
 * lock, creates the history table, checks the history against the scripts, then applies each pending
 * script and its history row in one transaction.
 */
internal class MigrationRunner(
    private val dialect: Dialect,
    private val database: String,
    private val table: String,
    private val clock: SculkClock = SculkClock.SYSTEM,
) {
    private val schema = MigrationPlan.schema(table)
    private val statements = Statements(dialect, schema)
    private val lockName = "sculk-migrations/$table"

    /** Applies [scripts]; [discard] removes a connection whose lock could not be released from the pool. */
    fun run(connection: Connection, scripts: List<MigrationScript>, discard: (Connection) -> Unit): SculkResult<MigrationReport> {
        if (!dialect.lockMigrations(connection, lockName, MigrationPlan.LOCK_WAIT)) {
            return SculkFailure.Timeout(
                "Waiting for the migration lock of database $database",
                MigrationPlan.LOCK_WAIT,
                hint = "Another server is migrating this database; start this one when it has finished.",
            )
        }
        try {
            return locked(connection, scripts)
        } finally {
            try {
                dialect.unlockMigrations(connection, lockName)
            } catch (error: SQLException) {
                discard(connection)
            }
        }
    }

    private fun locked(connection: Connection, scripts: List<MigrationScript>): SculkResult<MigrationReport> {
        // The history table is Sculk's own and holds the lock's connection, so it evolves step by step outside a transaction.
        SchemaMigrator.migrate(connection, schema, statements, RepositoryOptions.DEFAULT, atomic = false)
        val history = history(connection)
        val pending = when (val planned = MigrationPlan.pending(database, table, scripts, history)) {
            is SculkResult.Success -> planned.value
            is SculkFailure -> return planned
        }
        val applied = mutableListOf<Int>()
        for (script in pending) {
            when (val outcome = apply(connection, script)) {
                is SculkResult.Success -> if (outcome.value) applied += script.version
                is SculkFailure -> return outcome
            }
        }
        val version = (history.map { it.version } + pending.map { it.version }).maxOrNull() ?: 0
        return SculkResult.success(MigrationReport(applied, version))
    }

    /** True when [script] ran, false when another process recorded it first. */
    private fun apply(connection: Connection, script: MigrationScript): SculkResult<Boolean> {
        val started = clock.monotonicNanos()
        connection.autoCommit = false
        try {
            // Another process may have applied it since the history was read, where the lock is not server-wide.
            if (recorded(connection, script.version)) {
                connection.rollback()
                return SculkResult.success(false)
            }
            script.statements.forEach { sql -> connection.createStatement().use { it.execute(sql) } }
            record(connection, script, started, success = true)
            connection.commit()
            return SculkResult.success(true)
        } catch (error: SQLException) {
            runCatching { connection.rollback() }.exceptionOrNull()?.let(error::addSuppressed)
            // Without transactional DDL the statements before the failure stay applied; the failed row stops the next run.
            if (!dialect.transactionalDdl) {
                runCatching {
                    connection.autoCommit = true
                    record(connection, script, started, success = false)
                }.exceptionOrNull()?.let(error::addSuppressed)
            }
            return DatabaseFailure.QueryFailed(database, "apply migration ${script.version} (${script.description})", error)
        } finally {
            runCatching { connection.autoCommit = true }
        }
    }

    private fun record(connection: Connection, script: MigrationScript, started: Long, success: Boolean) {
        val row = HistoryRow(
            version = script.version,
            description = script.description,
            checksum = script.checksum,
            installedBy = runCatching { connection.metaData.userName }.getOrNull(),
            installedOn = clock.now().toEpochMilli(),
            executionMillis = (clock.monotonicNanos() - started) / NANOS_PER_MILLI,
            success = success,
        )
        connection.prepareStatement(statements.insert).use { statement ->
            val values = schema.encode(row)
            schema.columns.forEach { column -> statement.bind(column.index + 1, column.type, values[column.index]) }
            statement.executeUpdate()
        }
    }

    private fun recorded(connection: Connection, version: Int): Boolean =
        connection.prepareStatement(statements.findById).use { statement ->
            statement.bind(1, ColumnType.INTEGER, version)
            statement.executeQuery().use { it.next() }
        }

    private fun history(connection: Connection): List<HistoryRow> = connection.prepareStatement(statements.findAll).use { statement ->
        statement.executeQuery().use { result -> buildList { while (result.next()) add(schema.decode(result.row(schema))) } }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
