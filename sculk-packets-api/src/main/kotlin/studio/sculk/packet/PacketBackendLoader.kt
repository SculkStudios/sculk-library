package studio.sculk.packet

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.SculkScope
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketBackendProvider
import studio.sculk.runtime.SculkRuntime

/** Loads backend providers by class name and returns the first that starts (ADR-0028). */
internal object PacketBackendLoader {
    fun load(runtime: SculkRuntime, providers: List<String>): SculkResult<PacketBackend> {
        require(providers.isNotEmpty()) { "Name at least one packet backend provider." }
        val reasons = ArrayList<String>()
        for (name in providers) {
            val provider = instantiate(name)
            if (provider == null) {
                reasons += "${name.substringAfterLast('.')} is not on the plugin's class path"
                continue
            }
            when (val created = provider.create(runtime)) {
                is SculkResult.Success -> return created
                is SculkFailure -> reasons += "${provider.name}: ${created.message}"
            }
        }
        return SculkFailure.UnsupportedCapability(
            "Packets",
            reasons.joinToString("; "),
            hint = "Install PacketEvents 2.14.0 or newer and add sculk-packets-packetevents to the plugin.",
        )
    }

    private fun instantiate(name: String): PacketBackendProvider? {
        val type = try {
            Class.forName(name, true, PacketBackendLoader::class.java.classLoader)
        } catch (missing: ClassNotFoundException) {
            return null
        }
        require(PacketBackendProvider::class.java.isAssignableFrom(type)) { "$name is not a packet backend provider." }
        return type.getDeclaredConstructor().newInstance() as PacketBackendProvider
    }
}

/** Packets over [backend], for backends' own tests and the test kit's fake. Not API. */
@SculkInternal
public fun packetsOver(runtime: SculkRuntime, scope: SculkScope, backend: PacketBackend): Packets = PacketEngine(runtime, scope, backend)
