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
 * name once the plugin is known to be enabled (ADR-0028). Not API; `packets(runtime)` loads it.
 */
@SculkInternal
public class PacketEventsProvider : PacketBackendProvider {
    override val name: String get() = "PacketEvents"

    override fun create(runtime: SculkRuntime): SculkResult<PacketBackend> {
        val paper = runtime as? PaperRuntime
            ?: return SculkFailure.UnsupportedCapability("PacketEvents packets", "the backend runs on Paper, Folia and Canvas")
        val plugin = Bukkit.getPluginManager().getPlugin(PLUGIN)
        if (plugin == null || !plugin.isEnabled) return SculkFailure.MissingIntegration("PacketEvents")
        val version = plugin.pluginMeta.version
        if (!supported(version)) return outdated(version)
        // Linked here, on the enabling thread: an older PacketEvents without a class the backend names would
        // otherwise fail the first packet that needs it, on a network thread.
        return try {
            val loader = PacketEventsProvider::class.java.classLoader
            LINKED.forEach { Class.forName(it, true, loader) }
            SculkResult.catching("start the PacketEvents backend") {
                Class.forName(BACKEND, true, loader).getDeclaredConstructor(PaperRuntime::class.java).newInstance(paper) as PacketBackend
            }
        } catch (missing: LinkageError) {
            outdated("$version, which lacks ${missing.message}")
        } catch (missing: ClassNotFoundException) {
            outdated("$version, which lacks ${missing.message}")
        }
    }

    private fun outdated(found: String) = SculkFailure.UnsupportedCapability(
        "PacketEvents packets",
        "Sculk needs PacketEvents $MINIMUM or newer, and found $found",
        hint = "Update PacketEvents to $MINIMUM or newer, then restart the server.",
    )

    internal companion object {
        const val PLUGIN = "packetevents"
        const val BACKEND = "studio.sculk.packet.packetevents.PacketEventsBackend"
        const val MINIMUM = "2.14.0"
        private val NUMBERS = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?""")

        // Classes the backend names only inside methods, which the JVM would resolve at first use.
        private val LINKED = listOf(
            "com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAttack",
            "com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWaypoint",
            "com.github.retrooper.packetevents.protocol.world.waypoint.TrackedWaypoint",
            "com.github.retrooper.packetevents.protocol.world.waypoint.Vec3iWaypointInfo",
            "com.github.retrooper.packetevents.netty.buffer.ByteBufHelper",
        )

        /** Whether PacketEvents [version] is [MINIMUM] or newer; one Sculk cannot read passes to the link check. */
        fun supported(version: String): Boolean {
            val match = NUMBERS.find(version) ?: return true
            val (major, minor, patch) = match.destructured
            val found = listOf(major.toInt(), minor.toInt(), patch.ifEmpty { "0" }.toInt())
            val needed = MINIMUM.split('.').map(String::toInt)
            return found.zip(needed).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } ?: true
        }
    }
}
