package studio.sculk.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class EntitySchemaTest {
    @Serializable
    data class Nested(@Id val id: String, val inner: Entry)

    @Serializable
    data class Listed(@Id val id: String, val tags: List<String>)

    @Serializable
    data class Keyless(val id: String)

    @Serializable
    data class TwoKeys(@Id val a: String, @Id val b: String)

    @Serializable
    data class NullableKey(@Id val id: String?)

    @Serializable
    data class Spaced(@Id val id: String, @SerialName("display name") val name: String)

    @Serializable
    data class CaseTwins(@Id val id: String, val name: String, @SerialName("NAME") val shout: String)

    @Serializable
    data class Reserved(@Id val order: String, val group: Int, val key: Boolean)

    @Test
    fun `every property becomes a column in declaration order with its storage type`() {
        val schema = EntitySchema.of(serializer<Account>(), String.serializer(), "accounts")

        assertEquals(
            listOf("id", "balance", "rank", "active", "level", "small", "tiny", "ratio", "score", "initial", "nickname"),
            schema.columns.map { it.name },
        )
        assertEquals(
            listOf(
                ColumnType.TEXT, ColumnType.BIGINT, ColumnType.TEXT, ColumnType.BOOLEAN, ColumnType.INTEGER, ColumnType.INTEGER,
                ColumnType.INTEGER, ColumnType.REAL, ColumnType.DOUBLE, ColumnType.TEXT, ColumnType.TEXT,
            ),
            schema.columns.map { it.type },
        )
        assertEquals("id", schema.key.name)
    }

    @Test
    fun `nullable and defaulted properties are recorded so migration and decoding can honour them`() {
        val schema = EntitySchema.of(serializer<Account>(), String.serializer(), "accounts")

        assertTrue(schema.column("nickname")?.nullable == true)
        assertTrue(schema.column("small")?.optional == true)
        assertTrue(schema.column("level")?.optional == false)
    }

    @Test
    fun `a value class is stored as the value it wraps`() {
        val schema = EntitySchema.of(serializer<Account>(), String.serializer(), "accounts")

        assertEquals(ColumnType.BIGINT, schema.column("balance")?.type)
    }

    @Test
    fun `reserved words are valid names because every identifier is quoted`() {
        val schema = EntitySchema.of(serializer<Reserved>(), String.serializer(), "order")

        assertEquals(listOf("order", "group", "key"), schema.columns.map { it.name })
    }

    @Test
    fun `a nested class or a list is refused with the property named`() {
        val nested = assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Nested>(), String.serializer(), "t") }
        val listed = assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Listed>(), String.serializer(), "t") }

        assertTrue("inner" in nested.message.orEmpty())
        assertTrue("tags" in listed.message.orEmpty())
    }

    @Test
    fun `an entity needs exactly one non-null key`() {
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Keyless>(), String.serializer(), "t") }
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<TwoKeys>(), String.serializer(), "t") }
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<NullableKey>(), String.serializer(), "t") }
    }

    @Test
    fun `the id serializer must store as the key column does`() {
        val error = assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Account>(), Long.serializer(), "accounts") }

        assertTrue("TEXT" in error.message.orEmpty())
    }

    @Test
    fun `table and column names must be plain identifiers no engine can misread`() {
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Account>(), String.serializer(), "accounts; DROP TABLE x") }
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Account>(), String.serializer(), "a".repeat(64)) }
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<Spaced>(), String.serializer(), "t") }
    }

    @Test
    fun `names differing only in case are refused because MySQL would see one column`() {
        assertThrows<IllegalArgumentException> { EntitySchema.of(serializer<CaseTwins>(), String.serializer(), "t") }
    }

    @Test
    fun `a serializer that is not a class is refused`() {
        assertThrows<IllegalArgumentException> { EntitySchema.of(String.serializer(), String.serializer(), "t") }
    }
}
