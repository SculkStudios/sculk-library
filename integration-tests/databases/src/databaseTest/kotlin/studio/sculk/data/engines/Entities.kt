package studio.sculk.data.engines

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import studio.sculk.data.GeneratedKey
import studio.sculk.data.Id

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
data class Profile(
    @Id val id: String,
    val coins: Coins,
    val rank: Rank,
    val online: Boolean,
    val level: Int,
    val small: Short,
    val tiny: Byte,
    val ratio: Float,
    val score: Double,
    val initial: Char,
    val nickname: String?,
    val lastSeen: Long?,
)

@Serializable
data class Entry(@Id val id: Long, val account: String, val amount: Long)

@Serializable
data class Reserved(@Id val order: String, val group: Int, val key: Boolean, val select: String?)

@Serializable
data class PlayerV1(@Id val id: String, val coins: Int, val title: String? = null)

@Serializable
data class PlayerV2(
    @Id val id: String,
    val coins: Int = 0,
    val displayName: String = "",
    val kills: Int = 0,
    val tag: String? = null,
)

@Serializable
data class PlayerV3(@Id val id: String, val coins: Int = 0, val required: Int)

@Serializable
data class TextValue(@Id val id: String, val value: String)

@Serializable
data class NumberValue(@Id val id: String, val value: Int)

@Serializable
data class Item(@Id val id: String, val owner: String?, val amount: Long, val rank: Rank, val weight: Float, val active: Boolean)

@Serializable
data class Ticket(@Id @GeneratedKey val id: Long = 0, val subject: String)

@Serializable
data class Player(@Id val id: String, val coins: Int)

@Serializable
data class Vote(@Id val id: Long, val player: String, val site: String?, val day: Long)

@Serializable
data class DailyCounter(@Id val id: String, val daily: Int = 0, val day: String = "", val total: Int = 0)

@Serializable
data class RewardedPlayer(
    @Id val id: String,
    val coins: Int = 0,
    val title: String? = null,
    val veteran: Boolean = false,
    val rank: String = "member",
)
