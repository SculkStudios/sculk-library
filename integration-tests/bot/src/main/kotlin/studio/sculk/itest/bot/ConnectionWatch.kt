package studio.sculk.itest.bot

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundServerLinksPacket
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundStoreCookiePacket
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundTransferPacket
import org.geysermc.mcprotocollib.protocol.packet.cookie.clientbound.ClientboundCookieRequestPacket
import org.geysermc.mcprotocollib.protocol.packet.cookie.serverbound.ServerboundCookieResponsePacket
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps cookies as a client does and reports connection-level packets: `COOKIESTORE key hex` when the
 * server stores one, `COOKIEREQ key` when it asks for one (answered from the jar, empty when absent),
 * `TRANSFER host port` (never followed), `LINKS label=url|...` (a known type by its name).
 *
 * [jar] starts with the cookies given at launch and can be changed with [set], as a modified client can.
 */
class ConnectionWatch(
    private val jar: MutableMap<String, ByteArray> = ConcurrentHashMap(),
    private val send: (Packet) -> Unit,
    private val emit: (List<String>) -> Unit,
) {
    private val plain = PlainTextComponentSerializer.plainText()
    private val hex = HexFormat.of()

    fun set(key: String, bytes: ByteArray) {
        jar[key] = bytes
    }

    fun received(packet: Packet): Boolean {
        when (packet) {
            is ClientboundStoreCookiePacket -> {
                jar[packet.key.asString()] = packet.payload
                emit(listOf("COOKIESTORE", packet.key.asString(), hex.formatHex(packet.payload)))
            }
            is ClientboundCookieRequestPacket -> {
                emit(listOf("COOKIEREQ", packet.key.asString()))
                send(ServerboundCookieResponsePacket(packet.key, jar[packet.key.asString()]))
            }
            is ClientboundTransferPacket -> emit(listOf("TRANSFER", packet.host, packet.port.toString()))
            is ClientboundServerLinksPacket -> emit(
                listOf(
                    "LINKS",
                    packet.links.joinToString("|") { link -> (link.knownType()?.name ?: link.unknownType()?.let(plain::serialize).orEmpty()) + "=" + link.link() },
                ),
            )
            else -> return false
        }
        return true
    }

    companion object {
        /** Parses a launch argument `cookie=namespace:name=hex`. */
        fun parse(argument: String): Pair<String, ByteArray> {
            val spec = argument.removePrefix("cookie=")
            return Key.key(spec.substringBeforeLast('=')).asString() to HexFormat.of().parseHex(spec.substringAfterLast('='))
        }
    }
}
