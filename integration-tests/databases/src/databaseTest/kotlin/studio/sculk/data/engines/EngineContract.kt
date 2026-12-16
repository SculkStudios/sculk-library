package studio.sculk.data.engines

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.Database
import studio.sculk.data.DatabaseSettings
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.Isolation
import studio.sculk.data.MigrationScript
import studio.sculk.data.Query
import studio.sculk.data.TransactionOptions
import studio.sculk.data.TransactionRetry
import studio.sculk.data.RepositoryOptions
import studio.sculk.data.Aggregate
import studio.sculk.data.Aggregation
import studio.sculk.data.Backfill
import studio.sculk.data.ColumnFill
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.aggregate
import studio.sculk.data.caseWhen
import studio.sculk.data.plan
import studio.sculk.data.tableIndexes
import studio.sculk.data.eqIgnoreCase
import studio.sculk.data.field
import studio.sculk.data.findBy
import studio.sculk.data.isInIgnoreCase
import studio.sculk.data.like
import studio.sculk.data.likeLiteral
import studio.sculk.data.repository
import studio.sculk.data.sum
import studio.sculk.data.testing.FakeDatabase
import studio.sculk.getOrThrow
import studio.sculk.map
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What every engine must do the same. Each subclass is one engine; the suite fails when any of them
 * ran nothing or skipped anything.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class EngineContract {
    private val scope = SculkScope.root(javaClass.simpleName, FakeExecutor()) { throw it }
    private val tables = AtomicInteger()
    private val warnings = CopyOnWriteArrayList<String>()
    private lateinit var settings: DatabaseSettings
    private lateinit var database: Database

    /** Starts the engine and says how to reach it. */
    protected abstract fun start(): DatabaseSettings

    /** Stops the engine and removes what it created. */
    protected abstract fun stop()

    @BeforeAll
    fun open() = real {
        settings = start()
        database = Database.open(scope, settings) { warnings += it.describe() }.getOrThrow()
    }

    @AfterAll
    fun close() {
        try {
            scope.close()
        } finally {
            stop()
        }
    }

    // Real time: the pool's waits are wall-clock, and engines take a while to answer the first time.
    private fun real(block: suspend CoroutineScope.() -> Unit) = runTest(timeout = 5.minutes) {
        withContext(Dispatchers.Default) { block() }
    }

    private fun table(name: String) = "${name}_${tables.incrementAndGet()}"

    private val extremes = Profile(
        id = "stëve 🎮",
        coins = Coins(Long.MAX_VALUE),
        rank = Rank.MODERATOR,
        online = true,
        level = Int.MIN_VALUE,
        small = Short.MIN_VALUE,
        tiny = Byte.MAX_VALUE,
        ratio = 0.1f,
        score = -1.0e300,
        initial = 'é',
        nickname = "Dräger 🐉 ' \" ; --",
        lastSeen = Long.MIN_VALUE,
    )

    @Test
    fun `every column type round-trips at its extremes`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()

        val empty = extremes.copy(id = "empty", nickname = "", lastSeen = null, online = false, ratio = 0f)

        profiles.insertAll(listOf(extremes, empty)).getOrThrow()

        assertEquals(extremes, profiles.findById(extremes.id).getOrThrow())
        assertEquals(empty, profiles.findById("empty").getOrThrow())
    }

    @Test
    fun `a taken key is a constraint violation and upsert replaces the row in place`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()
        profiles.insert(extremes).getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, profiles.insert(extremes))
        profiles.upsert(extremes.copy(level = 42, nickname = null)).getOrThrow()

        assertEquals(extremes.copy(level = 42, nickname = null), profiles.findById(extremes.id).getOrThrow())
        assertEquals(1L, profiles.count().getOrThrow())
    }

    @Test
    fun `keys differing only in case or trailing spaces are different rows`() = real {
        val entries = database.repository<Profile, String>(table("profiles")).getOrThrow()
        val ids = listOf("steve", "Steve", "steve ")

        entries.insertAll(ids.map { extremes.copy(id = it, level = it.length) }).getOrThrow()

        assertEquals(3L, entries.count().getOrThrow())
        ids.forEach { id -> assertEquals(id, entries.findById(id).getOrThrow()?.id) }
        assertEquals(listOf("steve"), entries.findBy("id", "steve").getOrThrow().map { it.id })
    }

    @Test
    fun `text keys of 255 characters are stored and longer ones are refused before reaching the engine`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()
        val longest = "🎮".repeat(255)

        profiles.insert(extremes.copy(id = longest)).getOrThrow()

        assertEquals(longest, profiles.findById(longest).getOrThrow()?.id)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, profiles.insert(extremes.copy(id = "x".repeat(256))))
    }

    @Test
    fun `find by matches enums by serial name, value classes, text exactly and null`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()
        profiles.insertAll(
            listOf(
                extremes.copy(id = "a", rank = Rank.MEMBER, coins = Coins(5), nickname = "Al"),
                extremes.copy(id = "b", rank = Rank.MODERATOR, coins = Coins(5), nickname = "al"),
                extremes.copy(id = "c", rank = Rank.MODERATOR, coins = Coins(9), nickname = null),
            ),
        ).getOrThrow()

        assertEquals(setOf("b", "c"), profiles.findBy("rank", Rank.MODERATOR).getOrThrow().map { it.id }.toSet())
        assertEquals(setOf("a", "b"), profiles.findBy("coins", Coins(5)).getOrThrow().map { it.id }.toSet())
        assertEquals(listOf("a"), profiles.findBy("nickname", "Al").getOrThrow().map { it.id })
        assertEquals(listOf("c"), profiles.findBy<Profile, String, String?>("nickname", null).getOrThrow().map { it.id })
        assertEquals(3, profiles.findAll().getOrThrow().size)
    }

    @Test
    fun `a batch with a taken key writes nothing`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        entries.insert(Entry(3, "steve", 1)).getOrThrow()

        val outcome = entries.insertAll(listOf(Entry(1, "a", 1), Entry(2, "b", 2), Entry(3, "c", 3)))

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, outcome)
        assertEquals(1L, entries.count().getOrThrow())
    }

    @Test
    fun `large batches insert and upsert across chunks`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()

        entries.insertAll((1L..1200L).map { Entry(it, "a$it", it) }).getOrThrow()
        entries.upsertAll((601L..1800L).map { Entry(it, "b$it", -it) }).getOrThrow()

        assertEquals(1800L, entries.count().getOrThrow())
        assertEquals(Entry(600, "a600", 600), entries.findById(600).getOrThrow())
        assertEquals(Entry(1200, "b1200", -1200), entries.findById(1200).getOrThrow())
    }

    @Test
    fun `delete says whether a row was removed`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        entries.insert(Entry(1, "a", 1)).getOrThrow()

        assertTrue(entries.deleteById(1).getOrThrow())
        assertEquals(false, entries.deleteById(1).getOrThrow())
        assertNull(entries.findById(1).getOrThrow())
    }

    @Test
    fun `reserved words work as table and column names`() = real {
        val reserved = database.repository<Reserved, String>("order").getOrThrow()

        reserved.upsert(Reserved("select", 1, key = true, select = "from")).getOrThrow()
        reserved.upsert(Reserved("select", 2, key = false, select = null)).getOrThrow()

        assertEquals(Reserved("select", 2, key = false, select = null), reserved.findById("select").getOrThrow())
    }

    @Test
    fun `parallel writers all land within the pool`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()

        (1L..200L).map { id -> async { entries.upsert(Entry(id, "p", id)) } }.awaitAll().forEach { it.getOrThrow() }

        assertEquals(200L, entries.count().getOrThrow())
    }

    @Test
    fun `of a hundred concurrent guarded withdrawals of 60 from 100 exactly one succeeds`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("steve", 100)).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")

        val spent = (1..100).map {
            async { players.update((id eq "steve") and (coins ge 60), coins minus 60).getOrThrow() }
        }.awaitAll()

        assertEquals(1, spent.sum())
        assertEquals(40, players.findById("steve").getOrThrow()?.coins)
    }

    @Test
    fun `a hundred concurrent increments that return their row each get their own count and none is lost`() = real {
        val players = database.repository<Player, String>(table("votes")).getOrThrow()
        players.insert(Player("steve", 0)).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")

        val counts = (1..100).map {
            async { players.updateAndGet(id eq "steve", coins plus 1).getOrThrow().single().coins }
        }.awaitAll()

        assertEquals((1..100).toList(), counts.sorted())
        assertEquals(100, players.findById("steve").getOrThrow()?.coins)
        assertEquals(emptyList<Player>(), players.updateAndGet(id eq "alex", coins plus 1).getOrThrow())
    }

    @Test
    fun `of a hundred concurrent guarded withdrawals that return their row exactly one gets it`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("steve", 100)).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")

        val spent = (1..100).map {
            async { players.updateAndGet((id eq "steve") and (coins ge 60), coins minus 60).getOrThrow() }
        }.awaitAll()

        assertEquals(listOf(listOf(Player("steve", 40))), spent.filter { it.isNotEmpty() })
    }

    @Test
    fun `an update that returns its row is undone with the transaction it ran in`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("steve", 1)).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")

        val failed = database.transaction {
            assertEquals(2, players.updateAndGet(id eq "steve", coins plus 1).getOrThrow().single().coins)
            throw IllegalStateException("abort")
        }

        assertInstanceOf(SculkFailure::class.java, failed)
        assertEquals(1, players.findById("steve").getOrThrow()?.coins)
    }

    @Test
    fun `of a hundred concurrent locked read-check-write withdrawals of 60 from 100 exactly one succeeds`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("steve", 100)).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")

        val spent = (1..100).map {
            async {
                database.transaction {
                    val player = players.select(Query.where(id eq "steve").forUpdate()).getOrThrow().single()
                    if (player.coins < 60) return@transaction false
                    players.update(id eq "steve", coins setTo player.coins - 60).getOrThrow()
                    true
                }.getOrThrow()
            }
        }.awaitAll()

        assertEquals(1, spent.count { it })
        assertEquals(40, players.findById("steve").getOrThrow()?.coins)
    }

    @Test
    fun `a read-only transaction reads but every write in it fails, and the connection writes again afterwards`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("steve", 100)).getOrThrow()

        val outcome = database.transaction(TransactionOptions(readOnly = true, isolation = Isolation.SERIALIZABLE)) {
            assertEquals(100, players.findById("steve").getOrThrow()?.coins)
            players.insert(Player("alex", 5))
        }

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, outcome)
        assertNull(players.findById("alex").getOrThrow())
        players.insert(Player("alex", 5)).getOrThrow()
        database.transaction { players.update(field<String>("id") eq "alex", field<Int>("coins") setTo 6).getOrThrow() }.getOrThrow()
        assertEquals(6, players.findById("alex").getOrThrow()?.coins)
    }

    @Test
    fun `a transaction that runs past its timeout is rolled back and fails with Timeout`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()

        val outcome = database.transaction(TransactionOptions(timeout = 500.milliseconds)) {
            entries.insert(Entry(1, "x", 1)).getOrThrow()
            delay(5.seconds)
        }

        assertInstanceOf(SculkFailure.Timeout::class.java, outcome)
        assertEquals(0L, entries.count().getOrThrow())
    }

    @Test
    fun `MariaDB retries a locking read when another connection changed the snapshot`() = real {
        if (database.engine != DatabaseEngine.MARIADB) return@real
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insert(Player("a", 0)).getOrThrow()
        val id = field<String>("id")
        // Created outside the transaction so the writer borrows a different connection.
        val write = async(start = CoroutineStart.LAZY) {
            players.update(id eq "a", field<Int>("coins") setTo 1).getOrThrow()
        }
        var attempts = 0
        val options = TransactionOptions(isolation = Isolation.REPEATABLE_READ, retry = TransactionRetry(maxAttempts = 2))
        val coins = database.transaction(options) {
            attempts++
            players.findById("a").getOrThrow()
            write.await()
            players.select(Query.where(id eq "a").forUpdate()).getOrThrow().single().coins
        }.getOrThrow()

        assertEquals(1, coins)
        assertEquals(2, attempts)
    }

    @Test
    fun `two transactions locking rows in opposite order both commit when retried after the deadlock`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        players.insertAll(listOf(Player("a", 0), Player("b", 0))).getOrThrow()
        val id = field<String>("id")
        val coins = field<Int>("coins")
        val runs = AtomicInteger()
        val bothLocked = CompletableDeferred<Unit>()
        val locked = AtomicInteger()
        val retry = TransactionOptions(retry = TransactionRetry(maxAttempts = 5))

        fun transfer(first: String, second: String) = async {
            database.transaction(retry) {
                runs.incrementAndGet()
                players.update(id eq first, coins plus 1).getOrThrow()
                if (locked.incrementAndGet() == 2) bothLocked.complete(Unit)
                // SQLite runs one transaction at a time, so the other never arrives there.
                withTimeoutOrNull(2.seconds) { bothLocked.await() }
                players.update(id eq second, coins plus 1).getOrThrow()
            }
        }

        val outcomes = listOf(transfer("a", "b"), transfer("b", "a")).awaitAll()

        outcomes.forEach { assertEquals(SculkResult.ok(), it.map { }) }
        assertEquals(2, players.findById("a").getOrThrow()?.coins)
        assertEquals(2, players.findById("b").getOrThrow()?.coins)
        if (settings.driver.dialect.forUpdate != null) assertTrue(runs.get() > 2, "no deadlock was retried: ${runs.get()} runs")
    }

    @Test
    fun `paging over text keys hands every row over once, mixed case and non-ASCII included`() = real {
        val players = database.repository<Player, String>(table("wallets")).getOrThrow()
        val ids = listOf("a", "B", "b", "Z", "é", "zz", "_", "%", "Steve", "steve", "a ", "🎮")
        players.insertAll(ids.map { Player(it, 1) }).getOrThrow()
        val seen = mutableListOf<String>()

        val handed = players.forEachPage(pageSize = 5) { page -> seen += page.map { it.id } }.getOrThrow()

        assertEquals(ids.size.toLong(), handed)
        assertEquals(ids.sorted(), seen.sorted())
        assertEquals(ids.size, seen.toSet().size)
    }

    @Test
    fun `a transaction spanning two repositories commits both`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()

        database.transaction {
            profiles.insert(extremes).getOrThrow()
            entries.insert(Entry(1, extremes.id, 5)).getOrThrow()
        }.getOrThrow()

        assertEquals(1L, profiles.count().getOrThrow())
        assertEquals(1L, entries.count().getOrThrow())
    }

    @Test
    fun `a failed operation rolls back both repositories even when the block carries on`() = real {
        val profiles = database.repository<Profile, String>(table("profiles")).getOrThrow()
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        entries.insert(Entry(1, "x", 1)).getOrThrow()

        val outcome = database.transaction {
            profiles.insert(extremes)
            entries.insert(Entry(1, "x", 1))
            entries.insert(Entry(2, "x", 1))
        }

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, outcome)
        assertEquals(0L, profiles.count().getOrThrow())
        assertEquals(1L, entries.count().getOrThrow())
    }

    @Test
    fun `a block that throws rolls back`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()

        val outcome = database.transaction {
            entries.insert(Entry(1, "x", 1)).getOrThrow()
            error("changed my mind")
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
        assertEquals(0L, entries.count().getOrThrow())
    }

    @Test
    fun `a cancelled transaction rolls back`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        val written = CompletableDeferred<Unit>()
        val job = launch {
            database.transaction {
                entries.insert(Entry(1, "x", 1)).getOrThrow()
                written.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
        }
        written.await()

        job.cancelAndJoin()

        assertEquals(0L, entries.count().getOrThrow())
    }

    @Test
    fun `new properties become columns, old rows read their defaults, and nothing is dropped`() = real {
        val name = table("players")
        val v1 = database.repository<PlayerV1, String>(name).getOrThrow()
        v1.insert(PlayerV1("steve", 5, "Sir")).getOrThrow()
        warnings.clear()

        val v2 = database.repository<PlayerV2, String>(name).getOrThrow()

        assertEquals(PlayerV2("steve", 5), v2.findById("steve").getOrThrow())
        v2.insert(PlayerV2("alex", 3, "Alex", kills = 2, tag = "x")).getOrThrow()
        assertEquals(PlayerV2("alex", 3, "Alex", kills = 2, tag = "x"), v2.findById("alex").getOrThrow())
        assertEquals(PlayerV1("steve", 5, "Sir"), v1.findById("steve").getOrThrow())
        assertEquals(1, warnings.size, warnings.toString())
        assertTrue("title" in warnings.single() && "displayName" in warnings.single(), warnings.toString())
    }

    @Test
    fun `a changed property type is warned about and the column is not retyped`() = real {
        val name = table("values")
        val text = database.repository<TextValue, String>(name).getOrThrow()
        text.insert(TextValue("a", "five")).getOrThrow()
        warnings.clear()

        database.repository<NumberValue, String>(name).getOrThrow()

        assertEquals(1, warnings.size, warnings.toString())
        assertTrue("value" in warnings.single() && "text" in warnings.single(), warnings.toString())
        assertEquals(TextValue("a", "five"), text.findById("a").getOrThrow())
    }

    @Test
    fun `migrating a table already in shape changes nothing and warns about nothing`() = real {
        val name = table("players")
        database.repository<PlayerV2, String>(name).getOrThrow()
        warnings.clear()

        database.repository<PlayerV2, String>(name).getOrThrow().insert(PlayerV2("a")).getOrThrow()

        assertEquals(emptyList<String>(), warnings.toList())
    }

    @Test
    fun `a required property for a table with rows is refused before the table changes`() = real {
        val name = table("players")
        database.repository<PlayerV2, String>(name).getOrThrow().insert(PlayerV2("steve", 1)).getOrThrow()
        val before = database.inspect(name).getOrThrow()

        val refused = database.repository<PlayerV3, String>(name)

        val reasons = assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, refused).reasons
        assertTrue(reasons.any { "required" in it && "default" in it }, reasons.toString())
        assertEquals(before, database.inspect(name).getOrThrow())
        assertEquals(PlayerV2("steve", 1), database.repository<PlayerV2, String>(name).getOrThrow().findById("steve").getOrThrow())
    }

    private val items = listOf(
        Item("a", "Al", 5, Rank.MEMBER, 0.5f, active = true),
        Item("B", "al", 50, Rank.MODERATOR, 0.1f, active = false),
        Item("é", null, 500, Rank.MEMBER, 2.5f, active = true),
        Item("🎮", "100%", 50, Rank.MODERATOR, 0f, active = true),
        Item("Ａ", "A_l", -7, Rank.MEMBER, -1f, active = false),
        Item("z", "Zed", 0, Rank.MEMBER, 0.1f, active = true),
    )

    @Test
    fun `queries, counts, updates and deletes return what the fake returns`() = real {
        val engine = database.repository<Item, String>(table("items")).getOrThrow()
        val fake = FakeDatabase().repository<Item, String>("items").getOrThrow()
        engine.insertAll(items).getOrThrow()
        fake.insertAll(items).getOrThrow()
        val id = field<String>("id")
        val owner = field<String?>("owner")
        val amount = field<Long>("amount")
        val rank = field<Rank>("rank")
        val weight = field<Float>("weight")
        val active = field<Boolean>("active")
        val byId = id.ascending()
        val queries = listOf(
            Query.all().orderBy(byId),
            Query.where(amount ge 50).orderBy(id.descending()),
            Query.where((owner like "A%") or (owner like "%l")).orderBy(byId),
            Query.where(owner ne "Al").orderBy(byId),
            Query.where(owner lt "a").orderBy(owner.descending(), byId),
            Query.where(rank isIn listOf(Rank.MODERATOR)).orderBy(byId),
            Query.where(rank isIn emptyList()),
            Query.where(weight eq 0.1f).orderBy(byId),
            Query.where(weight gt 0.1f).orderBy(byId),
            Query.where(active eq true).orderBy(byId).limit(2).offset(1),
            Query.all().orderBy(byId).offset(4),
            Query.all().orderBy(byId).limit(0),
            Query.where(owner like likeLiteral("100%")),
            Query.where(owner like "A\\_l"),
            Query.where(owner like "A_l"),
            Query.where(owner eqIgnoreCase "aL").orderBy(byId),
            Query.where(owner isInIgnoreCase listOf("AL", "zED", "nobody")).orderBy(byId),
            Query.where(owner isInIgnoreCase emptyList()),
            Query.where(owner.isNull()),
            Query.where(owner eq "al"),
            Query.all().orderBy(owner.ascending(), byId),
            Query.all().orderBy(active.descending(), amount.ascending(), byId),
            Query.where((amount lt 10) and (active eq false)).orderBy(byId),
        )

        queries.forEach { query -> assertEquals(fake.select(query).getOrThrow(), engine.select(query).getOrThrow(), query.toString()) }
        assertEquals(fake.count(amount eq 50).getOrThrow(), engine.count(amount eq 50).getOrThrow())
        assertEquals(false, engine.exists(owner eq "nobody").getOrThrow())
        assertEquals(true, engine.exists(owner like "Z%").getOrThrow())
        val moderators = rank eq Rank.MODERATOR
        assertEquals(2, engine.update(moderators, owner setTo null, amount setTo 1).getOrThrow())
        fake.update(moderators, owner setTo null, amount setTo 1).getOrThrow()
        assertEquals(fake.select(queries.first()).getOrThrow(), engine.select(queries.first()).getOrThrow())
        assertEquals(3, engine.delete((amount eq 1) or (weight lt 0f)).getOrThrow())
        fake.delete((amount eq 1) or (weight lt 0f)).getOrThrow()
        assertEquals(fake.select(queries.first()).getOrThrow(), engine.select(queries.first()).getOrThrow())
        val raise = (active eq true) or owner.isNull()
        assertEquals(
            fake.updateAndGet(raise, amount plus 10L, owner setTo "raised").getOrThrow().sortedBy { it.id },
            engine.updateAndGet(raise, amount plus 10L, owner setTo "raised").getOrThrow().sortedBy { it.id },
        )
        assertEquals(fake.select(queries.first()).getOrThrow(), engine.select(queries.first()).getOrThrow())
    }

    @Test
    fun `generated keys count up from one and are not reused after a delete`() = real {
        val tickets = database.repository<Ticket, Long>(table("tickets")).getOrThrow()

        val keys = (1..3).map { tickets.insertAndGetKey(Ticket(subject = "t$it")).getOrThrow() }
        tickets.deleteById(3).getOrThrow()
        val next = tickets.insertAndGetKey(Ticket(subject = "again")).getOrThrow()

        assertEquals(listOf(1L, 2L, 3L), keys)
        assertEquals(4L, next)
        assertEquals(Ticket(4, "again"), tickets.findById(4).getOrThrow())
    }

    private fun scripts(players: String) = listOf(
        MigrationScript.parse(1, "create players", "CREATE TABLE $players (id VARCHAR(64) PRIMARY KEY, coins INTEGER NOT NULL);"),
        MigrationScript.parse(2, "seed players", "INSERT INTO $players VALUES ('steve', 5); INSERT INTO $players VALUES ('alex', 7);"),
    )

    @Test
    fun `versioned scripts apply once, in order, and an edited one is refused with nothing run`() = real {
        val history = table("history")
        val players = table("mplayers")
        val scripts = scripts(players)

        assertEquals(listOf(1, 2), database.migrate(scripts.reversed(), history).getOrThrow().applied)
        assertEquals(emptyList<Int>(), database.migrate(scripts, history).getOrThrow().applied)

        val edited = MigrationScript.parse(2, "seed players", "INSERT INTO $players VALUES ('steve', 6);")
        val bonus = MigrationScript.parse(3, "bonus", "UPDATE $players SET coins = coins + 1;")
        val refused = database.migrate(listOf(scripts[0], edited, bonus), history)

        assertEquals(2, assertInstanceOf(DatabaseFailure.MigrationRefused::class.java, refused).version)
        assertEquals(listOf(3), database.migrate(scripts + bonus, history).getOrThrow().applied)
        assertEquals(Player("steve", 6), database.repository<Player, String>(players).getOrThrow().findById("steve").getOrThrow())
    }

    @Test
    fun `a failing script rolls back where the engine can and blocks the next run where it cannot`() = real {
        val history = table("history")
        val extra = table("extra")
        val create = "CREATE TABLE $extra (id INTEGER PRIMARY KEY)"
        val broken = MigrationScript(1, "extra", listOf(create, "UPDATE nowhere_at_all SET x = 1"))

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, database.migrate(listOf(broken), history))

        val retry = database.migrate(listOf(MigrationScript(1, "extra", listOf(create))), history)
        if (settings.driver.dialect.transactionalDdl) {
            assertEquals(listOf(1), retry.getOrThrow().applied)
        } else {
            assertEquals(1, assertInstanceOf(DatabaseFailure.MigrationRefused::class.java, retry).version)
        }
    }

    @Test
    fun `two servers migrating one database at once apply each script exactly once`() = real {
        val history = table("history")
        val players = table("rplayers")
        val other = Database.open(scope, settings).getOrThrow()
        try {
            val reports = listOf(async { database.migrate(scripts(players), history) }, async { other.migrate(scripts(players), history) })
                .map { it.await().getOrThrow() }

            assertEquals(listOf(1, 2), reports.flatMap { it.applied }.sorted())
            assertEquals(2L, database.repository<Player, String>(players).getOrThrow().count().getOrThrow())
        } finally {
            other.close()
        }
    }

    @Test
    fun `a unique index refuses repeated values exactly and rows with null never conflict`() = real {
        val votes = database.repository<Vote, Long>(table("votes")) {
            unique("player", "site")
            index("day")
        }.getOrThrow()
        votes.insert(Vote(1, "stëve 🎮", "planet", day = 1)).getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, votes.insert(Vote(2, "stëve 🎮", "planet", day = 2)))
        votes.insert(Vote(3, "Stëve 🎮", "planet", day = 3)).getOrThrow()
        votes.insert(Vote(4, "stëve 🎮 ", "planet", day = 4)).getOrThrow()
        votes.insertAll(listOf(Vote(5, "alex", null, day = 5), Vote(6, "alex", null, day = 6))).getOrThrow()
        assertInstanceOf(
            DatabaseFailure.ConstraintViolated::class.java,
            votes.update(field<Long>("day") eq 3L, field<String>("player") setTo "stëve 🎮"),
        )
        votes.insert(Vote(7, "🎮".repeat(255), "planet", day = 7)).getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, votes.insert(Vote(8, "x".repeat(256), "planet", day = 8)))

        assertEquals(6L, votes.count().getOrThrow())
    }

    @Test
    fun `two servers declaring one index at once both open and a later open keeps it`() = real {
        val name = table("votes")
        database.repository<Vote, Long>(name).getOrThrow().insert(Vote(1, "steve", "planet", day = 1)).getOrThrow()
        val other = Database.open(scope, settings).getOrThrow()
        try {
            listOf(
                async { database.repository<Vote, Long>(name) { unique("day") } },
                async { other.repository<Vote, Long>(name) { unique("day") } },
            ).forEach { it.await().getOrThrow() }

            val votes = database.repository<Vote, Long>(name) { unique("day") }.getOrThrow()
            assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, votes.insert(Vote(2, "alex", "planet", day = 1)))
        } finally {
            other.close()
        }
    }

    @Test
    fun `a unique index over rows that already repeat fails the repository and the rows stay`() = real {
        val name = table("votes")
        database.repository<Vote, Long>(name).getOrThrow()
            .insertAll(listOf(Vote(1, "steve", "planet", day = 1), Vote(2, "alex", "planet", day = 1)))
            .getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, database.repository<Vote, Long>(name) { unique("day") })
        assertEquals(2L, database.repository<Vote, Long>(name).getOrThrow().count().getOrThrow())
    }

    private suspend fun execute(sql: String) {
        database.connection { connection -> connection.createStatement().use { it.execute(sql) } }.getOrThrow()
    }

    @Test
    fun `columns added beside old rows hold the default as NOT NULL and an increment counts from it`() = real {
        val name = table("players")
        database.repository<PlayerV1, String>(name).getOrThrow().insert(PlayerV1("steve", 5)).getOrThrow()

        val v2 = database.repository<PlayerV2, String>(name).getOrThrow()
        v2.update(field(PlayerV2::id) eq "steve", field(PlayerV2::kills) plus 1).getOrThrow()

        assertEquals(PlayerV2("steve", 5, kills = 1), v2.findById("steve").getOrThrow())
        assertEquals(1L, v2.count(field(PlayerV2::displayName) eq "").getOrThrow())
        assertFalse(checkNotNull(database.inspect(name).getOrThrow()).columns.single { it.name == "kills" }.isNullable)
    }

    @Test
    fun `rows a nullable column of a required property left null are filled with its default when the repository opens`() = real {
        val name = table("players")
        database.repository<PlayerV1, String>(name).getOrThrow().insert(PlayerV1("steve", 5)).getOrThrow()
        execute("ALTER TABLE ${database.quote(name)} ADD COLUMN ${database.quote("kills")} INTEGER")

        assertTrue("kills" in database.plan<PlayerV2, String>(name).getOrThrow().filledColumns.map { it.column })
        val v2 = database.repository<PlayerV2, String>(name).getOrThrow()

        assertEquals(1L, v2.count(field(PlayerV2::kills) eq 0).getOrThrow())
        assertTrue(database.plan<PlayerV2, String>(name).getOrThrow().isCurrent)
    }

    @Test
    fun `caseWhen rolls a daily counter over in one statement and the other assignments still apply`() = real {
        val counters = database.repository<DailyCounter, String>(table("counters")).getOrThrow()
        counters.insertAll(listOf(DailyCounter("a", 3, "d1", 3), DailyCounter("b", 5, "d2", 5))).getOrThrow()
        val daily = field(DailyCounter::daily)
        val day = field(DailyCounter::day)

        val updated = counters.update(
            daily ge 0,
            caseWhen(day eq "d2", daily plus 1, daily setTo 1),
            field(DailyCounter::total) plus 1,
            day setTo "d2",
        ).getOrThrow()

        assertEquals(2, updated)
        assertEquals(DailyCounter("a", 1, "d2", 4), counters.findById("a").getOrThrow())
        assertEquals(DailyCounter("b", 6, "d2", 6), counters.findById("b").getOrThrow())
    }

    @Test
    fun `an index already there under another name counts as the declared one and the engine is named`() = real {
        val name = table("votes")
        database.repository<Vote, Long>(name).getOrThrow()
        execute("CREATE INDEX ${database.quote("${name}_by_hand")} ON ${database.quote(name)} (${database.quote("day")})")
        val declared = RepositoryOptions(tableIndexes { index("day") })

        assertEquals(emptyList<String>(), database.plan<Vote, Long>(name, declared).getOrThrow().createdIndexes)
        database.repository<Vote, Long>(name, declared).getOrThrow()

        assertEquals(1, checkNotNull(database.inspect(name).getOrThrow()).indexes.count { it.columns == listOf("day") })
        assertTrue(database.engine != null)
    }

    @Test
    fun `a text column an older version made shorter than a new table's is reported until it is changed as told`() = real {
        val name = table("votes")
        database.repository<Vote, Long>(name).getOrThrow()
        assertEquals(emptyList<String>(), database.plan<Vote, Long>(name).getOrThrow().drift)
        if (database.engine != DatabaseEngine.MYSQL && database.engine != DatabaseEngine.MARIADB) return@real
        val change = "ALTER TABLE ${database.quote(name)} MODIFY COLUMN ${database.quote("site")}"
        execute("$change VARCHAR(255)")

        val drift = database.plan<Vote, Long>(name).getOrThrow().drift.single()
        assertTrue("$name.site is VARCHAR" in drift, drift)
        execute("$change ${drift.substringAfter("Change it to ").substringBefore(" in SQL")}")

        assertEquals(emptyList<String>(), database.plan<Vote, Long>(name).getOrThrow().drift)
    }

    @Test
    fun `at read committed a row every transaction changes after reading is counted without a conflict`() = real {
        val counters = database.repository<DailyCounter, String>(table("counters")).getOrThrow()
        counters.insert(DailyCounter("party")).getOrThrow()
        val options = TransactionOptions(isolation = Isolation.READ_COMMITTED)

        val outcomes = List(24) {
            async {
                database.transaction(options) {
                    counters.findById("party").getOrThrow()
                    counters.update(field(DailyCounter::id) eq "party", field(DailyCounter::total) plus 1).getOrThrow()
                }
            }
        }.awaitAll()

        outcomes.forEach { it.getOrThrow() }
        assertEquals(24, counters.findById("party").getOrThrow()?.total)
    }

    // MySQL and MariaDB refuse, in strict mode, an insert that leaves out a NOT NULL column with no default.
    private suspend fun insertLeavingOut(table: String, sql: String) {
        database.connection { connection ->
            connection.createStatement().use { statement ->
                if (database.engine == DatabaseEngine.MYSQL || database.engine == DatabaseEngine.MARIADB) {
                    statement.execute("SET SESSION sql_mode = 'STRICT_ALL_TABLES'")
                }
                statement.executeUpdate("INSERT INTO ${database.quote(table)} $sql")
            }
        }.getOrThrow()
    }

    @Test
    fun `code that does not know the added columns can still insert, in strict mode too`() = real {
        val name = table("players")
        database.repository<PlayerV1, String>(name).getOrThrow().insert(PlayerV1("steve", 5)).getOrThrow()
        val v2 = database.repository<PlayerV2, String>(name).getOrThrow()

        insertLeavingOut(name, "(${database.quote("id")}, ${database.quote("coins")}) VALUES ('alex', 3)")

        assertEquals(PlayerV2("alex", 3), v2.findById("alex").getOrThrow())
        assertEquals(2L, v2.count(field(PlayerV2::displayName) eq "").getOrThrow())
    }

    @Test
    fun `a backfill derives the old rows' values from another column, and later inserts that leave it out still succeed`() = real {
        val name = table("players")
        database.repository<PlayerV1, String>(name).getOrThrow()
            .insertAll(listOf(PlayerV1("steve", 5), PlayerV1("alex", 0))).getOrThrow()
        val veteran = field(RewardedPlayer::veteran)
        val rank = field(RewardedPlayer::rank)
        val coins = field(RewardedPlayer::coins)
        val options = RepositoryOptions(
            backfills = listOf(
                Backfill.of(caseWhen(coins gt 0, veteran setTo true, veteran setTo false)),
                Backfill.of(caseWhen(coins gt 0, rank setTo "veteran", rank setTo "member")),
            ),
        )

        val plan = database.plan<RewardedPlayer, String>(name, options).getOrThrow()
        val players = database.repository<RewardedPlayer, String>(name, options).getOrThrow()
        val current = database.plan<RewardedPlayer, String>(name, options).getOrThrow()
        insertLeavingOut(name, "(${database.quote("id")}, ${database.quote("coins")}) VALUES ('new', 9)")

        assertEquals(listOf("veteran", "rank").map { ColumnFill(it, ColumnFill.Source.BACKFILL) }, plan.filledColumns)
        assertEquals(RewardedPlayer("steve", 5, veteran = true, rank = "veteran"), players.findById("steve").getOrThrow())
        assertEquals(RewardedPlayer("alex", 0, veteran = false, rank = "member"), players.findById("alex").getOrThrow())
        assertEquals(RewardedPlayer("new", 9), players.findById("new").getOrThrow())
        assertTrue(current.isCurrent, current.toString())
    }

    @Test
    fun `an aggregation groups text by exact value and ranks groups by what it computed`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        entries.insertAll(
            listOf(Entry(1, "steve", 10), Entry(2, "Steve", 4), Entry(3, "steve ", 1), Entry(4, "steve", 7), Entry(5, "alex", 30)),
        ).getOrThrow()
        val account = field<String>("account")
        val amount = field<Long>("amount")
        val rows = Aggregate.count()
        val total = amount.sum()
        val largest = amount.max()

        val ranked = entries.aggregate(
            Aggregation.of(rows, total, largest).groupBy(account).orderBy(rows.descending(), account.ascending()),
        ).getOrThrow()

        assertEquals(listOf("steve", "Steve", "alex", "steve "), ranked.map { it[account] })
        assertEquals(listOf(2L, 1L, 1L, 1L), ranked.map { it[rows] })
        assertEquals(listOf(17L, 4L, 30L, 1L), ranked.map { it[total] })
        assertEquals(listOf<Long?>(10, 4, 30, 1), ranked.map { it[largest] })
        assertEquals(4L, entries.aggregate(account.countDistinct()).getOrThrow())
        assertEquals("steve ", entries.aggregate(account.max()).getOrThrow())
        assertEquals(0L, entries.aggregate(amount.sum(), account eq "nobody").getOrThrow())
        assertNull(entries.aggregate(amount.min(), account eq "nobody").getOrThrow())
    }

    @Test
    fun `of many racing inserts of one key exactly one is added, and inside a transaction a taken key does not fail it`() = real {
        val entries = database.repository<Entry, Long>(table("entries")) { unique("account") }.getOrThrow()

        val added = (1..40).map { attempt -> async { entries.insertIfAbsent(Entry(1, "racer-$attempt", 1)).getOrThrow() } }.awaitAll()
        val inside = database.transaction {
            val taken = entries.insertIfAbsent(Entry(2, entries.findById(1).getOrThrow()?.account ?: "none", 5)).getOrThrow()
            entries.insert(Entry(3, "after", 3)).getOrThrow()
            taken
        }.getOrThrow()

        assertEquals(1, added.count { it })
        assertFalse(inside)
        assertEquals(2L, entries.count().getOrThrow())
    }

    @Test
    fun `a transaction that lost a race to insert a row runs again with onConstraint and finds it`() = real {
        val entries = database.repository<Entry, Long>(table("entries")).getOrThrow()
        entries.insert(Entry(1, "steve", 5)).getOrThrow()
        val amount = field<Long>("amount")
        val runs = AtomicInteger()
        val options = TransactionOptions(retry = TransactionRetry(maxAttempts = 3, initialBackoff = 1.milliseconds, onConstraint = true))

        database.transaction(options) {
            if (runs.incrementAndGet() == 1) {
                entries.insert(Entry(1, "steve", 1)).getOrThrow()
            } else {
                entries.update(field<Long>("id") eq 1L, amount plus 1L).getOrThrow()
            }
        }.getOrThrow()

        assertEquals(2, runs.get())
        assertEquals(Entry(1, "steve", 6), entries.findById(1).getOrThrow())
    }

    @Test
    fun `an upsert never writes over another row that holds its unique value, alone or in a batch`() = real {
        val accounts = database.repository<Entry, Long>(table("accounts")) { unique("account") }.getOrThrow()
        val stored = listOf(Entry(1, "steve", 100), Entry(2, "alex", 5))
        accounts.insertAll(stored).getOrThrow()

        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, accounts.upsert(Entry(3, "steve", 1)))
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, accounts.upsert(Entry(2, "steve", 1)))
        val batch = listOf(Entry(4, "eve", 1), Entry(1, "steve", 7), Entry(3, "alex", 1), Entry(5, "bob", 1))
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, accounts.upsertAll(batch))
        assertEquals(stored, accounts.findAll().getOrThrow().sortedBy { it.id })

        accounts.upsert(Entry(1, "steve", 50)).getOrThrow()
        accounts.upsertAll(listOf(Entry(2, "alexandra", 6), Entry(3, "alex", 1))).getOrThrow()
        assertEquals(
            listOf(Entry(1, "steve", 50), Entry(2, "alexandra", 6), Entry(3, "alex", 1)),
            accounts.findAll().getOrThrow().sortedBy { it.id },
        )
    }

    @Test
    fun `a table opened for the first time inside a transaction never commits the writes before it`() = real {
        val wallets = database.repository<Player, String>(table("wallets")).getOrThrow()
        val created = table("purchases")
        wallets.insert(Player("a", 100)).getOrThrow()
        val commitsSchema = database.engine == DatabaseEngine.MYSQL || database.engine == DatabaseEngine.MARIADB

        val outcome = database.transaction {
            wallets.update(field<String>("id") eq "a", field<Int>("coins") minus 60).getOrThrow()
            val opened = database.repository<Entry, Long>(created)
            if (commitsSchema) assertInstanceOf(DatabaseFailure.SchemaRefused::class.java, opened) else opened.getOrThrow()
            error("the purchase failed")
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, outcome)
        assertEquals(100, wallets.findById("a").getOrThrow()?.coins)
        assertFalse(database.tableExists(created).getOrThrow())
        // A table that needs no change opens inside a transaction on every engine.
        database.repository<Entry, Long>(created).getOrThrow()
        database.transaction { database.repository<Entry, Long>(created).getOrThrow().insert(Entry(1, "a", 1)).getOrThrow() }.getOrThrow()
    }

    @Test
    fun `tables are found and counted by name, and renamed all or none, their derived indexes following them`() = real {
        val live = table("live")
        val archive = table("archive")
        val spare = table("spare")
        database.repository<Entry, Long>(live) { unique("account") }.getOrThrow().insert(Entry(1, "steve", 5)).getOrThrow()
        database.repository<Entry, Long>(spare).getOrThrow()

        assertTrue(database.tableExists(live).getOrThrow())
        assertFalse(database.tableExists(archive).getOrThrow())
        assertEquals(1L, database.rowCount(live).getOrThrow())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, database.renameTables(live to archive, spare to archive))
        assertTrue(database.tableExists(live).getOrThrow())

        database.renameTables(live to archive).getOrThrow()
        val fresh = database.repository<Entry, Long>(live) { unique("account") }.getOrThrow()
        fresh.insert(Entry(9, "steve", 1)).getOrThrow()
        val archived = database.repository<Entry, Long>(archive) { unique("account") }.getOrThrow()

        assertEquals(listOf(Entry(1, "steve", 5)), archived.findAll().getOrThrow())
        assertEquals(1L, database.rowCount(live).getOrThrow())
        assertInstanceOf(DatabaseFailure.ConstraintViolated::class.java, archived.insert(Entry(2, "steve", 1)))
        if (database.engine == DatabaseEngine.MYSQL || database.engine == DatabaseEngine.MARIADB) {
            val inside = database.transaction { database.renameTables(archive to spare) }
            assertInstanceOf(IllegalStateException::class.java, assertInstanceOf(SculkFailure.OperationFailed::class.java, inside).cause)
        }
    }
}
