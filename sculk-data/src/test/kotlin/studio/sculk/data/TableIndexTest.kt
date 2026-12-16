package studio.sculk.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Path
import java.sql.Types

@Serializable
data class Vote(@Id val id: Long, val player: String, val site: String?, val votedAt: Long)

@Serializable
data class Wide(@Id val id: Long, val a: String, val b: String, val c: String, val n1: Long, val n2: Long, val small: Int)

@Serializable
data class Ticket(@Id @GeneratedKey val id: Long = 0, val code: String)

class TableIndexTest {
    @TempDir
    lateinit var directory: Path

    private val scope = SculkScope.root("test", FakeExecutor()) { throw it }
    private val voteSchema = EntitySchema.of(serializer<Vote>(), Long.serializer(), "votes")

    @AfterEach
    fun close() = scope.close()

    // SQLite and the fake must agree, so each scenario runs on both.
    private fun onEach(block: suspend (Database) -> Unit) = runTest {
        withContext(Dispatchers.Default) {
            block(FakeDatabase())
            block(Database.open(scope, Sqlite.file(directory.resolve("votes-${System.nanoTime()}.db"))).getOrThrow())
        }
    }

    private suspend fun Database.votes(): Repository<Vote, Long> = repository<Vote, Long>("votes") {
        unique("player", "site")
        index("votedAt")
    }.getOrThrow()

    @Test
    fun `a unique index refuses a second row with the same values and changes nothing`() = onEach { database ->
        val votes = database.votes()
        votes.insert(Vote(1, player = "steve", site = "planet", votedAt = 1)).getOrThrow()

        val repeated = votes.insert(Vote(2, player = "steve", site = "planet", votedAt = 2))
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, repeated)
        assertInstanceOf(
            DatabaseFailure.ConstraintViolated::class.java,
            votes.insertAll(
                listOf(Vote(3, player = "alex", site = "planet", votedAt = 3), Vote(4, player = "alex", site = "planet", votedAt = 4)),
            ),
        )
        votes.insert(Vote(5, player = "steve", site = "minestatus", votedAt = 5)).getOrThrow()

        assertEquals(2L, votes.count().getOrThrow(), "on $database")
    }

    @Test
    fun `an update that would repeat unique values fails and one that keeps them distinct succeeds`() = onEach { database ->
        val votes = database.votes()
        votes.insertAll(listOf(Vote(6, player = "steve", site = "a", votedAt = 1), Vote(7, player = "steve", site = "b", votedAt = 1)))
            .getOrThrow()

        assertInstanceOf(
            DatabaseFailure.ConstraintViolated::class.java,
            votes.update(field<String?>("site") eq "b", field<String?>("site") setTo "a"),
        )
        assertEquals(1, votes.update(field<String?>("site") eq "b", field<String?>("site") setTo "c").getOrThrow())
    }

    @Test
    fun `rows with null in an indexed column never conflict`() = onEach { database ->
        val votes = database.votes()

        votes.insert(Vote(8, player = "steve", site = null, votedAt = 1)).getOrThrow()
        votes.insert(Vote(9, player = "steve", site = null, votedAt = 2)).getOrThrow()

        assertEquals(2L, votes.count().getOrThrow(), "on $database")
    }

    @Test
    fun `opening the repository again keeps its indexes and its rows`() = onEach { database ->
        database.votes().insert(Vote(10, player = "steve", site = "planet", votedAt = 1)).getOrThrow()

        val again = database.votes()

        val repeated = again.insert(Vote(11, player = "steve", site = "planet", votedAt = 2))
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, repeated)
        assertEquals(1L, again.count().getOrThrow())
    }

    @Test
    fun `an index declared on a table that exists is added to it`() = onEach { database ->
        database.repository<Vote, Long>("votes").getOrThrow().insert(Vote(90, player = "steve", site = "planet", votedAt = 0)).getOrThrow()

        val votes = database.repository<Vote, Long>("votes") { unique("player", "site") }.getOrThrow()

        val repeated = votes.insert(Vote(12, player = "steve", site = "planet", votedAt = 1))
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, repeated, "on $database")
    }

    @Test
    fun `a unique index over rows that already repeat fails the repository`() = onEach { database ->
        val plain = database.repository<Vote, Long>("votes").getOrThrow()
        plain.insert(Vote(13, player = "steve", site = "planet", votedAt = 1)).getOrThrow()
        plain.insert(Vote(14, player = "steve", site = "planet", votedAt = 2)).getOrThrow()

        val refused = database.repository<Vote, Long>("votes") { unique("player", "site") }

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, refused, "on $database")
    }

    @Test
    fun `indexed text over 255 characters is refused before it reaches the engine`() = onEach { database ->
        val votes = database.votes()
        val long = "x".repeat(256)

        assertInstanceOf(SculkFailure.InvalidInput::class.java, votes.insert(Vote(15, player = long, site = "planet", votedAt = 1)))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, votes.insert(Vote(91, player = "steve", site = long, votedAt = 1)))
        val tickets = database.repository<Ticket, Long>("tickets") { unique("code") }.getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, tickets.insertAndGetKey(Ticket(code = long)))
        val update = votes.update(field<Long>("votedAt") eq 1L, field<String>("player") setTo long)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, update)
        votes.insert(Vote(17, player = "x".repeat(255), site = "planet", votedAt = 1)).getOrThrow()
    }

    @Test
    fun `the index is created on SQLite under its derived name`() = runTest {
        withContext(Dispatchers.Default) {
            val database = Database.open(scope, Sqlite.file(directory.resolve("named.db"))).getOrThrow()
            database.votes()

            val names = database.connection { connection ->
                connection.metaData.getIndexInfo(null, null, "votes", false, true).use { rows ->
                    buildSet { while (rows.next()) rows.getString("INDEX_NAME")?.let(::add) }
                }
            }.getOrThrow()

            assertTrue("votes_player_site_key" in names && "votes_votedAt_idx" in names, names.toString())
        }
    }

    @Test
    fun `index names come from the table and properties and stay within 63 characters`() {
        val player = checkNotNull(voteSchema.column("player"))
        val site = checkNotNull(voteSchema.column("site"))
        val long = "a_table_whose_name_is_long_enough_to_need_a_hash_of_its_index"

        assertEquals("votes_player_site_key", SchemaIndex.name("votes", listOf(player, site), unique = true))
        assertEquals("votes_player_idx", SchemaIndex.name("votes", listOf(player), unique = false))
        val hashed = SchemaIndex.name(long, listOf(player, site), unique = true)
        assertEquals(63, hashed.length)
        assertTrue(hashed.startsWith(long.take(20)), hashed)
        assertTrue(hashed != SchemaIndex.name(long, listOf(site, player), unique = true))
    }

    @Test
    fun `the index statement quotes every name and has no IF NOT EXISTS`() {
        val schema = voteSchema.withIndexes(tableIndexes { unique("player", "site") })
        val statements = Statements(AnsiDialect, schema)

        assertEquals(
            """CREATE UNIQUE INDEX "votes_player_site_key" ON "votes" ("player", "site")""",
            statements.createIndex(schema.indexes.single()),
        )
        assertEquals(
            """CREATE INDEX "i" ON "t" ("a")""",
            AnsiDialect.createIndex("t", "i", listOf("a"), unique = false),
        )
    }

    @Test
    fun `indexed text columns are declared as keys so engines can bound them`() {
        val bounded = object : Dialect by AnsiDialect {
            override fun columnType(type: ColumnType, key: Boolean): String =
                if (key && type == ColumnType.TEXT) "VARCHAR(255)" else type.name
        }
        val schema = voteSchema.withIndexes(tableIndexes { unique("player") })
        val statements = Statements(bounded, schema)

        assertTrue(""""player" VARCHAR(255) NOT NULL""" in statements.createTable, statements.createTable)
        assertTrue(""""site" TEXT""" in statements.createTable, statements.createTable)
        val player = checkNotNull(schema.column("player"))
        assertEquals("""ALTER TABLE "votes" ADD COLUMN "player" VARCHAR(255)""", statements.addColumn(player))
    }

    @Test
    fun `indexes the engines could not all create are refused when declared`() {
        assertThrows<IllegalArgumentException> { voteSchema.withIndexes(listOf(TableIndex.of("nobody"))) }
        assertThrows<IllegalArgumentException> { voteSchema.withIndexes(listOf(TableIndex.unique("id"))) }
        assertThrows<IllegalArgumentException> { voteSchema.withIndexes(listOf(TableIndex.of("player"), TableIndex.unique("player"))) }
        assertThrows<IllegalArgumentException> { TableIndex.unique("player", "player") }
        assertThrows<IllegalArgumentException> { TableIndex.of("a", *Array(TableIndex.MAX_PROPERTIES) { "p$it" }) }
    }

    @Test
    fun `an index wider than an InnoDB entry is refused when declared even within the text limit`() {
        val schema = EntitySchema.of(serializer<Wide>(), Long.serializer(), "wide")

        val refused = assertThrows<IllegalArgumentException> { schema.withIndexes(tableIndexes { unique("a", "b", "c", "n1", "n2") }) }

        assertTrue("3076" in refused.message.orEmpty(), refused.message)
        assertEquals(1, schema.withIndexes(tableIndexes { unique("a", "b", "c", "n1", "small") }).indexes.size)
    }

    private val mysqlLike = object : Dialect by AnsiDialect {
        override val name: String get() = "MySQL"

        override fun columnType(type: ColumnType, key: Boolean): String = if (key && type == ColumnType.TEXT) "VARCHAR(255)" else type.name

        override fun modifyColumn(table: String, column: String, definition: String): String =
            "ALTER TABLE ${quote(table)} MODIFY COLUMN ${quote(column)} $definition"
    }

    // The votes table as an engine that cannot index TEXT reports it, made before any index was declared.
    private val unindexedVotes = TableShape(
        "votes",
        listOf(
            ColumnShape("id", Types.BIGINT, "BIGINT", isNullable = false, default = null),
            ColumnShape("player", Types.LONGVARCHAR, "TEXT", isNullable = false, default = null),
            ColumnShape("site", Types.LONGVARCHAR, "TEXT", isNullable = true, default = null),
            ColumnShape("votedAt", Types.BIGINT, "BIGINT", isNullable = false, default = null),
        ),
        listOf("id"),
        emptyList(),
    )

    private fun rows(overlong: Boolean) = object : SchemaMigrator.Rows {
        override fun any(): Boolean = true

        override fun repeated(columns: List<Column>): List<Any?>? = null

        override fun overlong(column: Column): Boolean = overlong

        override fun several(): Boolean = true

        override fun nulls(column: Column): Boolean = false
    }

    @Test
    fun `an index over a text column made unbounded is planned after bounding the column`() {
        val schema = voteSchema.withIndexes(tableIndexes { unique("player", "site") })
        val statements = Statements(mysqlLike, schema)

        val plan = SchemaMigrator.plan(unindexedVotes, schema, statements, RepositoryOptions.DEFAULT, rows(overlong = false)).plan

        assertEquals(
            listOf(
                """ALTER TABLE "votes" MODIFY COLUMN "player" VARCHAR(255) NOT NULL""",
                """ALTER TABLE "votes" MODIFY COLUMN "site" VARCHAR(255)""",
                """CREATE UNIQUE INDEX "votes_player_site_key" ON "votes" ("player", "site")""",
            ),
            plan.statements,
        )
        assertTrue(plan.refusals.isEmpty(), plan.toString())
    }

    @Test
    fun `an unbounded text column that is too long or strict refuses the index and names the fix`() {
        val schema = voteSchema.withIndexes(tableIndexes { index("site") })
        val statements = Statements(mysqlLike, schema)

        val long = SchemaMigrator.plan(unindexedVotes, schema, statements, RepositoryOptions.DEFAULT, rows(overlong = true)).plan
        val strictly = RepositoryOptions(schema = SchemaMode.STRICT)
        val strict = SchemaMigrator.plan(unindexedVotes, schema, statements, strictly, rows(overlong = false)).plan
        val ansi = SchemaMigrator.plan(unindexedVotes, schema, Statements(AnsiDialect, schema), RepositoryOptions.DEFAULT, rows(true)).plan

        val reason = long.refusals.single()
        assertTrue("votes.site" in reason && "255 characters" in reason && "VARCHAR(255)" in reason, reason)
        assertTrue(strict.refusals.any { "votes.site" in it && "VARCHAR(255)" in it }, strict.toString())
        assertEquals(listOf("""CREATE INDEX "votes_site_idx" ON "votes" ("site")"""), ansi.statements)
    }

    @Test
    fun `a text column narrower than a new table's is reported in every mode and refused in none`() {
        fun votes(indexes: List<IndexShape> = emptyList()) = TableShape(
            "votes",
            unindexedVotes.columns.map { column ->
                if (column.typeName != "TEXT") column else ColumnShape(column.name, Types.VARCHAR, "VARCHAR", column.isNullable, null)
            },
            listOf("id"),
            indexes,
        )

        fun plan(shape: TableShape, mode: SchemaMode, dialect: Dialect = mysqlLike, schema: EntitySchema<*> = voteSchema) =
            SchemaMigrator.plan(shape, schema, Statements(dialect, schema), RepositoryOptions(schema = mode), rows(overlong = false)).plan

        for (mode in SchemaMode.entries) {
            val plan = plan(votes(), mode)
            assertEquals(listOf("votes.player", "votes.site"), plan.drift.map { it.substringBefore(" is ") }, mode.name)
            assertTrue(plan.isCurrent, plan.toString())
        }
        val byHand = votes(listOf(IndexShape("by_hand", listOf("PLAYER"), isUnique = false)))
        assertEquals(listOf("votes.site"), plan(byHand, SchemaMode.EVOLVE).drift.map { it.substringBefore(" is ") })
        val declared = voteSchema.withIndexes(tableIndexes { index("player", "site") })
        assertEquals(emptyList<String>(), plan(votes(), SchemaMode.EVOLVE, schema = declared).drift)
        assertEquals(emptyList<String>(), plan(votes(), SchemaMode.EVOLVE, dialect = AnsiDialect).drift)
        assertEquals(emptyList<String>(), plan(unindexedVotes, SchemaMode.EVOLVE).drift)
    }

    @Test
    fun `a database that does not create indexes says so rather than ignoring them`() = runTest {
        val plain = object : Database by FakeDatabase() {
            override suspend fun <T : Any, K : Any> repository(
                entity: KSerializer<T>,
                id: KSerializer<K>,
                table: String,
                options: RepositoryOptions,
            ): SculkResult<Repository<T, K>> = super<Database>.repository(entity, id, table, options)
        }

        assertInstanceOf(
            SculkFailure.UnsupportedCapability::class.java,
            plain.repository(serializer<Vote>(), Long.serializer(), "votes", RepositoryOptions(listOf(TableIndex.unique("player")))),
        )
    }
}
