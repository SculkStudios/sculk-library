package studio.sculk.packet.protocollib

import org.bukkit.Bukkit
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketBackendProvider
import studio.sculk.paper.PaperRuntime
import studio.sculk.runtime.SculkRuntime

/**
 * Finds ProtocolLib. Links only Paper: the backend class, which links ProtocolLib, is loaded by
 * name once the plugin is known to be enabled (ADR-0028). Not API; `packets(runtime)` loads it.
 */
@SculkInternal
public class ProtocolLibProvider : PacketBackendProvider {
    override val name: String get() = "ProtocolLib"

    override fun create(runtime: SculkRuntime): SculkResult<PacketBackend> {
        val paper = runtime as? PaperRuntime
            ?: return SculkFailure.UnsupportedCapability("ProtocolLib packets", "the backend runs on Paper, Folia and Canvas")
        val plugin = Bukkit.getPluginManager().getPlugin(PLUGIN)
        if (plugin == null || !plugin.isEnabled) return SculkFailure.MissingIntegration("ProtocolLib")
        return SculkResult.catching("start the ProtocolLib backend") {
            Class.forName(BACKEND, true, ProtocolLibProvider::class.java.classLoader)
                .getDeclaredConstructor(PaperRuntime::class.java)
                .newInstance(paper) as PacketBackend
        }
    }

    private companion object {
        const val PLUGIN = "ProtocolLib"
        const val BACKEND = "studio.sculk.packet.protocollib.ProtocolLibBackend"
    }
}
