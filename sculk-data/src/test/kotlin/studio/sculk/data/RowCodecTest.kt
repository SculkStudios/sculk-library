package studio.sculk.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RowCodecTest {
    private val accounts = EntitySchema.of(serializer<Account>(), String.serializer(), "accounts")

    @Serializable
    data class Grown(@Id val id: String, val added: Int = 7, val required: Int)

    private val grown = EntitySchema.of(serializer<Grown>(), String.serializer(), "grown")

    private val full = Account(
        id = "steve",
        balance = Coins(Long.MAX_VALUE),
        rank = Rank.MODERATOR,
        active = true,
        level = Int.MIN_VALUE,
        small = Short.MAX_VALUE,
        tiny = Byte.MIN_VALUE,
        ratio = 0.1f,
        score = -2.5,
        initial = 'é',
        nickname = "Stevie",
    )

    @Test
    fun `an entity encodes to storage values in column order`() {
        assertEquals(
            listOf("steve", Long.MAX_VALUE, "moderator", true, Int.MIN_VALUE, 32767, -128, 0.1f, -2.5, "é", "Stevie"),
            accounts.encode(full),
        )
    }

    @Test
    fun `an encoded entity decodes back to an equal one`() {
        assertEquals(full, accounts.decode(accounts.encode(full)))
        val sparse = full.copy(nickname = null)
        assertEquals(sparse, accounts.decode(accounts.encode(sparse)))
    }

    @Test
    fun `enums are stored by serial name`() {
        assertEquals("MEMBER", accounts.encode(full.copy(rank = Rank.MEMBER))[2])
    }

    @Test
    fun `a null in a defaulted column reads as the default, as rows from before a migration do`() {
        assertEquals(Grown("a", added = 7, required = 1), grown.decode(listOf("a", null, 1)))
    }

    @Test
    fun `a null in a required column is reported with the table and column`() {
        val error = assertThrows<RowException> { grown.decode(listOf("a", 1, null)) }

        assertEquals("grown.required", error.column)
        assertEquals("NULL", error.received)
    }

    @Test
    fun `an enum name the entity does not know is reported, not guessed`() {
        val row = accounts.encode(full).toMutableList().also { it[2] = "admin" }

        val error = assertThrows<RowException> { accounts.decode(row) }

        assertEquals("accounts.rank", error.column)
        assertEquals("'admin'", error.received)
    }

    @Test
    fun `a single value encodes through its own serializer`() {
        assertEquals(5L, encodeValue(Coins.serializer(), Coins(5)))
        assertEquals("moderator", encodeValue(Rank.serializer(), Rank.MODERATOR))
        assertEquals(null, encodeValue(String.serializer().nullable, null))
    }
}
