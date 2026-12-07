package studio.sculk.packet.packetevents

import org.bukkit.Bukkit
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketBackendProvider
import studio.sculk.paper.PaperRuntime
import studio.sculk.runtime.SculkRuntime

/**
 * Finds PacketEvents. Links only Paper: the backend class, which links PacketEvents, is loaded by
 * name once the plugin is known to be enabled (ADR-0028). Not API; `Packets(runtime)` loads it.
 */
@SculkInternal
public class PacketEventsProvider : PacketBackendProvider {
    override val name: String get() = "PacketEvents"

    override fun create(runtime: SculkRuntime): SculkResult<PacketBackend> {
        val paper = runtime as? PaperRuntime
            ?: return SculkFailure.UnsupportedCapability("PacketEvents packets", "the backend runs on Paper, Folia and Canvas")
        val plugin = Bukkit.getPluginManager().getPlugin(PLUGIN)
        if (plugin == null || !plugin.isEnabled) return SculkFailure.MissingIntegration("PacketEvents")
        return SculkResult.catching("start the PacketEvents backend") {
            Class.forName(BACKEND, true, PacketEventsProvider::class.java.classLoader)
                .getDeclaredConstructor(PaperRuntime::class.java)
                .newInstance(paper) as PacketBackend
        }
    }

    private companion object {
        const val PLUGIN = "packetevents"
        const val BACKEND = "studio.sculk.packet.packetevents.PacketEventsBackend"
    }
}
