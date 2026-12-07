package studio.sculk.data.postgres

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.data.ColumnType
import studio.sculk.getOrThrow
import java.sql.SQLException

class PostgresTest {
    @Test
    fun `the driver class is the one the PostgreSQL driver ships`() {
        assertTrue(java.sql.Driver::class.java.isAssignableFrom(Class.forName(Postgres.driverClassName)))
    }

    @Test
    fun `a server config points at the database and batches as multi-row inserts`() {
        val config = Postgres.prepare(Postgres.server("db", "game", "sculk", Secret("p")).getOrThrow())

        assertEquals("jdbc:postgresql://db:5432/game", config.url)
        assertEquals("true", config.properties["reWriteBatchedInserts"])
        assertInstanceOf(SculkFailure.InvalidInput::class.java, Postgres.server("db", "game", "sculk", Secret("p"), port = 0))
    }

    @Test
    fun `columns use PostgreSQL's own types`() {
        assertEquals("BOOLEAN", PostgresDialect.columnType(ColumnType.BOOLEAN, key = false))
        assertEquals("REAL", PostgresDialect.columnType(ColumnType.REAL, key = false))
        assertEquals("DOUBLE PRECISION", PostgresDialect.columnType(ColumnType.DOUBLE, key = false))
        assertEquals("TEXT", PostgresDialect.columnType(ColumnType.TEXT, key = true))
    }

    @Test
    fun `the upsert updates in place on a key conflict`() {
        assertEquals(
            "INSERT INTO \"t\" (\"id\", \"a\") VALUES (?, ?) ON CONFLICT (\"id\") DO UPDATE SET \"a\" = excluded.\"a\"",
            PostgresDialect.upsert("t", listOf("id", "a"), "id"),
        )
        assertTrue(PostgresDialect.isConstraintViolation(SQLException("dup", "23505")))
    }
}
