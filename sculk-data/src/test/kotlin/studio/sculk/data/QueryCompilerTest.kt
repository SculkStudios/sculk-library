package studio.sculk.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class QueryCompilerTest {
    @Serializable
    data class Order(@Id val key: String, val group: Int, val note: String? = null, val weight: Float = 0f, val rank: Rank = Rank.MEMBER)

    @Serializable
    data class Ticket(@Id @GeneratedKey val id: Long = 0, val subject: String)

    private val schema = EntitySchema.of(serializer<Order>(), String.serializer(), "order")
    private val compiler = QueryCompiler(AnsiDialect, schema)
    private val group = field<Int>("group")
    private val note = field<String?>("note")
    private val rank = field<Rank>("rank")

    private fun Sql.values(): List<Any?> = parameters.map { it.value }

    @Test
    fun `a distinct count uses a quoted column and keeps the filter parameterised`() {
        val sql = compiler.aggregate(Aggregation.of(note.countDistinct()).where(group gt 2))

        assertEquals(
            """SELECT COUNT(DISTINCT "note") AS "sculk_aggregate_1" FROM "order" WHERE "group" > ?""",
            sql.text,
        )
        assertEquals(listOf(2), sql.values())
    }

    @Test
    fun `conditions compile to quoted identifiers and one parameter per value`() {
        val sql = compiler.select(Query.where(((group gt 3) and (note like "a%")) or (rank isIn listOf(Rank.MEMBER, Rank.MODERATOR))))

        assertEquals(
            """SELECT "key", "group", "note", "weight", "rank" FROM "order" WHERE (("group" > ? AND "note" LIKE ?) OR "rank" IN (?, ?))""",
            sql.text,
        )
        assertEquals(listOf(3, "a%", "MEMBER", "moderator"), sql.values())
    }

    @Test
    fun `a value that looks like SQL stays a parameter`() {
        val sql = compiler.delete(note eq "'; DROP TABLE \"order\"; --")

        assertEquals("""DELETE FROM "order" WHERE "note" = ?""", sql.text)
        assertEquals(listOf("'; DROP TABLE \"order\"; --"), sql.values())
    }

    @Test
    fun `null comparisons become IS NULL and ne on a nullable column also matches null`() {
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE "note" IS NULL""", compiler.count(note eq null).text)
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE "note" IS NOT NULL""", compiler.count(note ne null).text)
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE ("note" <> ? OR "note" IS NULL)""", compiler.count(note ne "x").text)
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE "group" <> ?""", compiler.count(group ne 1).text)
    }

    @Test
    fun `an empty isIn matches nothing without a parameter`() {
        val sql = compiler.count(group isIn emptyList())

        assertEquals("""SELECT COUNT(*) FROM "order" WHERE 1 = 0""", sql.text)
        assertEquals(emptyList<Any?>(), sql.values())
    }

    @Test
    fun `text compared without case is lowered by the engine on both sides and stays a parameter`() {
        val one = compiler.count(note eqIgnoreCase "Steve' OR 1=1")
        val several = compiler.count(note isInIgnoreCase listOf("Steve", "Alex", "Steve"))

        assertEquals("""SELECT COUNT(*) FROM "order" WHERE LOWER("note") IN (LOWER(?))""", one.text)
        assertEquals(listOf("Steve' OR 1=1"), one.values())
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE LOWER("note") IN (LOWER(?), LOWER(?))""", several.text)
        assertEquals(listOf("Steve", "Alex"), several.values())
        assertEquals("""SELECT COUNT(*) FROM "order" WHERE 1 = 0""", compiler.count(note isInIgnoreCase emptyList()).text)
        assertThrows<IllegalArgumentException> { note isInIgnoreCase List(1001) { "$it" } }
        assertThrows<IllegalArgumentException> { compiler.count(field<String>("missing") eqIgnoreCase "x") }
    }

    @Test
    fun `order, limit and offset follow the dialect and bind their numbers`() {
        val sql = compiler.select(Query.all().orderBy(group.descending(), note.ascending()).limit(10).offset(20))

        assertEquals(
            """SELECT "key", "group", "note", "weight", "rank" FROM "order" ORDER BY "group" DESC, "note" ASC LIMIT ? OFFSET ?""",
            sql.text,
        )
        assertEquals(listOf<Any>(10, 20L), sql.values())
    }

    @Test
    fun `exists selects at most one row and update binds the assignments before the condition`() {
        assertEquals("""SELECT 1 FROM "order" WHERE "group" = ? LIMIT ?""", compiler.exists(group eq 1).text)

        val update = compiler.update(group lt 5, listOf(note setTo null, rank setTo Rank.MODERATOR))

        assertEquals("""UPDATE "order" SET "note" = ?, "rank" = ? WHERE "group" < ?""", update.text)
        assertEquals(listOf(null, "moderator", 5), update.values())
    }

    @Test
    fun `plus and minus change the column in the engine instead of writing a value read earlier`() {
        val update = compiler.update((group ge 60), listOf(group minus 60, field<Float>("weight") plus 1.5f))

        assertEquals(
            """UPDATE "order" SET "group" = COALESCE("group", 0) - ?, "weight" = COALESCE("weight", 0) + ? WHERE "group" >= ?""",
            update.text,
        )
        assertEquals(listOf(60, 1.5f, 60), update.values())
    }

    @Test
    fun `caseWhen compiles to CASE WHEN with its parameters in reading order, nested cases included`() {
        val weight = field<Float>("weight")
        val update = compiler.update(
            group eq 1,
            listOf(
                caseWhen(note eq "a", weight plus 1f, caseWhen(rank eq Rank.MODERATOR, weight setTo 2f, weight minus 3f)),
                note setTo "a",
            ),
        )

        assertEquals(
            """UPDATE "order" SET "weight" = CASE WHEN "note" = ? THEN COALESCE("weight", 0) + ? ELSE CASE WHEN "rank" = ? """ +
                """THEN ? ELSE COALESCE("weight", 0) - ? END END, "note" = ? WHERE "group" = ?""",
            update.text,
        )
        assertEquals(listOf("a", 1f, "moderator", 2f, 3f, "a", 1), update.values())
        val readsEarlierAssignment = caseWhen(note eq "a", weight plus 1f, weight setTo 0f)
        assertThrows<IllegalArgumentException> { compiler.update(group eq 1, listOf(note setTo "a", readsEarlierAssignment)) }
    }

    @Test
    fun `plus and minus refuse text, booleans and a null delta`() {
        assertThrows<IllegalArgumentException> { note plus "x" }
        assertThrows<IllegalArgumentException> { field<Boolean>("flag") minus true }
        assertThrows<IllegalArgumentException> { field<Int?>("group") plus null }
    }

    @Test
    fun `a locking query ends in the dialect's row lock`() {
        val sql = compiler.select(Query.where(group eq 1).limit(1).forUpdate())

        assertEquals("""SELECT "key", "group", "note", "weight", "rank" FROM "order" WHERE "group" = ? LIMIT ? FOR UPDATE""", sql.text)
    }

    @Test
    fun `properties the entity lacks or values of another type are refused before any SQL`() {
        assertThrows<IllegalArgumentException> { compiler.count(field<Int>("missing") eq 1) }
        assertThrows<IllegalArgumentException> { compiler.count(field<String>("group") eq "1") }
        assertThrows<IllegalArgumentException> { compiler.select(Query.all().orderBy(field<Long>("group").ascending())) }
    }

    @Test
    fun `the key, a repeated property and null into a required column cannot be set`() {
        assertThrows<IllegalArgumentException> { compiler.update(group eq 1, listOf(field<String>("key") setTo "x")) }
        assertThrows<IllegalArgumentException> { compiler.update(group eq 1, listOf(group setTo 1, group setTo 2)) }
        assertThrows<IllegalArgumentException> { compiler.update(group eq 1, listOf(field<Int?>("group") setTo null)) }
        assertThrows<IllegalArgumentException> { compiler.update(group eq 1, emptyList()) }
    }

    @Test
    fun `comparisons with null, malformed patterns and huge isIn lists are refused`() {
        assertThrows<IllegalArgumentException> { note lt null }
        assertThrows<IllegalArgumentException> { note like "ends in \\" }
        assertThrows<IllegalArgumentException> { note isIn listOf("a", null) }
        assertThrows<IllegalArgumentException> { group isIn (1..1001).toList() }
        assertThrows<IllegalArgumentException> { Query.all().limit(-1) }
    }

    @Test
    fun `likeLiteral escapes the wildcards so the text matches only itself`() {
        assertEquals("100\\% \\_off\\\\", likeLiteral("100% _off\\"))
        assertEquals("[*]a?b[[]%", DriverSupport.globPattern(likeLiteral("*a") + "_b[" + "\\%"))
    }

    @Test
    fun `a generated key is left to the engine on insert and returned`() {
        val tickets = EntitySchema.of(serializer<Ticket>(), Long.serializer(), "tickets")
        val statements = Statements(AnsiDialect, tickets)

        assertEquals(
            """CREATE TABLE IF NOT EXISTS "tickets" ("id" BIGINT GENERATED PRIMARY KEY, "subject" TEXT NOT NULL)""",
            statements.createTable,
        )
        assertEquals("""INSERT INTO "tickets" ("subject") VALUES (?) RETURNING "id"""", statements.insertGenerated)
    }

    @Serializable
    data class TextKey(@Id @GeneratedKey val id: String, val a: Int)

    @Serializable
    data class OnlyKey(@Id @GeneratedKey val id: Long)

    @Test
    fun `only an Int or Long key of an entity with other properties can be generated`() {
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<TextKey>(), String.serializer(), "t") }
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<OnlyKey>(), Long.serializer(), "t") }
    }
}
