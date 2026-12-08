package studio.sculk.itest.bot

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.protocol.data.game.ResourcePackStatus
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundResourcePackPopPacket
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundResourcePackPushPacket
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundResourcePackPacket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Answers resource pack offers as a client would, in the configuration phase and in game, and reports
 * them: `PACK id url hash required prompt` when offered, `PACKFETCH id status bytes sha1` after a
 * download, `PACKSTATUS id status` for each answer sent, `PACKPOP id` when the server removes a pack.
 *
 * [mode] decides the answer: `LOAD` downloads the URL and answers accepted, downloaded and loaded, or
 * failed download when the HTTP status is not 200 or the SHA-1 differs from the offer's; `LATE` does
 * the same three seconds after the offer, as a player who reads the prompt first; `DECLINE` declines;
 * `SILENT` never answers.
 */
class PackWatch(@Volatile var mode: String, private val send: (Packet) -> Unit, private val emit: (List<String>) -> Unit) {
    private val plain = PlainTextComponentSerializer.plainText()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    fun received(packet: Packet): Boolean {
        when (packet) {
            is ClientboundResourcePackPushPacket -> {
                emit(listOf("PACK", packet.id.toString(), packet.url, packet.hash, packet.isRequired.toString(), packet.prompt?.let(plain::serialize).orEmpty()))
                when (mode) {
                    "LOAD" -> {
                        answer(packet.id, ResourcePackStatus.ACCEPTED)
                        // Off the network thread, as a real client downloads.
                        thread(name = "pack-download", isDaemon = true) { load(packet.id, packet.url, packet.hash) }
                    }
                    "LATE" -> thread(name = "pack-download", isDaemon = true) {
                        Thread.sleep(LATE_MILLIS)
                        answer(packet.id, ResourcePackStatus.ACCEPTED)
                        load(packet.id, packet.url, packet.hash)
                    }
                    "DECLINE" -> answer(packet.id, ResourcePackStatus.DECLINED)
                    else -> {}
                }
            }
            is ClientboundResourcePackPopPacket -> emit(listOf("PACKPOP", packet.id?.toString().orEmpty()))
            else -> return false
        }
        return true
    }

    private fun load(id: UUID, url: String, hash: String) {
        val (status, bytes) = try {
            val response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
            response.statusCode() to response.body()
        } catch (failure: Exception) {
            -1 to ByteArray(0)
        }
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        emit(listOf("PACKFETCH", id.toString(), status.toString(), bytes.size.toString(), sha1))
        if (status == 200 && sha1.equals(hash, ignoreCase = true)) {
            answer(id, ResourcePackStatus.DOWNLOADED)
            answer(id, ResourcePackStatus.SUCCESSFULLY_LOADED)
        } else {
            answer(id, ResourcePackStatus.FAILED_DOWNLOAD)
        }
    }

    private fun answer(id: UUID, status: ResourcePackStatus) {
        send(ServerboundResourcePackPacket(id, status))
        emit(listOf("PACKSTATUS", id.toString(), status.name))
    }

    private companion object {
        const val LATE_MILLIS = 3_000L
    }
}
