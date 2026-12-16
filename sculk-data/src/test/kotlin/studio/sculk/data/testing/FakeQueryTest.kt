package studio.sculk.data.testing

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.data.Account
import studio.sculk.data.Coins
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.GeneratedKey
import studio.sculk.data.Id
import studio.sculk.data.MigrationScript
import studio.sculk.data.Query
import studio.sculk.data.Rank
import studio.sculk.data.eqIgnoreCase
import studio.sculk.data.field
import studio.sculk.data.findBy
import studio.sculk.data.isInIgnoreCase
import studio.sculk.data.like
import studio.sculk.data.likeLiteral
import studio.sculk.data.repository
import studio.sculk.getOrThrow

class FakeQueryTest {
    @Serializable
    data class Ticket(@Id @GeneratedKey val id: Long = 0, val subject: String)

    @Serializable
    data class Renamed(@Id val id: String, @SerialName("display_name") val displayName: String)

    private val database = FakeDatabase()
    private val balance = field<Coins>("balance")
    private val level = field<Int>("level")
    private val nickname = field<String?>("nickname")
    private val rank = field<Rank>("rank")

    private val accounts = listOf(
        Account("a", Coins(5), Rank.MEMBER, active = true, level = 1, nickname = "Al"),
        Account("b", Coins(50), Rank.MODERATOR, active = true, level = 2, nickname = "al"),
        Account("c", Coins(500), Rank.MEMBER, active = false, level = 3, nickname = null),
        Account("d", Coins(50), Rank.MEMBER, active = true, level = 4, nickname = "100%"),
    )

    private suspend fun seeded() = database.repository<Account, String>("accounts").getOrThrow().also {
        it.insertAll(accounts).getOrThrow()
    }

    private fun List<Account>.ids() = map { it.id }

    @Test
    fun `conditions select the rows an engine would`() = runTest {
        val repository = seeded()

        assertEquals(listOf("b", "c", "d"), repository.select(balance ge Coins(50)).getOrThrow().ids())
        assertEquals(listOf("b", "d"), repository.select((balance eq Coins(50)) and (level gt 1)).getOrThrow().ids())
        assertEquals(listOf("a", "b"), repository.select((level lt 2) or (rank eq Rank.MODERATOR)).getOrThrow().ids())
        assertEquals(listOf("a", "c"), repository.select(level isIn listOf(1, 3, 9)).getOrThrow().ids())
        assertEquals(listOf("c"), repository.select(nickname.isNull()).getOrThrow().ids())
    }

    @Test
    fun `text compared without case finds every spelling and never a null`() = runTest {
        val repository = seeded()

        assertEquals(listOf("a", "b"), repository.select(nickname eqIgnoreCase "AL").getOrThrow().ids())
        assertEquals(listOf("a", "b", "d"), repository.select(nickname isInIgnoreCase listOf("aL", "100%")).getOrThrow().ids())
        assertEquals(emptyList<String>(), repository.select(nickname isInIgnoreCase emptyList()).getOrThrow().ids())
    }

    @Test
    fun `a property reference names the same column as its string and keeps the property's type`() = runTest {
        val repository = seeded()
        val byReference = field(Account::balance)

        assertEquals("balance", byReference.property)
        assertEquals(repository.select(balance ge Coins(50)).getOrThrow(), repository.select(byReference ge Coins(50)).getOrThrow())
        assertEquals(listOf("c"), repository.findBy(Account::nickname, null).getOrThrow().ids())
        repository.update(field(Account::id) eq "a", field(Account::level) plus 10).getOrThrow()
        assertEquals(11, repository.findById("a").getOrThrow()?.level)
    }

    @Test
    fun `a property renamed for storage must be named by its stored name`() = runTest {
        val tickets = database.repository<Renamed, String>("renamed").getOrThrow()

        assertThrows<IllegalArgumentException> { tickets.select(field(Renamed::displayName) eq "x") }
        assertEquals(0L, tickets.count(field<String>("display_name") eq "x").getOrThrow())
    }

    @Test
    fun `ne matches rows where the property is null, and comparisons never do`() = runTest {
        val repository = seeded()

        assertEquals(listOf("b", "c", "d"), repository.select(nickname ne "Al").getOrThrow().ids())
        assertEquals(listOf("b"), repository.select(nickname gt "Al").getOrThrow().ids())
        assertEquals(3L, repository.count(nickname.isNotNull()).getOrThrow())
    }

    @Test
    fun `like is case-sensitive and likeLiteral matches wildcards literally`() = runTest {
        val repository = seeded()

        assertEquals(listOf("a"), repository.select(nickname like "A%").getOrThrow().ids())
        assertEquals(listOf("a", "b"), repository.select(nickname like "_l").getOrThrow().ids())
        assertEquals(listOf("d"), repository.select(nickname like likeLiteral("100%")).getOrThrow().ids())
        assertEquals(emptyList<String>(), repository.select(nickname like likeLiteral("100") + "\\_").getOrThrow().ids())
    }

    @Test
    fun `order puts nulls first ascending and last descending, then limit and offset page`() = runTest {
        val repository = seeded()

        assertEquals(listOf("c", "d", "a", "b"), repository.select(Query.all().orderBy(nickname.ascending())).getOrThrow().ids())
        assertEquals(listOf("b", "a", "d", "c"), repository.select(Query.all().orderBy(nickname.descending())).getOrThrow().ids())
        val page = Query.all().orderBy(balance.descending(), level.ascending()).limit(2).offset(1)
        assertEquals(listOf("b", "d"), repository.select(page).getOrThrow().ids())
    }

    @Test
    fun `count, exists, update and delete touch only the matching rows`() = runTest {
        val repository = seeded()

        assertEquals(2L, repository.count(balance eq Coins(50)).getOrThrow())
        assertTrue(repository.exists(rank eq Rank.MODERATOR).getOrThrow())
        assertEquals(2, repository.update(balance eq Coins(50), rank setTo Rank.MODERATOR, nickname setTo null).getOrThrow())
        assertEquals(listOf("b", "d"), repository.select(rank eq Rank.MODERATOR).getOrThrow().ids())
        assertEquals(listOf("b", "c", "d"), repository.select(nickname.isNull()).getOrThrow().ids())
        assertEquals(3, repository.delete(rank eq Rank.MODERATOR or (level eq 1)).getOrThrow())
        assertEquals(listOf("c"), repository.select(Query.all()).getOrThrow().ids())
    }

    @Test
    fun `plus and minus apply on the stored value and a guard lets only a covered spend through`() = runTest {
        val repository = seeded()
        val id = field<String>("id")

        assertEquals(1, repository.update((id eq "b") and (balance ge Coins(30)), balance minus Coins(30), level plus 1).getOrThrow())
        assertEquals(0, repository.update((id eq "b") and (balance ge Coins(30)), balance minus Coins(30)).getOrThrow())
        val b = repository.findById("b").getOrThrow()
        assertEquals(Coins(20), b?.balance)
        assertEquals(3, b?.level)
    }

    @Test
    fun `plus past the largest value fails as the engines do`() = runTest {
        val repository = seeded()

        val overflow = repository.update(field<String>("id") eq "a", level plus Int.MAX_VALUE)

        assertInstanceOf(DatabaseFailure.QueryFailed::class.java, overflow)
        assertEquals(1, repository.findById("a").getOrThrow()?.level)
    }

    @Test
    fun `a locking select needs a transaction`() = runTest {
        val repository = seeded()

        assertThrows<IllegalStateException> { repository.select(Query.all().forUpdate()) }
        assertEquals(4, database.transaction { repository.select(Query.all().forUpdate()).getOrThrow() }.getOrThrow().size)
    }

    @Test
    fun `a property the entity lacks throws as on an engine`() = runTest {
        val repository = seeded()

        assertThrows<IllegalArgumentException> { repository.count(field<Int>("missing") eq 1) }
        assertThrows<IllegalArgumentException> { repository.select(field<String>("level") eq "1") }
    }

    @Test
    fun `generated keys count up and are not reused`() = runTest {
        val tickets = database.repository<Ticket, Long>("tickets").getOrThrow()

        assertEquals(1L, tickets.insertAndGetKey(Ticket(subject = "a")).getOrThrow())
        assertEquals(2L, tickets.insertAndGetKey(Ticket(id = 99, subject = "b")).getOrThrow())
        tickets.deleteById(2).getOrThrow()

        assertEquals(3L, tickets.insertAndGetKey(Ticket(subject = "c")).getOrThrow())
        assertEquals(Ticket(3, "c"), tickets.findById(3).getOrThrow())
        assertThrows<IllegalStateException> { database.repository<Account, String>("x").getOrThrow().insertAndGetKey(accounts[0]) }
    }

    @Test
    fun `migrate records scripts once and refuses an edited one as an engine does`() = runTest {
        val v1 = MigrationScript(1, "create", listOf("CREATE TABLE a (id INT)"))
        val v2 = MigrationScript(2, "add", listOf("ALTER TABLE a ADD b INT"))

        assertEquals(listOf(1, 2), database.migrate(listOf(v2, v1)).getOrThrow().applied)
        assertEquals(emptyList<Int>(), database.migrate(listOf(v1, v2)).getOrThrow().applied)

        val edited = database.migrate(listOf(v1, MigrationScript(2, "add", listOf("ALTER TABLE a ADD c INT"))))
        assertEquals(2, assertInstanceOf(DatabaseFailure.MigrationRefused::class.java, edited).version)
        val missing = database.migrate(listOf(v1))
        assertEquals(2, assertInstanceOf(DatabaseFailure.MigrationRefused::class.java, missing).version)
        val separate = database.migrate(listOf(v1, v2, MigrationScript(3, "c", listOf("SELECT 1"))), history = "other")
        assertEquals(listOf(1, 2, 3), separate.getOrThrow().applied)
    }

    @Test
    fun `a new script older than the latest applied one is refused`() = runTest {
        val v1 = MigrationScript(1, "a", listOf("SELECT 1"))
        val v3 = MigrationScript(3, "c", listOf("SELECT 3"))
        database.migrate(listOf(v1, v3)).getOrThrow()

        val outcome = database.migrate(listOf(v1, MigrationScript(2, "b", listOf("SELECT 2")), v3))

        assertEquals(2, assertInstanceOf(DatabaseFailure.MigrationRefused::class.java, outcome).version)
        assertThrows<IllegalArgumentException> { database.migrate(listOf(v1, v1)) }
    }
}
