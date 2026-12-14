package docs.pages.guides_player_data

import docs.given.unreachable
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.Secret
import studio.sculk.data.Database
import studio.sculk.data.Id
import studio.sculk.data.Repository
import studio.sculk.data.field
import studio.sculk.data.repository
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.network.Network
import studio.sculk.network.NetworkSettings
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.playerdata.PlayerCounter
import studio.sculk.playerdata.PlayerCodec
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.PlayerHandoff
import studio.sculk.playerdata.PlayerStore
import studio.sculk.playerdata.files
import studio.sculk.playerdata.paper.get
import studio.sculk.playerdata.paper.open
import studio.sculk.playerdata.paper.update
import studio.sculk.playerdata.rows
import studio.sculk.playerdata.sql
import studio.sculk.playerdata.testing.FakePlayerData
import studio.sculk.playerdata.testing.FakePlayerStore
import studio.sculk.testkit.FakeExecutor
import java.nio.file.Files
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The profile "Define a profile" declares. */
@Serializable
data class Stats(val kills: Int = 0, val deaths: Int = 0)

@Serializable
data class Profile(val coins: Long = 0, val stats: Stats = Stats())

/** A flat profile for the row store, keyed by the player's UUID as text. */
@Serializable
data class Account(@Id val uuid: String, val coins: Long = 0)

/** The vote profile of "Counters" and "Networks", in its own table. */
@Serializable
data class Voter(@Id val uuid: String, val votes: Long = 0, val title: String = "")

/** The database the plugin opened, the player data "Open the data" opened, and a player's UUID. */
val database: Database get() = unreachable()
val playerData: PlayerData<Profile> get() = unreachable()
val accounts: Repository<Account, String> get() = unreachable()
val store: PlayerStore<Profile> get() = unreachable()
val uuid: UUID get() = unreachable()
val voters: Repository<Voter, String> get() = unreachable()
val voterData: PlayerData<Voter> get() = unreachable()
val votes: PlayerCounter<Voter> get() = unreachable()
val target: Player get() = unreachable()
val price: Long get() = unreachable()

/** The plugin's own shop, which a test drives. */
class Shop(private val profiles: PlayerData<Profile>) {
    fun buy(player: UUID, cost: Long): Boolean = unreachable()
}
