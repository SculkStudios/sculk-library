package studio.sculk.floodgate.testing

import studio.sculk.annotation.SculkExperimental
import studio.sculk.floodgate.BedrockDevice
import studio.sculk.floodgate.BedrockInput
import studio.sculk.floodgate.BedrockPlayer
import studio.sculk.floodgate.BedrockPlayers
import studio.sculk.floodgate.BedrockUi
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A [BedrockPlayers] for tests: the players given to [join] are connected from Bedrock until they
 * [leave]; everyone else is a Java player. A player who joins is named [usernamePrefix] and their
 * gamertag. Thread-safe.
 */
@SculkExperimental
public class FakeBedrockPlayers(override val usernamePrefix: String = ".") : BedrockPlayers {
    private val players = ConcurrentHashMap<UUID, BedrockPlayer>()

    /** Connects a Bedrock player and returns them. */
    public fun join(
        uniqueId: UUID = UUID.randomUUID(),
        gamertag: String = "BedrockPlayer",
        device: BedrockDevice = BedrockDevice.ANDROID,
        input: BedrockInput = BedrockInput.TOUCH,
        ui: BedrockUi = BedrockUi.POCKET,
        linked: Boolean = false,
    ): BedrockPlayer {
        val xuid = uniqueId.leastSignificantBits.toULong().toString()
        // A linked Bedrock player signs in with their Java account, so Floodgate gives their name no prefix.
        val username = if (linked) gamertag else usernamePrefix + gamertag
        val player = BedrockPlayer(uniqueId, gamertag, username, xuid, "1.21.120", "en_US", device, input, ui, linked)
        players[uniqueId] = player
        return player
    }

    /** Disconnects [player]. */
    public fun leave(player: UUID) {
        players.remove(player)
    }

    override fun isBedrock(player: UUID): Boolean = players.containsKey(player)

    override fun bedrock(player: UUID): BedrockPlayer? = players[player]

    override val online: List<BedrockPlayer> get() = players.values.toList()
}
