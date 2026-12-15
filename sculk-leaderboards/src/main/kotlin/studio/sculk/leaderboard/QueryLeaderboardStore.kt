package studio.sculk.leaderboard

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.DriverSupport
import studio.sculk.flatMap
import studio.sculk.leaderboard.SqlLeaderboardStore.Engine
import studio.sculk.map
import java.math.BigDecimal
import java.math.BigInteger
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime

/** The plugin's table and columns a [QueryLeaderboardStore] ranks from, and the score a row must be above to rank. */
internal class QueryColumns(
    val table: String,
    val member: String,
    val score: String,
    val time: String?,
    val period: String?,
    val name: String? = null,
    val scoreAbove: Double? = null,
) {
    init {
        listOfNotNull(table, member, score, time, period, name).forEach { identifier ->
            require(IDENTIFIER.matches(identifier)) {
                "A table or column name is a plain SQL identifier of at most 63 characters, not '$identifier'."
            }
        }
        require(scoreAbove?.isFinite() != false) { "scoreAbove is a finite number, not $scoreAbove." }
    }

    private companion object {
        val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]{0,62}")
    }
}

/**
 * The statements a [QueryLeaderboardStore] runs on [engine], from quoted, validated names; every value is
 * a parameter, the period id first when there is a period column, then the score threshold when there is
 * one. A row with a null score, a score not above the threshold, or a null time when there is a time
 * column, is not ranked, so every statement agrees on who has an entry. [memberParameter] is how a member
 * is bound, a cast on PostgreSQL where the column is not text.
 */
internal class QuerySql(private val engine: Engine, private val columns: QueryColumns, private val memberParameter: String = "?") {
    private val table = quote(columns.table)
    private val member = quote(columns.member)
    private val score = quote(columns.score)
    private val time = columns.time?.let(::quote)
    private val name = columns.name?.let(::quote)
    private val ranked = listOfNotNull(
        columns.period?.let { "${quote(it)} = ?" },
        if (columns.scoreAbove != null) "$score > ?" else "$score IS NOT NULL",
        time?.let { "$it IS NOT NULL" },
    ).joinToString(" AND ")

    val hasTime: Boolean get() = time != null

    val hasName: Boolean get() = name != null

    /** A member's score, then its time when there is a time column. */
    val row: String = "SELECT $score${time?.let { ", $it" }.orEmpty()} FROM $table WHERE $ranked AND $member = $memberParameter"

    val size: String = "SELECT COUNT(*) FROM $table WHERE $ranked"

    /** The statements that rank rows by an order and a tie order. */
    inner class Ordering internal constructor(order: ScoreOrder, ties: TieOrder) {
        private val highest = order == ScoreOrder.HIGHEST_FIRST
        private val direction = if (highest) "DESC" else "ASC"
        private val above = if (highest) ">" else "<"
        private val latest = ties == TieOrder.LATEST_FIRST
        val byTime: Boolean = ties != TieOrder.KEY

        /**
         * How many ranked rows rank above a member: binds score, score, then time, time when [byTime], then
         * member twice, as one whose score changed since it was read never ranks above itself.
         */
        val position: String = run {
            val keyAbove = "$member $above $memberParameter"
            val tied = if (byTime) "($time ${if (latest) ">" else "<"} ? OR ($time = ? AND $keyAbove))" else keyAbove
            "SELECT COUNT(*) FROM $table WHERE $ranked AND ($score $above ? OR ($score = ? AND $tied)) " +
                "AND $member <> $memberParameter"
        }

        /**
         * Members, scores, names when there is a name column and times when [byTime], in rank order: binds the
         * count, then the offset.
         */
        val range: String = run {
            val sorted = listOfNotNull(
                "$score $direction",
                if (byTime) "$time ${if (latest) "DESC" else "ASC"}" else null,
                "$member $direction",
            ).joinToString(", ")
            val read = listOfNotNull(member, score, name, time.takeIf { byTime }).joinToString(", ")
            "SELECT $read FROM $table WHERE $ranked ORDER BY $sorted LIMIT ? OFFSET ?"
        }
    }

    /** The statements for [order] and [ties], or null when [ties] needs a time column this table lacks. */
    fun ordering(order: ScoreOrder, ties: TieOrder): Ordering? = if (ties != TieOrder.KEY && time == null) null else Ordering(order, ties)

    /**
     * [name] quoted for the engine, so it is matched exactly as written. SQLite takes backticks too: a
     * double-quoted name it cannot find would silently become a string literal.
     */
    private fun quote(name: String): String = DriverSupport.quote(name, if (engine == Engine.POSTGRES) '"' else '`')

    companion object {
        /** Reads no rows: checks that the table and every column exist. */
        fun probe(engine: Engine, columns: QueryColumns): String {
            val sql = QuerySql(engine, columns)
            val names = listOfNotNull(columns.member, columns.score, columns.time, columns.period, columns.name)
                .joinToString(", ", transform = sql::quote)
            return "SELECT $names FROM ${sql.table} WHERE 1 = 0"
        }
    }
}

/**
 * Ranks the rows of a table the plugin owns and never writes it; the plugin's index on period, score,
 * time and member serves the count and the range read.
 */
internal class QueryLeaderboardStore private constructor(
    private val database: Database,
    private val columns: QueryColumns,
    private val sql: QuerySql,
) : LeaderboardStore,
    ScoreLookup {
    /** The values a statement binds first for period [id], then the score threshold, or why this store has no such period. */
    private fun periodValues(id: String): SculkResult<List<Any>> = when {
        columns.period != null -> SculkResult.success(listOfNotNull(id, columns.scoreAbove))

        id == ALL_TIME -> SculkResult.success(listOfNotNull(columns.scoreAbove))

        else -> SculkFailure.UnsupportedCapability(
            "A periodic leaderboard over table ${columns.table}",
            "the store was opened without a period column, so the table holds one all-time board",
            hint = "Pass period = the column holding period ids, or open the board with LeaderboardPeriod.AllTime.",
        )
    }

    private fun ordering(order: ScoreOrder, ties: TieOrder): SculkResult<QuerySql.Ordering> =
        sql.ordering(order, ties)?.let { SculkResult.success(it) } ?: SculkFailure.UnsupportedCapability(
            "Ranking equal scores by time from table ${columns.table}",
            "the store was opened without a time column",
            hint = "Pass time = the column holding when each score last changed, or rank ties by TieOrder.KEY.",
        )

    private fun refused(): SculkFailure = SculkFailure.UnsupportedCapability(
        "Writing to a leaderboard read from table ${columns.table}",
        "LeaderboardStore.query only reads the plugin's own table",
        hint = "Change the plugin's own rows; the board reads them as they are.",
    )

    override suspend fun set(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Unit> = refused()

    override suspend fun best(
        board: String,
        period: String,
        member: String,
        score: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = refused()

    override suspend fun add(
        board: String,
        period: String,
        member: String,
        delta: Double,
        order: ScoreOrder,
        ties: TieOrder,
        at: Instant,
    ): SculkResult<Double> = refused()

    override suspend fun remove(board: String, period: String, member: String): SculkResult<Boolean> = refused()

    override suspend fun clear(board: String, period: String): SculkResult<Unit> = refused()

    // Old periods' rows are the plugin's to keep or delete; a board rolling over must still read.
    override suspend fun clearBefore(board: String, period: String): SculkResult<Unit> = SculkResult.success(Unit)

    override fun supports(ties: TieOrder): Boolean = ties == TieOrder.KEY || sql.hasTime

    override suspend fun score(board: String, period: String, member: String): SculkResult<Double?> =
        periodValues(period).flatMap { values ->
            database.connection { connection -> connection.row(values, member)?.score }
        }

    override suspend fun position(board: String, period: String, member: String, order: ScoreOrder, ties: TieOrder): SculkResult<Long?> =
        ranked(board, period, member, order, ties).map { it?.position }

    override suspend fun ranked(
        board: String,
        period: String,
        member: String,
        order: ScoreOrder,
        ties: TieOrder,
    ): SculkResult<RankedScore?> = ordering(order, ties).flatMap { ordering ->
        periodValues(period).flatMap { values ->
            database.connection { connection ->
                val row = connection.row(values, member) ?: return@connection null
                val times = if (ordering.byTime) listOf(row.time, row.time) else emptyList()
                connection.prepareStatement(ordering.position).use { statement ->
                    statement.bind(values + listOf(row.score, row.score) + times + member + member)
                    statement.executeQuery().use { rows -> RankedScore(if (rows.next()) rows.getLong(1) else 0L, row.score) }
                }
            }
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
        return ordering(order, ties).flatMap { ordering ->
            periodValues(period).flatMap { values ->
                database.connection { connection ->
                    connection.prepareStatement(ordering.range).use { statement ->
                        statement.bind(values + listOf(count, offset))
                        statement.executeQuery().use { rows ->
                            val timeColumn = if (sql.hasName) 4 else 3
                            buildList {
                                while (rows.next()) {
                                    val name = if (sql.hasName) rows.getString(3) else null
                                    val reachedAt = if (ordering.byTime) instantOf(rows.getObject(timeColumn)) else null
                                    add(StoredScore(rows.getString(1), rows.getDouble(2), name, reachedAt))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override suspend fun size(board: String, period: String): SculkResult<Long> = periodValues(period).flatMap { values ->
        database.connection { connection ->
            connection.prepareStatement(sql.size).use { statement ->
                statement.bind(values)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else 0L }
            }
        }
    }

    private class Row(val score: Double, val time: Any?)

    // The time column may be any type that sorts by time; only those that say which instant they are become one.
    private fun instantOf(time: Any?): Instant? = when (time) {
        is Long, is Int, is BigDecimal, is BigInteger -> Instant.ofEpochMilli((time as Number).toLong())
        is Timestamp -> time.toInstant()
        is Instant -> time
        is OffsetDateTime -> time.toInstant()
        else -> null
    }

    /** [member]'s ranked row in the period [values] select, or null when it has none. */
    private fun Connection.row(values: List<Any>, member: String): Row? = prepareStatement(sql.row).use { statement ->
        statement.bind(values + member)
        statement.executeQuery().use { rows ->
            if (rows.next()) Row(rows.getDouble(1), if (sql.hasTime) rows.getObject(2) else null) else null
        }
    }

    // A time is bound as the driver read it, so it compares in the column's own type.
    private fun PreparedStatement.bind(values: List<Any?>) {
        values.forEachIndexed { index, value ->
            when (value) {
                is String -> setString(index + 1, value)
                is Double -> setDouble(index + 1, value)
                is Int -> setInt(index + 1, value)
                is Long -> setLong(index + 1, value)
                else -> setObject(index + 1, value)
            }
        }
    }

    override fun toString(): String = "LeaderboardStore.query(${database.name}, ${columns.table})"

    companion object {
        private const val ALL_TIME = "all"
        private val TYPE_NAME = Regex("[a-z][a-z0-9_]{0,62}")

        suspend fun open(database: Database, columns: QueryColumns): SculkResult<LeaderboardStore> {
            val engine = when (val detected = SqlLeaderboardStore.detect(database, "Leaderboards read from a table")) {
                is SculkResult.Success -> detected.value
                is SculkFailure -> return detected
            }
            return database.connection { connection ->
                connection.prepareStatement(QuerySql.probe(engine, columns)).use { statement -> statement.executeQuery().close() }
                if (engine == Engine.POSTGRES) memberType(connection, columns) else null
            }.flatMap { memberType ->
                // PostgreSQL compares a text parameter with a uuid or numeric column only through a cast.
                val parameter = if (memberType != null && TYPE_NAME.matches(memberType)) "CAST(? AS $memberType)" else "?"
                SculkResult.success(QueryLeaderboardStore(database, columns, QuerySql(engine, columns, parameter)))
            }
        }

        /** The member column's type in the connection's own schema, lower case, or null when the metadata names none. */
        private fun memberType(connection: Connection, columns: QueryColumns): String? {
            val metadata = connection.metaData
            val table = DriverSupport.metadataPattern(metadata, columns.table)
            val member = DriverSupport.metadataPattern(metadata, columns.member)
            return metadata.getColumns(connection.catalog, connection.schema, table, member).use { rows ->
                if (rows.next()) rows.getString("TYPE_NAME").lowercase() else null
            }
        }
    }
}
