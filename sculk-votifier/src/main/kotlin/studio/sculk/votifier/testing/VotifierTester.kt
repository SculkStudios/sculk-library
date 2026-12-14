package studio.sculk.votifier.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.flatMap
import studio.sculk.votifier.VotifierJson
import studio.sculk.votifier.VotifierWire
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Sends votes to a Votifier server as a server list does, for tests against a real `VoteReceiver`
 * on loopback, or against any Votifier server. Each call opens one connection and blocks until the
 * vote is sent, or answered under v2, or the timeout passes; call it off the server thread.
 */
@SculkExperimental
public object VotifierTester {
    private const val MAX_LINE = 1024

    /**
     * Sends a protocol v1 vote encrypted with [publicKey], the key the receiver's `VotifierKeys`
     * holds. v1 has no answer, so success means the block was sent, not that it was accepted.
     */
    public fun sendV1(
        address: InetSocketAddress,
        publicKey: RSAPublicKey,
        username: String,
        service: String = "TestList",
        voterAddress: String = "127.0.0.1",
        timestamp: String = Instant.now().toEpochMilli().toString(),
        timeout: Duration = 5.seconds,
    ): SculkResult<Unit> {
        val block = VotifierWire.encodeV1(publicKey, service, username, voterAddress, timestamp)
            ?: return SculkFailure.InvalidInput(
                "v1 vote",
                "fields that fit one 256-byte block",
                "${service.length + username.length} characters",
            )
        return connect(address, timeout) { socket, input ->
            readLine(input)
            socket.getOutputStream().apply {
                write(block)
                flush()
            }
            SculkResult.ok()
        }
    }

    /**
     * Sends a protocol v2 vote signed with [token], the token the receiver holds for [service] or its
     * default one, and returns the server's answer: success for `{"status":"ok"}`, otherwise
     * `SculkFailure.InvalidInput` whose `received` is the error's cause and text, such as
     * `REFUSED: <reason>` from a `VoteReceiver.acknowledge` handler. A receiver with such a handler
     * answers only once the handler has, so keep [timeout] above its read timeout.
     */
    public fun sendV2(
        address: InetSocketAddress,
        token: Secret,
        username: String,
        service: String = "TestList",
        voterAddress: String = "127.0.0.1",
        timestamp: String = Instant.now().toEpochMilli().toString(),
        timeout: Duration = 5.seconds,
    ): SculkResult<Unit> = connect(address, timeout) { socket, input ->
        val greeting = readLine(input)
        val parts = greeting.split(' ')
        if (parts.size < 3 || parts[0] != "VOTIFIER") {
            return@connect SculkFailure.InvalidInput(where(address), "a 'VOTIFIER 2 <challenge>' greeting", "'${greeting.take(MAX_SHOWN)}'")
        }
        socket.getOutputStream().apply {
            write(VotifierWire.encodeV2(parts[2], token, service, username, voterAddress, timestamp))
            flush()
        }
        answer(address, readLine(input))
    }

    private fun answer(address: InetSocketAddress, line: String): SculkResult<Unit> {
        val reply = try {
            VotifierJson.parseObject(line)
        } catch (_: VotifierJson.Malformed) {
            return SculkFailure.InvalidInput(where(address), "a JSON status", "'${line.take(MAX_SHOWN)}'")
        }
        if (reply["status"] == "ok") return SculkResult.ok()
        return errorAnswer(address, reply["cause"]?.toString() ?: "error", reply["error"]?.toString() ?: line.take(MAX_SHOWN))
    }

    /** A v2 error answer as [sendV2] returns it, shared with `FakeVoteReceiver.send` so the two read alike. */
    internal fun errorAnswer(address: InetSocketAddress, cause: String, error: String): SculkFailure =
        SculkFailure.InvalidInput(where(address), "status ok", "$cause: $error")

    private inline fun connect(
        address: InetSocketAddress,
        timeout: Duration,
        exchange: (Socket, InputStream) -> SculkResult<Unit>,
    ): SculkResult<Unit> = SculkResult.catching("send a vote to ${where(address)}") {
        Socket().use { socket ->
            val millis = timeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            socket.connect(address, millis)
            socket.soTimeout = millis
            exchange(socket, socket.getInputStream())
        }
    }.flatMap { it }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (line.size() < MAX_LINE) {
            val next = input.read()
            if (next < 0 || next == '\n'.code) break
            line.write(next)
        }
        return line.toString(StandardCharsets.UTF_8).trimEnd('\r')
    }

    private fun where(address: InetSocketAddress): String = "Votifier server at ${address.hostString}:${address.port}"

    private const val MAX_SHOWN = 120
}
