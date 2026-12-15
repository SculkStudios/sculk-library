package docs.pages.guides_databases

import docs.given.unreachable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.config.SculkConfig
import studio.sculk.data.Database
import studio.sculk.data.GrantCodec
import studio.sculk.data.Id
import studio.sculk.data.Repository
import studio.sculk.data.field
import studio.sculk.data.mysql.MySql
import studio.sculk.data.repository
import studio.sculk.getOrElse
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.onFailure
import studio.sculk.onSuccess
import studio.sculk.text.Text
import kotlin.time.Duration.Companion.seconds

/** The entity "Define an entity" declares. */
@Serializable
enum class Rank { MEMBER, MODERATOR }

@Serializable
@JvmInline
value class Coins(val amount: Long)

@Serializable
data class Account(
    @Id val uuid: String,
    val name: String,
    val balance: Coins = Coins(0),
    val rank: Rank = Rank.MEMBER,
    val nickname: String? = null,
)

/** The database "Open a database" opened, and the repository "Use a repository" made from it. */
val database: Database get() = unreachable()
val accounts: Repository<Account, String> get() = unreachable()

/** The database section of the plugin's own configuration. */
class ServerConfig(val host: String, val database: String, val user: String, val password: String)

val db: ServerConfig get() = unreachable()
val password: Secret get() = unreachable()

/** A player's key, an account read earlier, and the players online. */
val uuid: String get() = unreachable()
val account: Account get() = unreachable()
val online: List<Player> get() = unreachable()

fun Player.toAccount(): Account = unreachable()

/** Text a player typed, to match names against. */
val prefix: String get() = unreachable()

/** Where the season's end is announced. */
interface Mailbox {
    suspend fun send(player: String, message: Component)
}

val mailbox: Mailbox get() = unreachable()
val seasonEnded: Component get() = unreachable()

/** A transfer between two accounts, written to a ledger. */
@Serializable
data class Transfer(@Id val id: String, val from: String, val to: String, val amount: Long)

val ledger: Repository<Transfer, String> get() = unreachable()
val id: String get() = unreachable()
val sender: Account get() = unreachable()
val target: Account get() = unreachable()
val amount: Long get() = unreachable()
val price: Long get() = unreachable()

/** The plugin's text renderer. */
val text: Text get() = unreachable()

/** The plugin's own service under test. */
class Bank(database: Database) {
    suspend fun open(account: String, coins: Coins): SculkResult<Unit> = unreachable()

    suspend fun transfer(from: String, to: String, coins: Coins): SculkResult<Unit> = unreachable()

    suspend fun balance(account: String): SculkResult<Coins> = unreachable()
}

/** The entity "Indexes and unique columns" declares, and its repository. */
@Serializable
data class Vote(@Id val id: Long = 0, val player: String, val site: String, val day: Long, val votedAt: Long)

val voteRepository: Repository<Vote, Long> get() = unreachable()

/** Where "Counts, totals and rankings" starts counting, in epoch milliseconds. */
val since: Long get() = unreachable()

/** The entity "Counters and conditional updates" counts votes in, its repository, and the day it is now. */
@Serializable
data class Voter(@Id val uuid: String, val votes: Int = 0, val dailyVotes: Int = 0, val day: String = "")

val voters: Repository<Voter, String> get() = unreachable()
val today: String get() = unreachable()

/** The entity "Values for rows already there" adds a property to. */
@Serializable
data class VotePlayer(@Id val uuid: String, val totalVotes: Long = 0, val firstVoteRewarded: Boolean = false)

/** What "Pay later" queues, how it is stored, and how a player is given it. */
@Serializable
data class Reward(val item: String, val amount: Int)

val rewardCodec: GrantCodec<Reward> get() = unreachable()

fun Player.give(reward: Reward): SculkResult<Unit> = unreachable()
