package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.util.UUID

@Serializable
data class SeasonPlayerV1(@Id val uuid: String, val name: String, val totalVotes: Long = 0)

@Serializable
data class SeasonPlayer(
    @Id val uuid: String,
    val name: String,
    val totalVotes: Long = 0,
    val seasonVotes: Long = 0,
    val motto: String = "it's \\ new",
    val vip: Boolean = false,
    val title: String = "Voter's pick",
    val bonus: Int? = null,
)

@Serializable
data class DailyVoter(@Id val uuid: String, val dailyKey: String = "", val dailyVotes: Int = 0, val bonus: Int? = null)

@Serializable
data class CodedVoter(@Id val id: String, val site: String, val votes: Int = 0, val code: String = "")

@Serializable
data class NumberRow(@Id val id: String, val value: Int = 0)

@Serializable
data class Defaults(
    @Id val id: String = "key",
    val required: Int,
    val count: Int = 5,
    val text: String = "x",
    val derived: Int = required + 1,
    val random: String = UUID.randomUUID().toString(),
    val rank: Rank = Rank.MODERATOR,
    val coins: Coins = Coins(3),
    val none: Int? = null,
    val some: Int? = 4,
)

class SchemaEvolutionTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val reported = mutableListOf<SculkFailure>()

    @AfterEach
    fun close() = scope.close()

    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun open(): Database =
        Database.open(scope, Sqlite.file(directory.resolve("data-${System.nanoTime()}.db"))) { reported += it }.getOrThrow()

    // SQLite and the fake must agree, so each scenario runs on both.
    private fun onEach(block: suspend (Database) -> Unit) = real {
        block(FakeDatabase())
        block(open())
    }

    private suspend fun Database.sql(vararg statements: String) {
        connection { connection -> connection.createStatement().use { statement -> statements.forEach(statement::executeUpdate) } }
            .getOrThrow()
    }

    private suspend fun Database.long(query: String): Long = connection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(query).use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }
    }.getOrThrow()

    private suspend fun Database.strings(query: String): List<String> = connection { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(query).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
        }
    }.getOrThrow()

    @Test
    fun `a property's default is found when it is a constant and left out when it varies or is the key`() {
        val schema = EntitySchema.of(serializer<Defaults>(), String.serializer(), "defaults")

        val defaults = schema.defaults.mapKeys { it.key.name }

        assertEquals(
            mapOf("count" to 5, "text" to "x", "rank" to "moderator", "coins" to 3L, "none" to null, "some" to 4),
            defaults,
        )
    }

    @Test
    fun `columns added to a table with rows give those rows the property's default, so an increment counts from it`() = real {
        val database = open()
        database.repository<SeasonPlayerV1, String>("players").getOrThrow()
            .insertAll(listOf(SeasonPlayerV1("a", "Alex", 4), SeasonPlayerV1("b", "Bo", 9))).getOrThrow()

        val players = database.repository<SeasonPlayer, String>("players").getOrThrow()

        assertEquals(1, players.update(field<String>("uuid") eq "a", field<Long>("seasonVotes") plus 1L).getOrThrow())
        assertEquals(SeasonPlayer("a", "Alex", 4, seasonVotes = 1), players.findById("a").getOrThrow())
        assertEquals(SeasonPlayer("b", "Bo", 9), players.findById("b").getOrThrow())
        assertEquals(0L, database.long("SELECT COUNT(*) FROM players WHERE seasonVotes IS NULL OR motto IS NULL OR vip IS NULL"))
        assertEquals(2L, database.long("SELECT COUNT(*) FROM players WHERE motto = 'it''s \\ new' AND title = 'Voter''s pick'"))
        val shape = checkNotNull(database.inspect("players").getOrThrow())
        assertFalse(checkNotNull(shape.column("seasonVotes")).isNullable)
        assertEquals("0", shape.column("seasonVotes")?.default)
        assertTrue(checkNotNull(shape.column("bonus")).isNullable)
        assertNull(shape.column("bonus")?.default)
    }

    @Test
    fun `nulls a column added before 6_2 still holds are filled with the default, as the plan shows`() = real {
        val database = open()
        database.sql(
            "CREATE TABLE players (uuid TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, totalVotes INTEGER NOT NULL, seasonVotes INTEGER)",
            "INSERT INTO players VALUES ('a', 'Alex', 4, NULL), ('b', 'Bo', 9, 2)",
        )

        val plan = database.plan<SeasonPlayerV1, String>("players").getOrThrow()
        val evolved = database.plan<SeasonPlayer, String>("players").getOrThrow()
        database.repository<SeasonPlayer, String>("players").getOrThrow()

        assertTrue(plan.isCurrent, plan.toString())
        // motto's default has a backslash, which no literal takes, so it is filled once added.
        val filled = listOf("motto", "vip", "title", "seasonVotes").map { ColumnFill(it, ColumnFill.Source.DEFAULT) }
        assertEquals(filled, evolved.filledColumns)
        assertTrue("""UPDATE `players` SET `seasonVotes` = ? WHERE `seasonVotes` IS NULL""" in evolved.statements, evolved.toString())
        assertFalse(evolved.isCurrent)
        assertEquals(0L, database.long("SELECT COUNT(*) FROM players WHERE seasonVotes IS NULL"))
        assertEquals(2L, database.long("SELECT seasonVotes FROM players WHERE uuid = 'b'"))
        assertTrue(database.plan<SeasonPlayer, String>("players").getOrThrow().isCurrent)
    }

    @Test
    fun `plus counts a null column as zero, on SQLite and on the fake`() = onEach { database ->
        val voters = database.repository<DailyVoter, String>("voters").getOrThrow()
        voters.insert(DailyVoter("a")).getOrThrow()

        voters.update(field<String>("uuid") eq "a", field<Int?>("bonus") plus 2).getOrThrow()
        voters.update(field<String>("uuid") eq "a", field<Int?>("bonus") minus 5).getOrThrow()

        assertEquals(-3, voters.findById("a").getOrThrow()?.bonus)
    }

    @Test
    fun `caseWhen rolls a period counter over in one statement, on SQLite and on the fake`() = onEach { database ->
        val voters = database.repository<DailyVoter, String>("voters").getOrThrow()
        voters.insertAll(listOf(DailyVoter("a", "d2", 3), DailyVoter("b", "d1", 5), DailyVoter("c", "d1", 7))).getOrThrow()
        val dailyKey = field<String>("dailyKey")
        val dailyVotes = field<Int>("dailyVotes")

        val counted = voters.update(
            field<String>("uuid") isIn listOf("a", "b"),
            caseWhen(dailyKey eq "d2", dailyVotes plus 1, dailyVotes setTo 1),
            dailyKey setTo "d2",
        ).getOrThrow()

        assertEquals(2, counted)
        assertEquals(
            listOf(DailyVoter("a", "d2", 4), DailyVoter("b", "d2", 1), DailyVoter("c", "d1", 7)),
            voters.findAll().getOrThrow().sortedBy { it.uuid },
        )
    }

    @Test
    fun `caseWhen refuses branches of two properties and a condition reading what an earlier assignment set`() = real {
        val voters = FakeDatabase().repository<DailyVoter, String>("voters").getOrThrow()
        val dailyKey = field<String>("dailyKey")
        val dailyVotes = field<Int>("dailyVotes")

        assertThrows<IllegalArgumentException> { caseWhen(dailyKey eq "d2", dailyVotes plus 1, dailyKey setTo "d2") }
        assertThrows<IllegalArgumentException> {
            voters.update(dailyVotes ge 0, dailyKey setTo "d2", caseWhen(dailyKey eq "d2", dailyVotes plus 1, dailyVotes setTo 1))
        }
        assertThrows<IllegalArgumentException> {
            voters.update(dailyVotes ge 0, caseWhen(dailyKey eq "d2", field<Int?>("dailyVotes") setTo null, dailyVotes setTo 1))
        }
        val bonus = field<Int?>("bonus")
        val readsLaterAssignment = caseWhen(bonus eq null, dailyVotes setTo 1, dailyVotes plus 1)
        assertEquals(0, voters.update(dailyVotes ge 0, readsLaterAssignment, bonus setTo 2).getOrThrow())
    }

    @Test
    fun `a declared index already there under another name is not created twice`() = real {
        val database = open()
        database.sql(
            "CREATE TABLE votes (id INTEGER NOT NULL PRIMARY KEY, player TEXT NOT NULL, site TEXT, votedAt INTEGER NOT NULL)",
            "CREATE INDEX idx_votes_player ON votes (player)",
            "CREATE UNIQUE INDEX legacy_votes_player_site ON votes (PLAYER, site)",
            "CREATE INDEX legacy_votes_site_player ON votes (site, player)",
            "CREATE INDEX legacy_votes_voted ON votes (votedAt)",
            "CREATE INDEX legacy_votes_site_voted ON votes (site, votedAt)",
        )
        val declared = RepositoryOptions(
            tableIndexes {
                index("player")
                unique("player", "site")
                index("site", "player")
                // The same columns, but one is not unique and the other is in another order.
                unique("votedAt")
                index("votedAt", "site")
            },
        )

        val plan = database.plan<Vote, Long>("votes", declared).getOrThrow()
        database.repository<Vote, Long>("votes", declared).getOrThrow()

        assertEquals(listOf("votes_votedAt_key", "votes_votedAt_site_idx"), plan.createdIndexes)
        val names = checkNotNull(database.inspect("votes").getOrThrow()).indexes.map { it.name }.toSet()
        assertEquals(
            setOf(
                "idx_votes_player",
                "legacy_votes_player_site",
                "legacy_votes_site_player",
                "legacy_votes_voted",
                "legacy_votes_site_voted",
                "votes_votedAt_key",
                "votes_votedAt_site_idx",
            ),
            names,
        )
        assertTrue(database.plan<Vote, Long>("votes", declared).getOrThrow().isCurrent)
    }

    @Test
    fun `a unique index over an added column every row would share is refused before anything changes`() = real {
        val database = open()
        database.repository<Voter, String>("voters").getOrThrow().insertAll(listOf(Voter("a", "x"), Voter("b", "y"))).getOrThrow()
        val before = database.inspect("voters").getOrThrow()

        val refused = database.repository<CodedVoter, String>("voters", RepositoryOptions(tableIndexes { unique("code") }))

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, refused)
        assertEquals(before, database.inspect("voters").getOrThrow())
        database.repository<CodedVoter, String>("voters", RepositoryOptions(tableIndexes { unique("site", "code") })).getOrThrow()
    }

    @Test
    fun `a column added beside old ones is a possible rename, told apart from a difference the table really has`() = real {
        val database = open()
        database.sql(
            "CREATE TABLE vote_players (playerUuid TEXT NOT NULL PRIMARY KEY, lastName TEXT NOT NULL, totalVotes INTEGER NOT NULL, " +
                "total_votes INTEGER, last_name TEXT)",
            "INSERT INTO vote_players VALUES ('u1', 'Steve', 12, 12, 'Steve')",
            "CREATE TABLE numbers (id TEXT NOT NULL PRIMARY KEY, value TEXT)",
        )

        val plan = database.plan<VotePlayer, String>("vote_players").getOrThrow()
        database.repository<VotePlayer, String>("vote_players").getOrThrow()
        val renamed = reported.filterIsInstance<DatabaseFailure.SchemaDrift>()
        reported.clear()
        database.repository<NumberRow, String>("numbers").getOrThrow()
        val retyped = reported.filterIsInstance<DatabaseFailure.SchemaDrift>()

        assertEquals(emptyList<String>(), plan.drift)
        assertTrue(plan.possibleRenames.single().let { "streakDays" in it && "total_votes" in it }, plan.toString())
        assertEquals(listOf(DatabaseFailure.SchemaDrift.Kind.POSSIBLE_RENAME), renamed.map { it.kind })
        assertEquals(listOf(DatabaseFailure.SchemaDrift.Kind.DIFFERENCE), retyped.map { it.kind })
        assertTrue("numbers.value" in retyped.single().detail, retyped.toString())
    }

    @Test
    fun `a database names its engine and quotes identifiers as that engine does`() = real {
        val database = open()
        database.sql("CREATE TABLE ${database.quote("order")} (${database.quote("group")} INTEGER)")

        assertEquals(DatabaseEngine.SQLITE, database.engine)
        assertEquals("`order`", database.quote("order"))
        assertEquals(0L, database.long("SELECT COUNT(*) FROM ${database.quote("order")}"))
        assertThrows<IllegalArgumentException> { database.quote("order\"; DROP TABLE x") }
        assertNull(FakeDatabase().engine)
        assertEquals("\"order\"", FakeDatabase().quote("order"))
        assertEquals(DatabaseEngine.MARIADB, FakeDatabase(engine = DatabaseEngine.MARIADB).engine)
        assertEquals("`order`", FakeDatabase(engine = DatabaseEngine.MYSQL).quote("order"))
        assertEquals("`order`", FakeDatabase(engine = DatabaseEngine.SQLITE).quote("order"))
        assertEquals("\"order\"", FakeDatabase(engine = DatabaseEngine.POSTGRESQL).quote("order"))
    }

    @Test
    fun `a quoted name no column has fails on SQLite instead of becoming a string that matches every row`() = real {
        val database = open()
        database.sql("CREATE TABLE players (player TEXT)", "INSERT INTO players VALUES ('plyer'), ('steve')")

        val misspelt = database.connection { connection ->
            connection.prepareStatement("SELECT COUNT(*) FROM ${database.quote("players")} WHERE ${database.quote("plyer")} = ?")
                .use { statement ->
                    statement.setString(1, "plyer")
                    statement.executeQuery().use { rows -> rows.next() }
                }
        }

        val failure = assertInstanceOf(DatabaseFailure.QueryFailed::class.java, misspelt)
        assertTrue("no such column: plyer" in failure.message, failure.message)
        assertEquals(1L, database.long("SELECT COUNT(*) FROM ${database.quote("players")} WHERE ${database.quote("player")} = 'plyer'"))
    }

    @Test
    fun `tables 6_2_0 created with double-quoted names open as they are, with their keys, indexes and migration history`() = real {
        val database = open()
        val indexed = RepositoryOptions(
            indexes = tableIndexes {
                unique("player", "site")
                index("votedAt")
            },
        )
        val script = MigrationScript.parse(1, "create bans", "CREATE TABLE bans (id TEXT PRIMARY KEY);")
        // 6.2.0 planned these same statements, with every SQLite name in double quotes instead of backticks.
        val created = listOf(
            database.plan<Vote, Long>("votes", indexed),
            database.plan<Ticket, Long>("tickets"),
            database.plan<SeasonPlayerV1, String>("players"),
            database.plan<HistoryRow, Int>("sculk_schema_history"),
        ).flatMap { it.getOrThrow().statements }.map { it.replace('`', '"') }
        database.sql(
            *created.toTypedArray(),
            """INSERT INTO "votes" ("id", "player", "site", "votedAt") VALUES (1, 'steve', 'planet', 10)""",
            """INSERT INTO "tickets" ("code") VALUES ('a')""",
            """INSERT INTO "players" ("uuid", "name", "totalVotes") VALUES ('a', 'Alex', 4)""",
            "CREATE TABLE bans (id TEXT PRIMARY KEY)",
            """INSERT INTO "sculk_schema_history" ("version", "description", "checksum", "installed_by", "installed_on", """ +
                """"execution_ms", "success") VALUES (1, 'create bans', '${script.checksum}', NULL, 0, 1, 1)""",
        )
        val unchanged = "SELECT type || ' ' || name || ' ' || COALESCE(sql, '') FROM sqlite_master " +
            "WHERE tbl_name IN ('votes', 'tickets', 'sculk_schema_history') ORDER BY name"
        val schemaBefore = database.strings(unchanged)

        val plans = listOf(database.plan<Vote, Long>("votes", indexed), database.plan<Ticket, Long>("tickets")).map { it.getOrThrow() }
        val votes = database.repository<Vote, Long>("votes", indexed).getOrThrow()
        val tickets = database.repository<Ticket, Long>("tickets").getOrThrow()
        val players = database.repository<SeasonPlayer, String>("players").getOrThrow()
        val migrated = database.migrate(listOf(script)).getOrThrow()

        assertTrue(plans.all { it.isCurrent && it.drift.isEmpty() && it.statements.isEmpty() }, plans.toString())
        assertEquals(emptyList<SculkFailure>(), reported)
        assertEquals(emptyList<Int>(), migrated.applied)
        assertEquals(1, migrated.version)
        assertEquals(schemaBefore, database.strings(unchanged))
        assertEquals(2, schemaBefore.count { it.startsWith("index votes_") }, schemaBefore.toString())
        assertTrue(schemaBefore.none { '`' in it } && schemaBefore.any { "\"votedAt\"" in it }, schemaBefore.toString())
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, votes.insert(Vote(2, "steve", "planet", 11)))
        assertEquals(2L, tickets.insertAndGetKey(Ticket(code = "b")).getOrThrow())
        assertEquals(SeasonPlayer("a", "Alex", 4), players.findById("a").getOrThrow())
        assertTrue(database.plan<SeasonPlayer, String>("players").getOrThrow().isCurrent)
    }
}
