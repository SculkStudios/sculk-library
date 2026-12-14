package studio.sculk.votifier

import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import studio.sculk.votifier.VoteRejection.Reason
import studio.sculk.votifier.VotifierWire.Decoded
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference

/**
 * A Votifier server on blocking sockets: one virtual thread accepts, one more serves each
 * connection, and one reports the connections refused while accepting. Closing the server socket is
 * what ends the accept loop, so [close] needs no wait.
 */
internal class EmbeddedVoteReceiver private constructor(
    override val scope: SculkScope,
    private val settings: VoteReceiverSettings,
    private val server: ServerSocket,
    private val uniqueIds: (String) -> UUID?,
    private val clock: SculkClock,
    private val onFailure: FailureReporter,
) : VoteReceiver {
    private class LastError(val message: String, val at: Instant)

    private sealed interface Outcome {
        class Voted(val decoded: Decoded.Accepted) : Outcome

        class Rejected(val reason: Reason, val protocol: VotifierProtocol?, val service: String?) : Outcome

        class Failed(val message: String) : Outcome

        object Silent : Outcome
    }

    override val address: InetSocketAddress = server.localSocketAddress as InetSocketAddress

    private val limits = settings.limits
    private val votes = VoteHandlers<Vote>()
    private val turnedAway = VoteHandlers<VoteRejection>()
    private val closed = AtomicBoolean()
    private val connections: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val openConnections = AtomicInteger()
    private val accepted = AtomicLong()
    private val rejected = AtomicLongArray(Reason.entries.size)
    private val lastError = AtomicReference<LastError?>()
    private val rateLimit = AddressRateLimit(limits.connectionsPerAddress, limits.rateWindow, clock)
    private val acceptor: Thread = Thread.ofVirtual().name("sculk-votifier-accept-${address.port}").unstarted(::acceptLoop)

    // Rejections decided while accepting are reported from another thread, at most once per address and window, so
    // a flood can neither stall accept() behind a slow listener nor start a handler per refused connection.
    private val floodReports = listOf(Reason.RATE_LIMITED, Reason.CONNECTION_CAP).associateWith {
        AddressRateLimit(1, limits.rateWindow, clock)
    }
    private val floodQueue = ArrayBlockingQueue<VoteRejection>(FLOOD_QUEUE)
    private val floodDelivery: Thread = Thread.ofVirtual().name("sculk-votifier-rejections-${address.port}").unstarted(::floodLoop)

    /** Whether the accept loop is still running; it ends promptly once the receiver closes. */
    internal val accepting: Boolean get() = acceptor.isAlive

    internal val trackedAddresses: Int get() = rateLimit.tracked

    override val rejections: VoteRejections = object : VoteRejections {
        override val scope: SculkScope get() = this@EmbeddedVoteReceiver.scope

        override fun listen(scope: SculkScope, handler: (VoteRejection) -> Unit): SculkHandle = turnedAway.listen(scope, handler)

        override fun observe(scope: SculkScope, handler: suspend (VoteRejection) -> Unit): SculkHandle = turnedAway.observe(scope, handler)
    }

    override fun listen(scope: SculkScope, handler: (Vote) -> Unit): SculkHandle = votes.listen(scope, handler)

    override fun observe(scope: SculkScope, handler: suspend (Vote) -> Unit): SculkHandle = votes.observe(scope, handler)

    override fun health(): VoteReceiverHealth {
        val byReason = Reason.entries.associateWith { rejected[it.ordinal] }.filterValues { it > 0 }
        val last = lastError.get()
        return VoteReceiverHealth(
            address = address,
            listening = !closed.get() && !server.isClosed,
            openConnections = openConnections.get(),
            accepted = accepted.get(),
            rejected = byReason.values.sum(),
            rejectedBy = byReason,
            lastError = last?.message,
            lastErrorAt = last?.at,
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        closeQuietly(server)
        connections.forEach(::closeQuietly)
        acceptor.interrupt()
        floodDelivery.interrupt()
        // The JDK defers closing a server socket until a thread blocked in accept() wakes, so the port is only free once the
        // acceptor has left; wait for it, briefly, so the port is released when close returns.
        if (Thread.currentThread() != acceptor && acceptor.isAlive) {
            try {
                acceptor.join(CLOSE_WAIT_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    override fun toString(): String = "VoteReceiver(${address.hostString}:${address.port}${if (closed.get()) ", closed" else ""})"

    private fun acceptLoop() {
        var failing = false
        while (!closed.get()) {
            val socket = try {
                server.accept()
            } catch (failure: IOException) {
                if (closed.get() || server.isClosed) return
                noteError("Could not accept a connection: ${failure.message ?: failure::class.simpleName}")
                // One report per run of failures, such as running out of file descriptors, not one per attempt.
                if (!failing) onFailure.report(SculkFailure.OperationFailed("accept a vote connection on port ${address.port}", failure))
                failing = true
                try {
                    Thread.sleep(ACCEPT_BACKOFF_MILLIS)
                } catch (_: InterruptedException) {
                    return
                }
                continue
            }
            failing = false
            admit(socket)
        }
    }

    private fun admit(socket: Socket) {
        val remote = socket.inetAddress
        if (!rateLimit.tryAcquire(remote)) {
            closeQuietly(socket)
            turnAway(Reason.RATE_LIMITED, remote)
            return
        }
        if (openConnections.incrementAndGet() > limits.maxConnections) {
            openConnections.decrementAndGet()
            closeQuietly(socket)
            turnAway(Reason.CONNECTION_CAP, remote)
            return
        }
        connections += socket
        // close() may have taken its snapshot of connections before this one was added.
        if (closed.get()) closeQuietly(socket)
        Thread.ofVirtual().name("sculk-votifier-${address.port}-connection").start { serve(socket, remote) }
    }

    private fun serve(socket: Socket, remote: InetAddress) {
        val outcome = try {
            converse(socket)
        } finally {
            connections -= socket
            closeQuietly(socket)
            openConnections.decrementAndGet()
        }
        // The list has its answer and the connection is closed before any handler runs, so a slow handler holds no slot.
        when (outcome) {
            is Outcome.Voted -> deliver(outcome.decoded)
            is Outcome.Rejected -> reject(outcome.reason, remote, outcome.protocol, outcome.service)
            is Outcome.Failed -> if (!closed.get()) noteError("Connection from ${remote.hostAddress} failed: ${outcome.message}")
            Outcome.Silent -> Unit
        }
    }

    private fun converse(socket: Socket): Outcome {
        val deadline = System.nanoTime() + limits.readTimeout.inWholeNanoseconds
        var protocol: VotifierProtocol? = null
        return try {
            socket.tcpNoDelay = true
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val challenge = VotifierWire.newChallenge()
            output.write(VotifierWire.greeting(challenge))
            output.flush()
            val head = ByteArray(2)
            when (read(socket, input, head, 0, head.size, deadline)) {
                // A port check, or a list testing that the port is open: nothing was sent, so nothing was refused.
                0 -> return Outcome.Silent

                1 -> return Outcome.Rejected(Reason.MALFORMED, null, null)
            }
            val magic = (head[0].toInt() and BYTE) shl BITS or (head[1].toInt() and BYTE)
            if (magic == VotifierWire.V2_MAGIC) {
                protocol = VotifierProtocol.V2
                val outcome = conversationV2(socket, input, challenge, deadline)
                output.write(if (outcome is Outcome.Rejected) VotifierWire.error(outcome.reason) else VotifierWire.ok())
                output.flush()
                outcome
            } else {
                protocol = VotifierProtocol.V1
                conversationV1(socket, input, head, deadline)
            }
        } catch (_: SocketTimeoutException) {
            Outcome.Rejected(Reason.TIMEOUT, protocol, null)
        } catch (failure: IOException) {
            if (closed.get()) Outcome.Silent else Outcome.Failed(failure.message ?: failure::class.simpleName.orEmpty())
        }
    }

    private fun conversationV2(socket: Socket, input: InputStream, challenge: String, deadline: Long): Outcome {
        if (!settings.acceptV2) return Outcome.Rejected(Reason.PROTOCOL_DISABLED, VotifierProtocol.V2, null)
        val header = ByteArray(2)
        if (read(socket, input, header, 0, header.size, deadline) <
            header.size
        ) {
            return Outcome.Rejected(Reason.MALFORMED, VotifierProtocol.V2, null)
        }
        val length = (header[0].toInt() and BYTE) shl BITS or (header[1].toInt() and BYTE)
        if (length == 0) return Outcome.Rejected(Reason.MALFORMED, VotifierProtocol.V2, null)
        if (length > limits.maxMessageBytes) return Outcome.Rejected(Reason.PAYLOAD_TOO_LARGE, VotifierProtocol.V2, null)
        val message = ByteArray(length)
        if (read(socket, input, message, 0, length, deadline) < length) return Outcome.Rejected(Reason.MALFORMED, VotifierProtocol.V2, null)
        return when (val decoded = VotifierWire.decodeV2(message, challenge, settings.tokens)) {
            is Decoded.Accepted -> Outcome.Voted(decoded)
            is Decoded.Refused -> Outcome.Rejected(decoded.reason, VotifierProtocol.V2, decoded.service)
        }
    }

    private fun conversationV1(socket: Socket, input: InputStream, head: ByteArray, deadline: Long): Outcome {
        val keys = settings.keys
        if (!settings.acceptV1 || keys == null) return Outcome.Rejected(Reason.PROTOCOL_DISABLED, VotifierProtocol.V1, null)
        val block = ByteArray(VotifierWire.V1_BLOCK_BYTES)
        head.copyInto(block)
        val rest = block.size - head.size
        if (read(socket, input, block, head.size, rest, deadline) <
            rest
        ) {
            return Outcome.Rejected(Reason.MALFORMED, VotifierProtocol.V1, null)
        }
        return when (val decoded = VotifierWire.decodeV1(block, keys.privateKey)) {
            is Decoded.Accepted -> Outcome.Voted(decoded)
            is Decoded.Refused -> Outcome.Rejected(decoded.reason, VotifierProtocol.V1, decoded.service)
        }
    }

    /** Reads up to [length] bytes, fewer only at the end of the stream, all before [deadline]. */
    private fun read(socket: Socket, input: InputStream, buffer: ByteArray, offset: Int, length: Int, deadline: Long): Int {
        var done = 0
        while (done < length) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw SocketTimeoutException("The vote was not sent in time.")
            // The socket timeout bounds one read; shrinking it to what is left of the deadline bounds the whole conversation.
            socket.soTimeout = maxOf(1L, (remaining + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI).toInt()
            val count = input.read(buffer, offset + done, length - done)
            if (count < 0) break
            done += count
        }
        return done
    }

    private fun deliver(decoded: Decoded.Accepted) {
        accepted.incrementAndGet()
        val vote = Vote(
            service = decoded.service,
            username = decoded.username,
            uniqueId = uniqueIdOf(decoded.username),
            address = decoded.address,
            timestamp = decoded.timestamp,
            receivedAt = clock.now(),
        )
        votes.deliver(vote).forEach { onFailure.report(SculkFailure.OperationFailed("handle a vote from ${vote.username}", it)) }
    }

    private fun uniqueIdOf(username: String): UUID? {
        if (username.isEmpty()) return null
        return try {
            uniqueIds(username)
        } catch (failure: Exception) {
            onFailure.report(SculkFailure.OperationFailed("look up the voter '$username'", failure))
            null
        }
    }

    private fun reject(reason: Reason, remote: InetAddress, protocol: VotifierProtocol?, service: String?) {
        report(record(reason, remote, protocol, service))
    }

    /** A rejection decided on the accept thread: counted at once, reported through [floodLoop] when not coalesced or dropped. */
    private fun turnAway(reason: Reason, remote: InetAddress) {
        val rejection = record(reason, remote, null, null)
        if (floodReports.getValue(reason).tryAcquire(remote)) floodQueue.offer(rejection)
    }

    private fun floodLoop() {
        while (!closed.get()) {
            val rejection = try {
                floodQueue.take()
            } catch (_: InterruptedException) {
                return
            }
            report(rejection)
        }
    }

    private fun record(reason: Reason, remote: InetAddress, protocol: VotifierProtocol?, service: String?): VoteRejection {
        rejected.incrementAndGet(reason.ordinal)
        noteError("$reason from ${remote.hostAddress}${protocol?.let { " over $it" } ?: ""}: ${VotifierWire.explain(reason)}")
        return VoteRejection(reason, remote, protocol, service, clock.now())
    }

    private fun report(rejection: VoteRejection) {
        turnedAway.deliver(rejection).forEach { onFailure.report(SculkFailure.OperationFailed("handle a vote rejection", it)) }
    }

    private fun noteError(message: String) {
        lastError.set(LastError(message, clock.now()))
    }

    companion object {
        private const val BACKLOG = 50
        private const val ACCEPT_BACKOFF_MILLIS = 100L
        private const val CLOSE_WAIT_MILLIS = 2_000L
        private const val FLOOD_QUEUE = 256
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val BYTE = 0xFF
        private const val BITS = 8

        fun open(
            scope: SculkScope,
            settings: VoteReceiverSettings,
            uniqueIds: (String) -> UUID?,
            clock: SculkClock,
            onFailure: FailureReporter,
        ): SculkResult<VoteReceiver> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a receiver opened in it would never close." }
            if (settings.acceptV1 && settings.keys == null) {
                return SculkFailure.InvalidInput(
                    location = "vote receiver settings",
                    expected = "a key pair for protocol v1",
                    received = "no keys",
                    hint = "Pass keys = VotifierKeys.loadOrGenerate(...), or set acceptV1 = false.",
                )
            }
            if (settings.acceptV2 && settings.tokens.isEmpty()) {
                return SculkFailure.InvalidInput(
                    location = "vote receiver settings",
                    expected = "at least one token for protocol v2",
                    received = "no tokens",
                    hint = "Pass tokens = mapOf(\"${VoteReceiverSettings.DEFAULT_SERVICE}\" to a token), or set acceptV2 = false.",
                )
            }
            val host = try {
                InetAddress.getByName(settings.host)
            } catch (_: UnknownHostException) {
                return SculkFailure.InvalidInput("vote receiver host", "an address of this machine", "'${settings.host}'")
            }
            val server = ServerSocket()
            try {
                server.bind(InetSocketAddress(host, settings.port), BACKLOG)
            } catch (failure: IOException) {
                closeQuietly(server)
                return SculkFailure.OperationFailed(
                    "listen for votes on ${settings.host}:${settings.port}",
                    failure,
                    hint =
                    "Another program, or a Votifier plugin, may already use port ${settings.port}: stop it or choose another port, " +
                        "and give the lists the new one.",
                )
            }
            val receiver = EmbeddedVoteReceiver(scope, settings, server, uniqueIds, clock, onFailure)
            try {
                scope.resources.own(receiver)
            } catch (closedMeanwhile: IllegalStateException) {
                receiver.close()
                throw closedMeanwhile
            }
            receiver.floodDelivery.start()
            receiver.acceptor.start()
            return SculkResult.Success(receiver)
        }

        private fun closeQuietly(resource: AutoCloseable) {
            try {
                resource.close()
            } catch (_: IOException) {
                // Closing is the last thing done with it; a failure here leaves nothing to recover.
            }
        }
    }
}
