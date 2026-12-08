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
