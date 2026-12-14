package studio.sculk.example.lobby

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import studio.sculk.config.Comment
import studio.sculk.config.NotBlank
import studio.sculk.config.Range
import studio.sculk.execution.WorldKey
import studio.sculk.region.Cuboid
import studio.sculk.region.RegionShape

@Serializable
data class LobbySettings(
    @Comment("Coins each vote on a server list pays the voter.")
    @Range(min = 1, max = 10_000)
    val voteReward: Int = 50,
    @Comment("Seconds /spawn waits while the player stands still; 0 teleports at once.")
    @Range(min = 0, max = 60)
    val spawnWarmupSeconds: Int = 3,
    @Comment("The spawn area. /spawn leads to its world's spawn point.")
    @Contextual
    val spawnArea: RegionShape = Cuboid.between(WorldKey("minecraft:overworld"), -32, -64, -32, 32, 320, 32),
    @Comment("Shown on entering and on leaving the spawn area, in MiniMessage.")
    val enterMessage: String = "<primary>Welcome to spawn.",
    val leaveMessage: String = "<muted>You left spawn.",
    @Comment("The boss bar everyone sees: <name> and <coins> are the richest player's.")
    @NotBlank
    val bossBar: String = "<primary>Richest player:</primary> <name> <muted>with</muted> <coins> coins",
)

/** What the lobby keeps per player. Every property has a default, so a field added later needs no migration. */
@Serializable
data class Profile(val coins: Long = 0, val votes: Int = 0)
