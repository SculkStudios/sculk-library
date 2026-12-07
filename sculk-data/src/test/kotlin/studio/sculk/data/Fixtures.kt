package studio.sculk.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class Rank {
    MEMBER,

    @SerialName("moderator")
    MODERATOR,
}

@Serializable
@JvmInline
value class Coins(val amount: Long)

@Serializable
data class Account(
    @Id val id: String,
    val balance: Coins,
    val rank: Rank,
    val active: Boolean,
    val level: Int,
    val small: Short = 0,
    val tiny: Byte = 0,
    val ratio: Float = 0f,
    val score: Double = 0.0,
    val initial: Char = 'a',
    val nickname: String? = null,
)

@Serializable
data class Entry(@Id val id: Long, val account: String, val amount: Long)

/** An ANSI dialect for SQL generation tests that need no engine. */
object AnsiDialect : Dialect {
    override val name: String get() = "ANSI"

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '"')

    override fun columnType(type: ColumnType, key: Boolean): String = type.name

    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onConflictUpsert(this, table, columns, key)
}
