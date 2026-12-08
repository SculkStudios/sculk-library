package studio.sculk.itest.bot

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.network.Session
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter
import org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory
import org.geysermc.mcprotocollib.network.packet.Packet
import org.geysermc.mcprotocollib.network.session.ClientNetworkSession
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundPlayerPositionPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundPlayerLoadedPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.level.ServerboundAcceptTeleportationPacket
import java.io.PrintStream
import java.util.BitSet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * Many light clients in one JVM, for load: `host port prefix count` joins `count` players named
 * `prefix1`, `prefix2`... one every 100 ms. Each only answers what keeps it in the world (teleports;
 * MCProtocolLib answers keep-alives) and reads nothing else, so a run of 100 costs one process.
 *
 * Prints `JOINED name` and `LEFT name reason`. Commands on stdin: `CHAT perSecond` makes the swarm
 * send that many unsigned chat messages a second, from each player in turn (0 stops); `QUIT`.
 */
fun main(args: Array<String>) {
    require(args.size == 4) { "usage: host port prefix count" }
    val out = PrintStream(System.out, true, Charsets.UTF_8)
    val host = args[0]
    val port = args[1].toInt()
    val clients = (1..args[3].toInt()).map { SwarmClient("${args[2]}$it", out) }
    clients.forEach { client ->
        client.connect(host, port)
        Thread.sleep(JOIN_SPACING_MILLIS)
    }
    val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "swarm-chat").apply { isDaemon = true } }
    var chatting: ScheduledFuture<*>? = null
    val next = AtomicInteger()
    System.`in`.bufferedReader(Charsets.UTF_8).lineSequence().forEach { line ->
        val parts = line.trim().split(' ')
        when (parts[0]) {
            "CHAT" -> {
                chatting?.cancel(false)
                val perSecond = parts[1].toInt()
                chatting = if (perSecond <= 0) {
                    null
                } else {
                    timer.scheduleAtFixedRate({
                        val n = next.getAndIncrement()
                        clients[n % clients.size].say("hey @${clients[(n + 1) % clients.size].name}, the shop at spawn sells diamonds for ${n % 97} coins")
                    }, 0, 1_000_000L / perSecond, TimeUnit.MICROSECONDS)
                }
            }
            "QUIT" -> {
                clients.forEach(SwarmClient::quit)
                exitProcess(0)
            }
        }
    }
    clients.forEach(SwarmClient::quit)
    exitProcess(0)
}

private const val JOIN_SPACING_MILLIS = 100L

private class SwarmClient(val name: String, private val out: PrintStream) {
    private lateinit var session: ClientNetworkSession

    // The server refuses chat whose timestamps go backwards.
    @Volatile private var lastSent = 0L

    fun connect(host: String, port: Int) {
        session = ClientNetworkSessionFactory.factory().setAddress(host, port).setProtocol(MinecraftProtocol(name)).create()
        session.addListener(
            object : SessionAdapter() {
                override fun packetReceived(session: Session, packet: Packet) = received(packet)

                override fun disconnected(event: DisconnectedEvent) {
                    synchronized(out) { out.println("LEFT\t$name\t${PlainTextComponentSerializer.plainText().serialize(event.reason)}") }
                }
            },
        )
        session.connect(true)
    }

    private fun received(packet: Packet) {
        when (packet) {
            is ClientboundLoginPacket -> synchronized(out) { out.println("JOINED\t$name") }

            is ClientboundPlayerPositionPacket -> {
                val at = packet.position
                session.send(ServerboundAcceptTeleportationPacket(packet.id, at.x, at.y, at.z, packet.yRot, packet.xRot))
                session.send(ServerboundPlayerLoadedPacket.INSTANCE)
            }
        }
    }

    @Synchronized
    fun say(text: String) {
        lastSent = maxOf(System.currentTimeMillis(), lastSent + 1)
        session.send(ServerboundChatPacket(text, lastSent, 0L, null, 0, BitSet(), 0))
    }

    fun quit() {
        session.disconnect(Component.text("swarm done"))
    }
}
