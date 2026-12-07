package studio.sculk.viaversion

import com.viaversion.viaversion.api.Via
import com.viaversion.viaversion.api.ViaAPI
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.util.UUID

/** The [ClientVersions] over `viaversion-api`; loaded by name only once ViaVersion's classes are present. */
internal class ViaVersionAdapter : ClientVersions {
    private val api: ViaAPI<*> = run {
        check(Via.isLoaded()) { "ViaVersion has not loaded yet." }
        Via.getAPI()
    }

    override val server: ClientProtocol get() = api.serverVersion.highestSupportedProtocolVersion().toClientProtocol()

    override fun protocol(player: UUID): SculkResult<ClientProtocol> {
        if (!api.isInjected(player)) return SculkFailure.InvalidInput("ViaVersion protocol", "a connected player", player.toString())
        val version = api.getPlayerProtocolVersion(player)
        if (!version.isKnown) return SculkFailure.InvalidInput("ViaVersion protocol", "a known client version", version.toString())
        return SculkResult.success(version.toClientProtocol())
    }

    private fun ProtocolVersion.toClientProtocol() = ClientProtocol(version, name)
}
