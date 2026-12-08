package studio.sculk.itest.bot

import org.geysermc.mcprotocollib.protocol.MinecraftProtocol
import org.geysermc.mcprotocollib.protocol.codec.MinecraftCodec
import java.util.Properties

/**
 * The protocol a client session speaks. The preview client (a pre-release anchor) is built against the
 * release's MCProtocolLib and carries the pre-release's protocol number in `protocol.properties`: a release
 * candidate speaks the release's packets under a snapshot protocol number, which the server checks at login.
 */
internal object Protocols {
    private val override: Int? = Protocols::class.java.getResourceAsStream("/studio/sculk/itest/bot/protocol.properties")?.use { stream ->
        Properties().apply { load(stream) }.getProperty("protocol")?.toInt()
    }

    fun create(name: String): MinecraftProtocol =
        override?.let { MinecraftProtocol(MinecraftCodec.CODEC.toBuilder().protocolVersion(it).build(), name) } ?: MinecraftProtocol(name)
}
