package studio.sculk.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StatementsTest {
    @Serializable
    data class Order(@Id val key: String, val group: Int, val note: String? = null)

    private val schema = EntitySchema.of(serializer<Order>(), String.serializer(), "order")
    private val statements = Statements(AnsiDialect, schema)

    @Test
    fun `create table quotes every name and marks the key not null`() {
        assertEquals(
            """CREATE TABLE IF NOT EXISTS "order" ("key" TEXT NOT NULL PRIMARY KEY, "group" INTEGER NOT NULL, "note" TEXT)""",
            statements.createTable,
        )
    }

    @Test
    fun `every value is a parameter`() {
        assertEquals("""INSERT INTO "order" ("key", "group", "note") VALUES (?, ?, ?)""", statements.insert)
        assertEquals("""SELECT "key", "group", "note" FROM "order" WHERE "key" = ?""", statements.findById)
        assertEquals("""DELETE FROM "order" WHERE "key" = ?""", statements.deleteById)
        assertEquals(
            """SELECT "key", "group", "note" FROM "order" WHERE "group" = ?""",
            statements.findBy(schema.columns[1], isNull = false),
        )
    }

    @Test
    fun `matching null uses IS NULL because a bound null equals nothing`() {
        assertEquals(
            """SELECT "key", "group", "note" FROM "order" WHERE "note" IS NULL""",
            statements.findBy(schema.columns[2], isNull = true),
        )
    }

    @Test
    fun `an added column is nullable so rows already in the table stay valid`() {
        assertEquals("""ALTER TABLE "order" ADD COLUMN "group" INTEGER""", statements.addColumn(schema.columns[1]))
    }

    @Serializable
    data class Defaulted(
        @Id val key: String,
        val count: Long = 0,
        val title: String = "Voter's pick",
        val path: String = "a\\b",
        val bonus: Int? = 4,
        val note: String? = null,
    )

    @Test
    fun `an added column takes its property's constant default and NOT NULL, or is filled when no literal holds it`() {
        val defaulted = EntitySchema.of(serializer<Defaulted>(), String.serializer(), "players")
        val statements = Statements(AnsiDialect, defaulted)
        val (count, title, path, bonus, note) = defaulted.columns.drop(1)

        assertEquals("""ALTER TABLE "players" ADD COLUMN "count" BIGINT NOT NULL DEFAULT 0""", statements.addColumn(count))
        assertEquals("""ALTER TABLE "players" ADD COLUMN "title" TEXT NOT NULL DEFAULT 'Voter''s pick'""", statements.addColumn(title))
        assertEquals("""ALTER TABLE "players" ADD COLUMN "path" TEXT""", statements.addColumn(path))
        assertEquals("""ALTER TABLE "players" ADD COLUMN "bonus" INTEGER DEFAULT 4""", statements.addColumn(bonus))
        assertEquals("""ALTER TABLE "players" ADD COLUMN "note" TEXT""", statements.addColumn(note))
        assertEquals("""UPDATE "players" SET "path" = ? WHERE "path" IS NULL""", statements.fill(path))
    }

    @Test
    fun `the upsert updates every column but the key in place`() {
        assertEquals(
            """INSERT INTO "order" ("key", "group", "note") VALUES (?, ?, ?) ON CONFLICT ("key") DO UPDATE SET "group" = excluded."group", "note" = excluded."note"""",
            statements.upsert,
        )
    }

    @Test
    fun `a quote inside an identifier is doubled`() {
        assertEquals("\"a\"\"b\"", DriverSupport.quote("a\"b", '"'))
        assertEquals("`a``b`", DriverSupport.quote("a`b", '`'))
    }
}
