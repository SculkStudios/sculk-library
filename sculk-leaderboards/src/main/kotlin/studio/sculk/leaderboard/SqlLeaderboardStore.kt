package studio.sculk.leaderboard

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.flatMap
import studio.sculk.map
import java.sql.Connection
import java.sql.PreparedStatement

/**
 * One table for every board: a row per board, period and member, keyed by all three, and an index on
 * board, period, score and member, so a position is one indexed count and a page one indexed range read.
 * Values are always statement parameters; the table name is checked to be a plain identifier.
 */
internal class SqlLeaderboardStore private constructor(
    private val database: Database,
    private val table: String,
    private val engine: Engine,
) : LeaderboardStore {
    /** The SQL the four engines disagree about. */
    internal enum class Engine(val upsert: String, val existing: String, val incoming: String) {
        SQLITE("ON CONFLICT (board, period, member) DO UPDATE SET", "%s.score", "excluded.score"),
        POSTGRES("ON CONFLICT (board, period, member) DO UPDATE SET", "%s.score", "excluded.score"),
        MYSQL("ON DUPLICATE KEY UPDATE", "score", "VALUES(score)"),
    }

    private val existing = engine.existing.format(table)

    private fun insert(assignment: String): String =
        "INSERT INTO $table (board, period, member, score) VALUES (?, ?, ?, ?) ${engine.upsert} score = $assignment"

    private val setSql = insert(engine.incoming)
    private val addSql = insert("$existing + ${engine.incoming}")
    private val highestSql = insert("CASE WHEN ${engine.incoming} > $existing THEN ${engine.incoming} ELSE $existing END")
    private val lowestSql = insert("CASE WHEN ${engine.incoming} < $existing THEN ${engine.incoming} ELSE $existing END")
    private val scoreSql = "SELECT score FROM $table WHERE board = ? AND period = ? AND member = ?"
    private val inPeriod = "FROM $table WHERE board = ? AND period = ?"
    private val aboveDescending = "SELECT COUNT(*) $inPeriod AND (score > ? OR (score = ? AND member > ?))"
    private val aboveAscending = "SELECT COUNT(*) $inPeriod AND (score < ? OR (score = ? AND member < ?))"
    private val descending = "SELECT member, score $inPeriod ORDER BY score DESC, member DESC LIMIT ? OFFSET ?"
    private val ascending = "SELECT member, score $inPeriod ORDER BY score ASC, member ASC LIMIT ? OFFSET ?"

    override suspend fun set(board: String, period: String, member: String, score: Double): SculkResult<Unit> =
        database.connection { connection -> connection.write(setSql, board, period, member, score) }.flatMap { SculkResult.success(Unit) }

    override suspend fun best(board: String, period: String, member: String, score: Double, order: ScoreOrder): SculkResult<Double> =
        writeAndRead(if (order == ScoreOrder.HIGHEST_FIRST) highestSql else lowestSql, board, period, member, score)

    override suspend fun add(board: String, period: String, member: String, delta: Double): SculkResult<Double> =
        writeAndRead(addSql, board, period, member, delta)

    // The write and the read share a transaction, so the score returned is the one this write left.
    private suspend fun writeAndRead(sql: String, board: String, period: String, member: String, value: Double): SculkResult<Double> =
        database.transaction {
            database.connection { connection ->
                connection.write(sql, board, period, member, value)
                checkNotNull(connection.readScore(board, period, member)) { "The row just written to $table is missing." }
            }
        }.flatMap { it }

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> =
        database.connection { connection -> connection.readScore(board, period, member) }

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder): SculkResult<Long?> =
        database.connection { connection ->
            val score = connection.readScore(board, period, member) ?: return@connection null
            val sql = if (order == ScoreOrder.HIGHEST_FIRST) aboveDescending else aboveAscending
            connection.prepareStatement(sql).use { statement ->
                statement.bind(board, period, score, score, member)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }

    override suspend fun range(board: String, period: String, order: ScoreOrder, offset: Long, count: Int): SculkResult<List<StoredScore>> {
        if (count <= 0) return SculkResult.success(emptyList())
        return database.connection { connection ->
            connection.prepareStatement(if (order == ScoreOrder.HIGHEST_FIRST) descending else ascending).use { statement ->
                statement.bind(board, period, count, offset)
                statement.executeQuery().use { rows ->
                    buildList { while (rows.next()) add(StoredScore(rows.getString(1), rows.getDouble(2))) }
                }
            }
        }
    }

    override suspend fun size(board: String, period: String): SculkResult<Long> = database.connection { connection ->
        connection.prepareStatement("SELECT COUNT(*) FROM $table WHERE board = ? AND period = ?").use { statement ->
            statement.bind(board, period)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
        }
    }

    override suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean> = database.connection { connection ->
        connection.write("DELETE FROM $table WHERE board = ? AND period = ? AND member = ?", board, period, member) > 0
    }

    override suspend fun clear(board: String, period: String): SculkResult<Unit> =
        database.connection { connection -> connection.write("DELETE FROM $table WHERE board = ? AND period = ?", board, period) }.map { }

    override suspend fun clearBefore(board: String, period: String): SculkResult<Unit> =
        database.connection { connection -> connection.write("DELETE FROM $table WHERE board = ? AND period < ?", board, period) }.map { }

    private fun Connection.readScore(board: String, period: String, member: String): Double? = prepareStatement(scoreSql).use { statement ->
        statement.bind(board, period, member)
        statement.executeQuery().use { rows -> if (rows.next()) rows.getDouble(1) else null }
    }

    private fun Connection.write(sql: String, vararg values: Any): Int = prepareStatement(sql).use { statement ->
        statement.bind(*values)
        statement.executeUpdate()
    }

    private fun PreparedStatement.bind(vararg values: Any) {
        values.forEachIndexed { index, value ->
            when (value) {
                is String -> setString(index + 1, value)
                is Double -> setDouble(index + 1, value)
                is Int -> setInt(index + 1, value)
                is Long -> setLong(index + 1, value)
                else -> throw IllegalArgumentException("Cannot bind ${value::class.simpleName}.")
            }
        }
    }

    override fun toString(): String = "LeaderboardStore.sql(${database.name}, $table)"

    companion object {
        private val IDENTIFIER = Regex("[a-z_][a-z0-9_]{0,62}")

        suspend fun open(database: Database, table: String): SculkResult<LeaderboardStore> {
            require(IDENTIFIER.matches(table)) { "A leaderboard table is a lower-case identifier of at most 63 characters, not '$table'." }
            val product = when (val read = database.connection { it.metaData.databaseProductName }) {
                is SculkResult.Success -> read.value
                is SculkFailure -> return read
            }
            val engine = when {
                product.contains("SQLite", ignoreCase = true) -> Engine.SQLITE

                product.contains("PostgreSQL", ignoreCase = true) -> Engine.POSTGRES

                product.contains("MySQL", ignoreCase = true) || product.contains("MariaDB", ignoreCase = true) -> Engine.MYSQL

                else -> return SculkFailure.UnsupportedCapability(
                    "SQL leaderboards",
                    "$product is not SQLite, MySQL, MariaDB or PostgreSQL",
                )
            }
            return database.connection { connection -> createSchema(connection, table, engine) }
                .flatMap { SculkResult.success(SqlLeaderboardStore(database, table, engine)) }
        }

        // Members order byte by byte on every engine, as Valkey orders them, so ties rank alike on each backend.
        private fun createSchema(connection: Connection, table: String, engine: Engine) {
            val member = when (engine) {
                Engine.POSTGRES -> "VARCHAR(128) COLLATE \"C\" NOT NULL"
                else -> "VARCHAR(128) NOT NULL"
            }
            val options = if (engine == Engine.MYSQL) " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin" else ""
            connection.createStatement().use { statement ->
                statement.execute(
                    "CREATE TABLE IF NOT EXISTS $table (board VARCHAR(48) NOT NULL, period VARCHAR(16) NOT NULL, member $member, " +
                        "score DOUBLE PRECISION NOT NULL, PRIMARY KEY (board, period, member))$options",
                )
            }
            val index = "${table}_rank"
            // MySQL has no CREATE INDEX IF NOT EXISTS, so every engine looks first.
            val exists = connection.metaData.getIndexInfo(null, null, table, false, false).use { rows ->
                generateSequence { if (rows.next()) rows.getString("INDEX_NAME") else null }.any { it.equals(index, ignoreCase = true) }
            }
            if (!exists) {
                connection.createStatement().use { it.execute("CREATE INDEX $index ON $table (board, period, score, member)") }
            }
        }
    }
}
