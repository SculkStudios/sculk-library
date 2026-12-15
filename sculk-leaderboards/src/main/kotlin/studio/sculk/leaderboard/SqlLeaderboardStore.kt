package studio.sculk.leaderboard

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.MigrationScript
import studio.sculk.flatMap
import studio.sculk.map
import java.sql.Connection
import java.sql.PreparedStatement
import java.time.Instant

/**
 * One table for every board: a row per board, period and member, keyed by all three, with the member's
 * oriented tie ([tieOf]), and an index on board, period, score, tie and member, so a position is one
 * indexed count and a page one indexed range read whatever the tie order. Values are always statement
 * parameters; the table name is checked to be a plain identifier.
 */
internal class SqlLeaderboardStore private constructor(
    private val database: Database,
    private val table: String,
    private val engine: Engine,
) : LeaderboardStore,
    ScoreLookup {
    /** The SQL the four engines disagree about. */
    internal enum class Engine(val upsert: String, val existing: String, val incoming: String, val rowValues: Boolean) {
        SQLITE("ON CONFLICT (board, period, member) DO UPDATE SET", "%s.%s", "excluded.%s", rowValues = true),
        POSTGRES("ON CONFLICT (board, period, member) DO UPDATE SET", "%s.%s", "excluded.%s", rowValues = true),

        // MySQL and MariaDB range-scan an expanded OR, not a row comparison.
        MYSQL("ON DUPLICATE KEY UPDATE", "%2\$s", "VALUES(%s)", rowValues = false),
    }

    /** The statements the store runs on [engine]; every value is a parameter. */
    internal class Statements(private val table: String, private val engine: Engine) {
        private val held = engine.existing.format(table, "score")
        private val given = engine.incoming.format("score")
        private val heldTie = engine.existing.format(table, "tie")
        private val givenTie = engine.incoming.format("tie")
        private val inPeriod = "FROM $table WHERE board = ? AND period = ?"

        // The tie is assigned first: MySQL evaluates assignments in order, so it must still see the old score.
        private fun insert(newScore: String): String =
            "INSERT INTO $table (board, period, member, score, tie) VALUES (?, ?, ?, ?, ?) ${engine.upsert} " +
                "tie = CASE WHEN $newScore = $held THEN $heldTie ELSE $givenTie END, score = $newScore"

        private fun above(than: String): String = if (engine.rowValues) {
            "(score, tie, member) $than (?, ?, ?)"
        } else {
            "(score $than ? OR (score = ? AND (tie $than ? OR (tie = ? AND member $than ?))))"
        }

        val set = insert(given)
        val add = insert("$held + $given")
        val highest = insert("CASE WHEN $given > $held THEN $given ELSE $held END")
        val lowest = insert("CASE WHEN $given < $held THEN $given ELSE $held END")
        val score = "SELECT score, tie FROM $table WHERE board = ? AND period = ? AND member = ?"

        /**
         * Binds board and period, then score, tie and member; on MySQL and MariaDB score and tie twice each;
         * then member again: one whose score changed since it was read never ranks above itself.
         */
        val aboveDescending = "SELECT COUNT(*) $inPeriod AND ${above(">")} AND member <> ?"
        val aboveAscending = "SELECT COUNT(*) $inPeriod AND ${above("<")} AND member <> ?"
        val descending = "SELECT member, score, tie $inPeriod ORDER BY score DESC, tie DESC, member DESC LIMIT ? OFFSET ?"
        val ascending = "SELECT member, score, tie $inPeriod ORDER BY score ASC, tie ASC, member ASC LIMIT ? OFFSET ?"
    }

    private val sql = Statements(table, engine)

    override suspend fun set(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Unit> = database.connection { connection ->
        connection.write(sql.set, board, period, member, score, tieOf(order, ties, at))
    }.flatMap { SculkResult.success(Unit) }

    override suspend fun best(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> {
        val statement = if (order == ScoreOrder.HIGHEST_FIRST) sql.highest else sql.lowest
        return writeAndRead(statement, board, period, member, score, tieOf(order, ties, at))
    }

    override suspend fun add(
        board: String,
        period: String,
        member: String,
        delta: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = writeAndRead(sql.add, board, period, member, delta, tieOf(order, ties, at))

    // The write and the read share a transaction, so the score returned is the one this write left.
    private suspend fun writeAndRead(
        sql: String,
        board: String,
        period: String,
        member: String,
        value: Double,
        tie: Long,
    ): SculkResult<Double> = database.transaction {
        database.connection { connection ->
            connection.write(sql, board, period, member, value, tie)
            checkNotNull(connection.read(board, period, member)) { "The row just written to $table is missing." }.first
        }
    }.flatMap { it }

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> =
        database.connection { connection -> connection.read(board, period, member)?.first }

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<Long?> =
        ranked(board, period, member, order, ties).map { it?.position }

    override suspend fun ranked(
        board: String,
        period: String,
        member: String,
        order: ScoreOrder,
        ties: TieOrder,
    ): SculkResult<RankedScore?> = database.connection { connection ->
        val (score, tie) = connection.read(board, period, member) ?: return@connection null
        val above = if (order == ScoreOrder.HIGHEST_FIRST) sql.aboveDescending else sql.aboveAscending
        connection.prepareStatement(above).use { statement ->
            if (engine.rowValues) {
                statement.bind(board, period, score, tie, member, member)
            } else {
                statement.bind(board, period, score, score, tie, tie, member, member)
            }
            statement.executeQuery().use { rows -> RankedScore(if (rows.next()) rows.getLong(1) else 0L, score) }
        }
    }

    override suspend fun range(
        board: String,
        period: String,
        order: ScoreOrder,
        ties: TieOrder,
        offset: Long,
        count: Int,
    ): SculkResult<List<StoredScore>> {
        if (count <= 0) return SculkResult.success(emptyList())
        return database.connection { connection ->
            connection.prepareStatement(if (order == ScoreOrder.HIGHEST_FIRST) sql.descending else sql.ascending).use { statement ->
                statement.bind(board, period, count, offset)
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            val reachedAt = reachedAtOf(order, ties, rows.getLong(3))
                            add(StoredScore(rows.getString(1), rows.getDouble(2), reachedAt = reachedAt))
                        }
                    }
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

    override fun supports(ties: TieOrder): Boolean = true

    /** [member]'s score and tie, or null when it has none. */
    private fun Connection.read(board: String, period: String, member: String): Pair<Double, Long>? =
        prepareStatement(sql.score).use { statement ->
            statement.bind(board, period, member)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getDouble(1) to rows.getLong(2) else null }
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
        private val IDENTIFIER = Regex("[a-z_][a-z0-9_]{0,47}")

        suspend fun open(database: Database, table: String): SculkResult<LeaderboardStore> {
            require(IDENTIFIER.matches(table)) { "A leaderboard table is a lower-case identifier of at most 48 characters, not '$table'." }
            val engine = when (val detected = detect(database, "SQL leaderboards")) {
                is SculkResult.Success -> detected.value
                is SculkFailure -> return detected
            }
            return database.migrate(migrations(table, engine), "${table}_history")
                .flatMap { SculkResult.success(SqlLeaderboardStore(database, table, engine)) }
        }

        /** The engine behind [database], or [SculkFailure.UnsupportedCapability] naming [capability] for one Sculk does not rank on. */
        suspend fun detect(database: Database, capability: String): SculkResult<Engine> {
            val product = when (val read = database.connection { it.metaData.databaseProductName }) {
                is SculkResult.Success -> read.value
                is SculkFailure -> return read
            }
            return when {
                product.contains("SQLite", ignoreCase = true) -> SculkResult.success(Engine.SQLITE)

                product.contains("PostgreSQL", ignoreCase = true) -> SculkResult.success(Engine.POSTGRES)

                product.contains("MySQL", ignoreCase = true) || product.contains("MariaDB", ignoreCase = true) ->
                    SculkResult.success(Engine.MYSQL)

                else -> SculkFailure.UnsupportedCapability(capability, "$product is not SQLite, MySQL, MariaDB or PostgreSQL")
            }
        }

        /**
         * The table's history. Applied scripts are checksummed, so their text never changes; a new shape
         * is a new version. Members order byte by byte on every engine, as Valkey orders them, so ties
         * rank alike on each backend.
         */
        fun migrations(table: String, engine: Engine): List<MigrationScript> {
            val index = "${table}_rank"
            val columns = "board VARCHAR(48) NOT NULL, period VARCHAR(16) NOT NULL"
            val primaryKey = "PRIMARY KEY (board, period, member)"
            return when (engine) {
                Engine.MYSQL -> listOf(
                    MigrationScript(
                        1,
                        "Create the leaderboard table",
                        listOf(
                            "CREATE TABLE IF NOT EXISTS $table ($columns, member VARCHAR(128) NOT NULL, score DOUBLE PRECISION NOT NULL, " +
                                "$primaryKey, INDEX $index (board, period, score, member)) " +
                                "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin",
                        ),
                    ),
                    MigrationScript(
                        2,
                        "Rank equal scores by when they were reached",
                        listOf(
                            "ALTER TABLE $table ADD COLUMN tie BIGINT NOT NULL DEFAULT 0, DROP INDEX $index, " +
                                "ADD INDEX $index (board, period, score, tie, member)",
                        ),
                    ),
                )

                Engine.SQLITE, Engine.POSTGRES -> {
                    val member = if (engine == Engine.POSTGRES) "VARCHAR(128) COLLATE \"C\" NOT NULL" else "VARCHAR(128) NOT NULL"
                    listOf(
                        MigrationScript(
                            1,
                            "Create the leaderboard table",
                            listOf(
                                "CREATE TABLE IF NOT EXISTS $table ($columns, member $member, score DOUBLE PRECISION NOT NULL, $primaryKey)",
                                "CREATE INDEX IF NOT EXISTS $index ON $table (board, period, score, member)",
                            ),
                        ),
                        MigrationScript(
                            2,
                            "Rank equal scores by when they were reached",
                            listOf(
                                "ALTER TABLE $table ADD COLUMN tie BIGINT NOT NULL DEFAULT 0",
                                "DROP INDEX $index",
                                "CREATE INDEX $index ON $table (board, period, score, tie, member)",
                            ),
                        ),
                    )
                }
            }
        }
    }
}
