package studio.sculk.floodgate

import org.geysermc.floodgate.api.FloodgateApi
import org.geysermc.floodgate.api.player.FloodgatePlayer
import java.util.UUID

/** The [BedrockPlayers] over the real API; loaded by name only once Floodgate's classes are present. */
internal class FloodgateAdapter : BedrockPlayers {
    // Null until Floodgate has enabled; the loader reports that as a missing integration.
    private val api: FloodgateApi = checkNotNull(FloodgateApi.getInstance()) { "Floodgate has not enabled yet." }

    override fun isBedrock(player: UUID): Boolean = api.isFloodgatePlayer(player)

    override fun bedrock(player: UUID): BedrockPlayer? = api.getPlayer(player)?.toBedrockPlayer()

    override val online: List<BedrockPlayer> get() = api.players.map { it.toBedrockPlayer() }

    override val usernamePrefix: String get() = api.playerPrefix.orEmpty()

    private fun FloodgatePlayer.toBedrockPlayer() = BedrockPlayer(
        uniqueId = correctUniqueId,
        gamertag = username,
        javaUsername = correctUsername,
        xuid = xuid,
        version = version,
        languageCode = languageCode,
        device = bedrockDevice(deviceOs.name),
        input = bedrockInput(inputMode.name),
        ui = bedrockUi(uiProfile.name),
        linked = isLinked,
    )
}
