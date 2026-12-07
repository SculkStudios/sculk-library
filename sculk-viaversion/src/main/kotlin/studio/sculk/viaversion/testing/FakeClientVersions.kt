package studio.sculk.viaversion.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.viaversion.ClientProtocol
import studio.sculk.viaversion.ClientVersions
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A [ClientVersions] for tests: players given to [connect] speak the protocol given; anyone else is
 * not connected and fails as with the real one. Thread-safe.
 */
@SculkExperimental
public class FakeClientVersions(override val server: ClientProtocol) : ClientVersions {
    private val players = ConcurrentHashMap<UUID, ClientProtocol>()

    /** Connects [player] speaking [protocol], replacing what they spoke before. */
    public fun connect(player: UUID, protocol: ClientProtocol) {
        players[player] = protocol
    }

    /** Disconnects [player]. */
    public fun disconnect(player: UUID) {
        players.remove(player)
    }

    override fun protocol(player: UUID): SculkResult<ClientProtocol> = players[player]?.let { SculkResult.success(it) }
        ?: SculkFailure.InvalidInput("ViaVersion protocol", "a connected player", player.toString())
}
