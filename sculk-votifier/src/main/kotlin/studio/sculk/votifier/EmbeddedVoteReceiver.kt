package studio.sculk.votifier

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.future.asCompletableFuture
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.getOrElse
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
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference

/**
 * A Votifier server on blocking sockets: one virtual thread accepts, one more serves each
 * connection, and one reports the connections refused while accepting. A connection is answered only
 * after the acknowledging handler, if any, has decided its vote; every other handler runs once it is
 * closed.
 */
internal class EmbeddedVoteReceiver private constructor(
    override val scope: SculkScope,
    private val settings: VoteReceiverSettings,
    private val server: ServerSocket,
    private val tokens: VotifierTokens,
    private val proxies: TrustedProxies,
    private val uniqueIds: (String) -> UUID?,
    private val clock: SculkClock,
    private val onFailure: FailureReporter,
) : VoteReceiver {
    private class LastError(val message: String, val at: Instant)

    private sealed interface Outcome {
        class Voted(val vote: Vote) : Outcome

        /** [detail] replaces the reason's own explanation, for a handler's refusal. */
        class Rejected(val reason: Reason, val protocol: VotifierProtocol?, val service: String?, val detail: String? = null) : Outcome {
            val text: String get() = detail ?: VotifierWire.explain(reason)
        }

        class Failed(val message: String) : Outcome

        object Silent : Outcome
    }

    /** Where a connection came from: a proxy's own address until its header was read. */
    private class Origin(val address: InetAddress, val proxied: Boolean)

    override val address: InetSocketAddress = server.localSocketAddress as InetSocketAddress

    private val limits = settings.limits
    private val votes = VoteHandlers<Vote>()
    private val acknowledger = VoteAcknowledger()
    private val pendingAnswers: MutableSet<Deferred<VoteAck>> = ConcurrentHashMap.newKeySet()
    private val fallbackReported: MutableSet<String> = ConcurrentHashMap.newKeySet()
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

    override fun acknowledge(scope: SculkScope, handler: suspend (Vote) -> VoteAck): SculkHandle = acknowledger.register(scope, handler)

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
        pendingAnswers.forEach { it.cancel() }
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
        val proxied = remote in proxies
        // Everyone behind a proxy shares its address, so those connections are counted once their header named their own.
        if (!proxied && !rateLimit.tryAcquire(remote)) {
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
        Thread.ofVirtual().name("sculk-votifier-${address.port}-connection").start { serve(socket, Origin(remote, proxied)) }
    }

    private fun serve(socket: Socket, origin: Origin) {
        val deadline = System.nanoTime() + limits.readTimeout.inWholeNanoseconds
        var remote = origin.address
        val outcome = try {
            val header = if (origin.proxied) proxyHeader(socket, deadline) else null
            if (header is ProxyProtocol.Header.From) remote = header.address ?: remote
            when {
                header is ProxyProtocol.Header.Nothing -> Outcome.Silent

                // Also a bad header, under the proxy's own address: strangers reach this through a proxy that sends none.
                header != null && !rateLimit.tryAcquire(remote) -> {
                    turnAway(Reason.RATE_LIMITED, remote)
                    Outcome.Silent
                }

                header is ProxyProtocol.Header.Malformed -> Outcome.Rejected(Reason.BAD_PROXY_HEADER, null, null)

                else -> converse(socket, deadline)
            }
        } finally {
            connections -= socket
            closeQuietly(socket)
            openConnections.decrementAndGet()
        }
        // The list has its answer and the connection is closed before any other handler runs, so a slow one holds no slot.
        when (outcome) {
            is Outcome.Voted -> deliver(outcome.vote)
            is Outcome.Rejected -> reject(outcome.reason, remote, outcome.protocol, outcome.service, outcome.text)
            is Outcome.Failed -> if (!closed.get()) noteError("Connection from ${remote.hostAddress} failed: ${outcome.message}")
            Outcome.Silent -> Unit
        }
    }

    /**
     * The header a proxy sends at once, before the greeting a list waits for; a proxy that sends none is cut off at
     * [deadline]. Nothing when the connection broke.
     */
    private fun proxyHeader(socket: Socket, deadline: Long): ProxyProtocol.Header = try {
        val input = socket.getInputStream()
        ProxyProtocol.read { buffer, offset, length -> read(socket, input, buffer, offset, length, deadline) }
    } catch (_: SocketTimeoutException) {
        ProxyProtocol.Header.Malformed
    } catch (_: IOException) {
        ProxyProtocol.Header.Nothing
    }

    private fun converse(socket: Socket, deadline: Long): Outcome {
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
                val outcome = settle(conversationV2(socket, input, challenge, deadline), VotifierProtocol.V2, deadline)
                when (outcome) {
                    is Outcome.Voted -> output.write(VotifierWire.ok())

                    is Outcome.Rejected -> output.write(VotifierWire.error(outcome.reason, outcome.text))

                    // Closed while the handler decided: the vote was not kept, so it is not acknowledged.
                    is Outcome.Failed, Outcome.Silent -> Unit
                }
                output.flush()
                outcome
            } else {
                // Before the block is awaited and the protocol judged, so a header is named as one whatever follows it.
                val start = if (ProxyProtocol.mayStart(head)) head.copyOf(ProxyProtocol.START_BYTES) else head
                val more = start.size - head.size
                if (read(socket, input, start, head.size, more, deadline) < more) return Outcome.Rejected(Reason.MALFORMED, null, null)
                if (ProxyProtocol.startsIn(start)) return Outcome.Rejected(Reason.BAD_PROXY_HEADER, null, null)
                protocol = VotifierProtocol.V1
                settle(conversationV1(socket, input, start, deadline), VotifierProtocol.V1, deadline)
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
        return when (val decoded = VotifierWire.decodeV2(message, challenge, tokens, ::reportFallback)) {
            is Decoded.Accepted -> Outcome.Voted(toVote(decoded))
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
            is Decoded.Accepted -> Outcome.Voted(toVote(decoded))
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

    private fun toVote(decoded: Decoded.Accepted): Vote = Vote(
        service = decoded.service,
        username = decoded.username,
        uniqueId = uniqueIdOf(decoded.username),
        address = decoded.address,
        timestamp = decoded.timestamp,
        receivedAt = clock.now(),
    )

    /** A decoded vote as the acknowledging handler decides it, waiting for it no later than [deadline]; any other outcome unchanged. */
    private fun settle(outcome: Outcome, protocol: VotifierProtocol, deadline: Long): Outcome {
        if (outcome !is Outcome.Voted) return outcome
        val vote = outcome.vote
        val answer = acknowledger.start(vote) ?: return outcome
        pendingAnswers += answer
        // close() may have cancelled the pending answers before this one was added.
        if (closed.get()) answer.cancel()
        return try {
            val ack: VoteAck = answer.asCompletableFuture().get(maxOf(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
            when (ack) {
                VoteAck.Accept -> outcome
                is VoteAck.Refuse -> Outcome.Rejected(Reason.REFUSED, protocol, vote.service, ack.reason)
            }
        } catch (_: TimeoutException) {
            answer.cancel()
            Outcome.Rejected(Reason.HANDLER_TIMEOUT, protocol, vote.service)
        } catch (thrown: ExecutionException) {
            onFailure.report(SculkFailure.OperationFailed("acknowledge a vote from ${vote.username}", thrown.cause ?: thrown))
            failed(vote, protocol)
        } catch (_: CancellationException) {
            if (closed.get()) Outcome.Silent else failed(vote, protocol)
        } catch (_: InterruptedException) {
            answer.cancel()
            Thread.currentThread().interrupt()
            Outcome.Silent
        } finally {
            pendingAnswers -= answer
        }
    }

    private fun failed(vote: Vote, protocol: VotifierProtocol): Outcome = Outcome.Rejected(Reason.HANDLER_FAILED, protocol, vote.service)

    private fun deliver(vote: Vote) {
        accepted.incrementAndGet()
        votes.deliver(vote).forEach { onFailure.report(SculkFailure.OperationFailed("handle a vote from ${vote.username}", it)) }
    }

    // Reported only while some services have tokens of their own, as a default-only setup falls back by design. The names are
    // untrusted and the lookup precedes the signature check, so the set is bounded and the name shown is cut and printable.
    private fun reportFallback(service: String) {
        if (!tokens.hasServiceTokens || fallbackReported.size >= MAX_FALLBACK_REPORTS) return
        if (!fallbackReported.add(VotifierTokens.key(service))) return
        val shown = service.take(MAX_SHOWN_SERVICE).map { if (it < ' ' || it == '\u007F') '?' else it }.joinToString("")
        onFailure.report(
            SculkFailure.InvalidInput(
                location = "vote receiver tokens",
                expected = "a token for the service '$shown'",
                received = "none, so its votes are checked against the '${VoteReceiverSettings.DEFAULT_SERVICE}' token",
                hint = "Service names match without regard to case. If this list has a token of its own, add it under its service name.",
            ),
        )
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

    private fun reject(reason: Reason, remote: InetAddress, protocol: VotifierProtocol?, service: String?, text: String) {
        report(record(reason, remote, protocol, service, text))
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

    private fun record(
        reason: Reason,
        remote: InetAddress,
        protocol: VotifierProtocol?,
        service: String?,
        text: String = VotifierWire.explain(reason),
    ): VoteRejection {
        rejected.incrementAndGet(reason.ordinal)
        noteError("$reason from ${remote.hostAddress}${protocol?.let { " over $it" } ?: ""}: $text")
        return VoteRejection(reason, remote, protocol, service, clock.now())
    }

    private fun report(rejection: VoteRejection) {
        turnedAway.deliver(rejection).forEach { onFailure.report(SculkFailure.OperationFailed("handle a vote rejection", it)) }
    }

    private fun noteError(message: String) {
        lastError.set(LastError(message, clock.now()))
    }

    companion object {
        private const val ACCEPT_BACKOFF_MILLIS = 100L
        private const val CLOSE_WAIT_MILLIS = 2_000L
        private const val FLOOD_QUEUE = 256
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val BYTE = 0xFF
        private const val BITS = 8
        private const val MAX_FALLBACK_REPORTS = 32
        private const val MAX_SHOWN_SERVICE = 64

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
            val tokens = VotifierTokens.of(settings.tokens).getOrElse { return it }
            val proxies = TrustedProxies.of(settings.proxies).getOrElse { return it }
            val host = try {
                InetAddress.getByName(settings.host)
            } catch (_: UnknownHostException) {
                return SculkFailure.InvalidInput("vote receiver host", "an address of this machine", "'${settings.host}'")
            }
            val server = ServerSocket()
            try {
                server.bind(InetSocketAddress(host, settings.port), settings.limits.backlog)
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
            val receiver = EmbeddedVoteReceiver(scope, settings, server, tokens, proxies, uniqueIds, clock, onFailure)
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
