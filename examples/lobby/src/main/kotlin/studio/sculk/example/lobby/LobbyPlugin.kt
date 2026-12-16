package studio.sculk.example.lobby

import org.bukkit.Bukkit
import studio.sculk.command.CommandGate
import studio.sculk.command.paper.commands
import studio.sculk.config.SculkConfig
import studio.sculk.data.Database
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrElse
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.leaderboard.Leaderboard
import studio.sculk.leaderboard.LeaderboardKey
import studio.sculk.leaderboard.LeaderboardPlaceholders
import studio.sculk.leaderboard.LeaderboardSettings
import studio.sculk.leaderboard.LeaderboardStore
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.paper.teleportTo
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.PlayerStore
import studio.sculk.playerdata.paper.open
import studio.sculk.playerdata.sql
import studio.sculk.presentation.ActionBars
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.Countdowns
import studio.sculk.profile.paper.Profiles
import studio.sculk.region.Regions
import studio.sculk.region.ShapeConfig
import studio.sculk.votifier.paper.votes
import studio.sculk.world.WorldKeys

/**
 * A lobby on Sculk 6.2: coins kept per player, a coins leaderboard with placeholders, a richest-player
 * boss bar everyone shares, a spawn area that greets players, `/spawn` after a warmup, and votes from
 * server lists paid in coins. It runs unchanged on Paper, Folia and Canvas.
 */
class LobbyPlugin : SculkPaperPlugin() {
    override suspend fun start() {
        val settings = SculkConfig.load<LobbySettings>(dataPath.resolve("config.yml")) {
            header = listOf("Lobby example for Sculk Studio.")
            serializers = ShapeConfig.serializers
        }.getOrThrow()

        val placeholders = PlaceholderRegistry(sculk.scope)
        val spawn = SpawnTeleport(Countdowns(sculk), { settings.value }) { player ->
            WorldKeys.world(settings.value.spawnArea.world)?.let { world -> player.teleportTo(world.spawnLocation) }
        }
        // Paper takes commands only until start() first suspends, which opening the database does: register them now
        // and let the gate answer until the coins they read are there.
        lateinit var coins: Coins
        lateinit var top: LeaderboardPlaceholders
        val starting = CommandGate()
        val commands = LobbyCommands({ coins }, { top }, placeholders, spawn, settings)
        sculk.commands().register(*commands.all.map { it.gated(starting) }.toTypedArray())

        val database = Database.open(sculk.scope, Sqlite.file(dataPath.resolve("lobby.db"))).getOrThrow()
        val profiles = PlayerData.open(
            sculk.scope,
            PlayerDataSettings("lobby"),
            PlayerStore.sql<Profile>(database, "lobby_profiles").getOrThrow(),
            sculk,
        ) { Profile() }.getOrThrow()
        val names = Profiles(sculk)
        val board = Leaderboard.open(
            sculk.scope,
            LeaderboardSettings("coins"),
            LeaderboardStore.sql(database).getOrThrow(),
            LeaderboardKey.UUID,
            names = { id -> names.findName(id).getOrNull() },
        )
        coins = Coins(profiles, board)

        // <coins_balance> for the player viewing, and <top_coins_1_name>, <top_coins_rank> and the rest for the board.
        placeholders.audience("coins:balance") { uniqueId?.let(profiles::find)?.coins }
        top = LeaderboardPlaceholders.register(placeholders, board, playerKey = { it })
        starting.open()

        richestBar(BossBars(sculk), coins) { settings.value.bossBar }

        val spawnArea = SpawnArea(Regions(sculk)) { settings.value }
        spawnArea.update()
        spawnArea.greet()
        settings.onChange { spawnArea.update() }

        // The bridge needs NuVotifier, or a fork that keeps its API; without one the lobby runs on with no votes.
        val votes = votes(sculk).getOrElse { failure ->
            sculk.log.warn("Votes are off: ${failure.describe()}")
            return
        }
        val actionBars = ActionBars(sculk)
        payVotes(votes, coins, { settings.value.voteReward }) { vote, profile ->
            val voter = vote.uniqueId?.let(Bukkit::getPlayer) ?: return@payVotes
            actionBars.show(
                voter,
                "<success>+<reward> coins</success> <muted>for voting on <list>. You have <coins>.",
                values = mapOf("reward" to settings.value.voteReward, "list" to vote.service, "coins" to profile.coins),
            )
        }
    }
}
