package studio.sculk.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.sql.Types

@Serializable
data class VotePlayer(@Id val playerUuid: String, val lastName: String, val totalVotes: Int, val streakDays: Int = 0)

@Serializable
data class VotePlayerWithBadge(
    @Id val playerUuid: String,
    val lastName: String,
    val totalVotes: Int,
    val streakDays: Int = 0,
    val badge: String,
)

@Serializable
data class Voter(@Id val id: String, val site: String, val votes: Int = 0)

@Serializable
data class VoterWithNote(@Id val id: String, val site: String, val votes: Int = 0, val note: String? = null)

class SchemaSafetyTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val drift = mutableListOf<String>()

    @AfterEach
    fun close() = scope.close()

    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private suspend fun open(): Database =
        Database.open(scope, Sqlite.file(directory.resolve("legacy.db"))) { drift += it.describe() }.getOrThrow()

    // The shape a plugin's previous version left behind: snake_case columns, rows, and a column no property writes.
    private suspend fun Database.legacy() {
        connection { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "CREATE TABLE vote_players (player_uuid TEXT NOT NULL PRIMARY KEY, last_name TEXT NOT NULL, " +
                        "total_votes INTEGER NOT NULL DEFAULT 0, streak_days INTEGER NOT NULL DEFAULT 0, legacy_flag INTEGER)",
                )
                statement.executeUpdate("CREATE INDEX vote_players_total ON vote_players (total_votes)")
                statement.executeUpdate("INSERT INTO vote_players VALUES ('u1', 'Steve', 12, 3, 1), ('u2', 'Alex', 4, 0, NULL)")
            }
        }.getOrThrow()
    }

    @Test
    fun `inspect reports a table's columns, types, nullability, key and indexes, and null for no table`() = real {
        val database = open()
        database.legacy()

        val shape = assertInstanceOf(TableShape::class.java, database.inspect("vote_players").getOrThrow())

        assertEquals(listOf("player_uuid", "last_name", "total_votes", "streak_days", "legacy_flag"), shape.columns.map { it.name })
        assertEquals(listOf("player_uuid"), shape.primaryKey)
        assertEquals(Types.INTEGER, shape.column("TOTAL_VOTES")?.sqlType)
        assertFalse(shape.column("last_name")?.isNullable ?: true)
        assertTrue(shape.column("legacy_flag")?.isNullable ?: false)
        assertEquals("0", shape.column("streak_days")?.default)
        assertTrue(shape.indexes.any { it.name == "vote_players_total" && it.columns == listOf("total_votes") && !it.isUnique })
        assertNull(database.inspect("no_such_table").getOrThrow())
    }

    @Test
    fun `a repository refuses a legacy table it could not read and leaves it exactly as it was`() = real {
        val database = open()
        database.legacy()
        val before = database.inspect("vote_players").getOrThrow()

        val refused = database.repository<VotePlayer, String>("vote_players")

        val reasons = assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, refused).reasons
        assertTrue(reasons.any { "playerUuid" in it && "default" in it }, reasons.toString())
        assertTrue(reasons.any { "totalVotes" in it }, reasons.toString())
        assertFalse(reasons.any { "streakDays" in it }, "a property with a default could be added: $reasons")
        assertEquals(before, database.inspect("vote_players").getOrThrow())
        assertEquals(emptyList<String>(), drift)
    }

    @Test
    fun `a strict repository changes nothing and lists every difference`() = real {
        val database = open()
        database.legacy()
        val before = database.inspect("vote_players").getOrThrow()

        val refused = database.repository<Voter, String>("vote_players", RepositoryOptions(schema = SchemaMode.STRICT))

        val reasons = assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, refused).reasons
        assertTrue(reasons.any { "no column id" in it }, reasons.toString())
        assertTrue(reasons.any { "no column site" in it }, reasons.toString())
        assertTrue(reasons.any { "no column votes" in it }, reasons.toString())
        assertTrue(reasons.any { "last_name" in it && "NOT NULL" in it }, reasons.toString())
        assertTrue(reasons.any { "primary key" in it }, reasons.toString())
        assertEquals(before, database.inspect("vote_players").getOrThrow())
    }

    @Test
    fun `snake case column names read and write a legacy table in place without changing it`() = real {
        val database = open()
        database.legacy()
        val before = database.inspect("vote_players").getOrThrow()
        val options = RepositoryOptions(schema = SchemaMode.STRICT, columnNames = ColumnNaming.SNAKE_CASE)

        val players = database.repository<VotePlayer, String>("vote_players", options).getOrThrow()

        assertEquals(VotePlayer("u1", "Steve", 12, 3), players.findById("u1").getOrThrow())
        val top =
            players.select(Query.where(field(VotePlayer::totalVotes) gt 5).orderBy(field(VotePlayer::lastName).ascending())).getOrThrow()
        assertEquals(listOf("u1"), top.map { it.playerUuid })
        players.upsert(VotePlayer("u2", "Alex", 5, 1)).getOrThrow()
        assertEquals(1, players.update(field(VotePlayer::playerUuid) eq "u2", field(VotePlayer::totalVotes) plus 1).getOrThrow())
        assertEquals(VotePlayer("u2", "Alex", 6, 1), players.findById("u2").getOrThrow())
        assertEquals(before, database.inspect("vote_players").getOrThrow())
        assertEquals(emptyList<String>(), drift)
    }

    @Test
    fun `plan reports what a repository would do and changes nothing`() = real {
        val database = open()
        database.legacy()
        val before = database.inspect("vote_players").getOrThrow()

        val evolve = database.plan<VotePlayerWithBadge, String>(
            "vote_players",
            RepositoryOptions(columnNames = ColumnNaming.SNAKE_CASE),
        ).getOrThrow()
        val missing = database.plan<Voter, String>("voters").getOrThrow()
        val current = database.plan<VotePlayer, String>("vote_players", RepositoryOptions(columnNames = ColumnNaming.SNAKE_CASE))
            .getOrThrow()

        assertEquals(listOf("badge"), evolve.addedColumns)
        assertTrue(evolve.isRefused && evolve.refusals.single().contains("badge"), evolve.toString())
        assertTrue(missing.createsTable && missing.statements.single().startsWith("CREATE TABLE"), missing.toString())
        assertTrue(current.isCurrent, current.toString())
        assertEquals(before, database.inspect("vote_players").getOrThrow())
        assertNull(database.inspect("voters").getOrThrow())
    }

    @Test
    fun `a property with no default is added to a table that has no rows`() = real {
        val database = open()
        database.repository<VotePlayer, String>("players").getOrThrow()

        val players = database.repository<VotePlayerWithBadge, String>("players").getOrThrow()

        players.insert(VotePlayerWithBadge("u1", "Steve", 1, badge = "gold")).getOrThrow()
        assertEquals("gold", players.findById("u1").getOrThrow()?.badge)
    }

    @Test
    fun `a unique index over repeating rows fails before the new column it came with is added`() = real {
        val database = open()
        val voters = database.repository<Voter, String>("voters").getOrThrow()
        voters.insertAll(listOf(Voter("a", "planet"), Voter("b", "planet"))).getOrThrow()
        val before = database.inspect("voters").getOrThrow()

        val refused = database.repository<VoterWithNote, String>("voters", RepositoryOptions(indexes = tableIndexes { unique("site") }))

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, refused)
        assertEquals(before, database.inspect("voters").getOrThrow())
    }

    @Test
    fun `a strict repository creates a missing table and refuses an index the table lacks`() = real {
        val database = open()
        val strict = RepositoryOptions(schema = SchemaMode.STRICT)
        database.repository<Voter, String>("voters", strict).getOrThrow().insert(Voter("a", "planet")).getOrThrow()

        val indexed = database.repository<Voter, String>("voters", RepositoryOptions(tableIndexes { index("site") }, SchemaMode.STRICT))

        val reasons = assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, indexed).reasons
        assertTrue(reasons.single().contains("voters_site_idx"), reasons.toString())
    }

    @Test
    fun `the fake reports the shape its first repository gave a table and refuses a missing index when strict`() = real {
        val database = FakeDatabase()
        val snake = RepositoryOptions(columnNames = ColumnNaming.SNAKE_CASE)
        database.repository<VotePlayer, String>("vote_players", snake).getOrThrow()

        val shape = database.inspect("vote_players").getOrThrow()
        val indexed = tableIndexes { index("lastName") }
        val strict = database.repository<VotePlayer, String>(
            "vote_players",
            RepositoryOptions(indexed, SchemaMode.STRICT, ColumnNaming.SNAKE_CASE),
        )
        val plan = database.plan<VotePlayer, String>("vote_players", RepositoryOptions(indexed, columnNames = ColumnNaming.SNAKE_CASE))
            .getOrThrow()

        assertEquals(listOf("player_uuid", "last_name", "total_votes", "streak_days"), shape?.columns?.map { it.name })
        assertEquals(listOf("player_uuid"), shape?.primaryKey)
        assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, strict)
        assertEquals(listOf("vote_players_last_name_idx"), plan.createdIndexes)
        assertNull(database.inspect("nothing").getOrThrow())
        assertThrows<IllegalStateException> { database.repository<VotePlayer, String>("vote_players", RepositoryOptions()) }
    }

    @Test
    fun `snake case splits words, acronyms and digits`() {
        val names = listOf("totalVotes", "playerUUID", "UUIDValue", "x", "votes2Day", "already_snake")
        assertEquals(
            listOf("total_votes", "player_uuid", "uuid_value", "x", "votes2_day", "already_snake"),
            names.map(ColumnNaming.SNAKE_CASE::column),
        )
    }
}
