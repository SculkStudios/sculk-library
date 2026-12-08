package studio.sculk.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.cbor.Cbor
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.runtime.SculkRuntime
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class NetworkNode private constructor(
    private val runtime: SculkRuntime,
    private val transport: NetworkTransport,
    private val settings: NetworkSettings,
) : Network {
    override val node: String = settings.node

    private val codec = FrameCodec(settings.secret, settings.identity, settings.node)
    private val cbor = Cbor { ignoreUnknownKeys = true }
    private val scope: SculkScope = runtime.scope.child("network")
    private val inboundLimit = minOf(transport.maxFrameSize, settings.maxPayload + FrameCodec.OVERHEAD)
    private val listeners = ConcurrentHashMap<String, Listener<*>>()
    private val responders = ConcurrentHashMap<String, Responder<*, *>>()
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val replays = ReplayWindow(settings.maxFrameAge.inWholeMilliseconds)

    // Starts at a random point so ids stay unique across restarts of this node within the replay window.
    private val ids = AtomicLong(SecureRandom().nextLong())
    private val closed = AtomicBoolean()

    @Volatile
    private var inbound: SculkHandle? = null

    private val sent = AtomicLong()
    private val received = AtomicLong()
    private val rejectedAuthentication = AtomicLong()
    private val rejectedReplay = AtomicLong()
    private val malformed = AtomicLong()
    private val unhandled = AtomicLong()
    private val oversized = AtomicLong()

    private class Pending(val node: String, val answer: CompletableDeferred<Frame?>)

    override fun carrier(node: String): Capability<Carrier> =
        if (node == this.node) Capability.Native(Carrier("this node")) else transport.carrier(node)

    override suspend fun <T : Any> send(to: String, type: MessageType<T>, message: T): SculkResult<Unit> {
        NetworkSettings.requireNodeName(to)
        return sendFrame(
            FrameKind.MESSAGE,
            to,
            type.id,
            cbor.encodeToByteArray(type.serializer, message),
            correlation = 0,
            timeoutMillis = 0,
        )
    }

    override suspend fun <T : Any> broadcast(type: MessageType<T>, message: T): SculkResult<Unit> = sendFrame(
        FrameKind.MESSAGE,
        Network.BROADCAST,
        type.id,
        cbor.encodeToByteArray(type.serializer, message),
        correlation = 0,
        timeoutMillis = 0,
    )

    override suspend fun <Q : Any, R : Any> request(to: String, type: RequestType<Q, R>, request: Q, timeout: Duration?): SculkResult<R> {
        NetworkSettings.requireNodeName(to)
        val limit = timeout ?: settings.requestTimeout
        require(limit.isPositive() && limit.isFinite()) { "A request timeout is positive and finite, not $limit." }
        if (closed.get()) return NetworkFailure.Closed(node)
        val correlation = ids.incrementAndGet()
        val waiting = Pending(to, CompletableDeferred())
        pending[correlation] = waiting
        try {
            val payload = cbor.encodeToByteArray(type.request, request)
            val timeoutMillis = limit.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            val leaving = sendFrame(FrameKind.REQUEST, to, type.id, payload, correlation, timeoutMillis)
            if (leaving is SculkFailure) return leaving
            val answer = withTimeoutOrNull(limit) { waiting.answer.await() }
                ?: return if (closed.get()) NetworkFailure.Closed(node) else SculkFailure.Timeout("A ${type.id} request to $to", limit)
            return when (answer.kind) {
                FrameKind.RESPONSE -> decode(type.response, answer.payload)?.let { SculkResult.success(it) }
                    ?: SculkFailure.InvalidInput(
                        "The answer to ${type.id} from $to",
                        "a ${type.response.descriptor.serialName}",
                        "bytes that do not decode",
                    )

                else -> failureFrom(to, type.id, answer.payload)
            }
        } finally {
            pending.remove(correlation, waiting)
        }
    }

    override fun <T : Any> listen(
        type: MessageType<T>,
        context: ExecutionContext,
        handler: suspend (from: String, message: T) -> Unit,
    ): SculkHandle {
        val listener = Listener(type, dispatcher(context), handler)
        check(listeners.putIfAbsent(type.id, listener) == null) { "${type.id} already has a handler on $node." }
        return SculkHandle.once { listeners.remove(type.id, listener) }
    }

    override fun <Q : Any, R : Any> respond(
        type: RequestType<Q, R>,
        context: ExecutionContext,
        handler: suspend (from: String, request: Q) -> SculkResult<R>,
    ): SculkHandle {
        val responder = Responder(type, dispatcher(context), handler)
        check(responders.putIfAbsent(type.id, responder) == null) { "${type.id} already has a responder on $node." }
        return SculkHandle.once { responders.remove(type.id, responder) }
    }

    private fun dispatcher(context: ExecutionContext): CoroutineDispatcher {
        require(scope.execution.executor.supports(context)) { "$context is not available on ${scope.execution.executor.platform}." }
        return scope.execution.dispatcher(context)
    }

    override fun stats(): NetworkStats = NetworkStats(
        sent.get(),
        received.get(),
        rejectedAuthentication.get(),
        rejectedReplay.get(),
        malformed.get(),
        unhandled.get(),
        oversized.get(),
    )

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        inbound?.close()
        pending.values.forEach { it.answer.complete(null) }
        listeners.clear()
        responders.clear()
        scope.close()
    }

    private suspend fun sendFrame(
        kind: FrameKind,
        to: String,
        type: String,
        payload: ByteArray,
        correlation: Long,
        timeoutMillis: Int,
    ): SculkResult<Unit> {
        if (closed.get()) return NetworkFailure.Closed(node)
        if (payload.size > settings.maxPayload) {
            oversized.incrementAndGet()
            return NetworkFailure.TooLarge(type, payload.size, settings.maxPayload)
        }
        val frame =
            Frame(kind, ids.incrementAndGet(), correlation, runtime.clock.now().toEpochMilli(), timeoutMillis, node, to, type, payload)
        val bytes = codec.encode(frame)
        if (bytes.size > transport.maxFrameSize) {
            oversized.incrementAndGet()
            return NetworkFailure.TooLarge(type, bytes.size, transport.maxFrameSize)
        }
        if (to == node) {
            accept(frame)
            return SculkResult.ok()
        }
        val result = try {
            transport.send(to, bytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SculkFailure.OperationFailed("send a frame to $to over ${transport.name}", error)
        }
        if (result is SculkResult.Success) sent.incrementAndGet()
        return result
    }

    /** Every frame from the transport enters here, on its thread; nothing in a frame is read before it is authenticated. */
    fun receive(bytes: ByteArray) {
        if (closed.get()) return
        when (val decoded = codec.decode(bytes, inboundLimit)) {
            Decoded.Oversized -> oversized.incrementAndGet()
            Decoded.Unauthenticated -> rejectedAuthentication.incrementAndGet()
            Decoded.Malformed -> malformed.incrementAndGet()
            is Decoded.Accepted -> accept(decoded.frame)
        }
    }

    private fun accept(frame: Frame) {
        // A broadcast comes back to its sender on pub/sub transports.
        if (frame.from == node && frame.to == Network.BROADCAST) return
        if (frame.to != node && frame.to != Network.BROADCAST) {
            unhandled.incrementAndGet()
            return
        }
        val now = runtime.clock.now().toEpochMilli()
        if (abs(now - frame.sentAtMillis) > settings.maxFrameAge.inWholeMilliseconds || !replays.firstSighting(frame.from, frame.id, now)) {
            rejectedReplay.incrementAndGet()
            return
        }
        received.incrementAndGet()
        when (frame.kind) {
            FrameKind.MESSAGE -> listeners[frame.type]?.deliver(frame) ?: unhandled.incrementAndGet()

            FrameKind.REQUEST -> responders[frame.type]?.handle(frame) ?: run {
                unhandled.incrementAndGet()
                reply(frame, FrameKind.FAILURE, failurePayload(NO_RESPONDER, "no handler"))
            }

            FrameKind.RESPONSE, FrameKind.FAILURE -> {
                val waiting = pending[frame.correlation]
                if (waiting != null && waiting.node == frame.from) waiting.answer.complete(frame) else unhandled.incrementAndGet()
            }
        }
    }

    private fun launch(dispatcher: CoroutineDispatcher, block: suspend () -> Unit) {
        try {
            scope.launch(dispatcher) { block() }
        } catch (_: IllegalStateException) {
            // The scope closed between the frame arriving and its handler starting; the network is closing.
        }
    }

    private inner class Listener<T : Any>(
        private val type: MessageType<T>,
        private val dispatcher: CoroutineDispatcher,
        private val handler: suspend (String, T) -> Unit,
    ) {
        fun deliver(frame: Frame) {
            val message = decode(type.serializer, frame.payload)
            if (message == null) {
                malformed.incrementAndGet()
                return
            }
            launch(dispatcher) {
                try {
                    handler(frame.from, message)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    runtime.log.error("The ${type.id} handler on $node failed for a message from ${frame.from}.", error)
                }
            }
        }
    }

    private inner class Responder<Q : Any, R : Any>(
        private val type: RequestType<Q, R>,
        private val dispatcher: CoroutineDispatcher,
        private val handler: suspend (String, Q) -> SculkResult<R>,
    ) {
        fun handle(frame: Frame) {
            val request = decode(type.request, frame.payload) ?: return run {
                malformed.incrementAndGet()
                reply(
                    frame,
                    FrameKind.FAILURE,
                    failurePayload(REMOTE, "the request did not decode as ${type.request.descriptor.serialName}"),
                )
            }
            launch(dispatcher) {
                // The requester stops waiting at its timeout; an answer after that would be dropped.
                val result = withTimeoutOrNull(frame.timeoutMillis.milliseconds) {
                    try {
                        handler(frame.from, request)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        runtime.log.error("The ${type.id} responder on $node failed for a request from ${frame.from}.", error)
                        SculkFailure.OperationFailed("answer ${type.id}", error)
                    }
                } ?: return@launch
                when (result) {
                    is SculkResult.Success -> reply(frame, FrameKind.RESPONSE, cbor.encodeToByteArray(type.response, result.value))
                    is SculkFailure -> reply(frame, FrameKind.FAILURE, failurePayload(REMOTE, result.describe()))
                }
            }
        }
    }

    private fun reply(request: Frame, kind: FrameKind, payload: ByteArray) {
        val answer = if (payload.size > settings.maxPayload) failurePayload(REMOTE, "the answer is above the size limit") else payload
        val actualKind = if (answer === payload) kind else FrameKind.FAILURE
        launch(scope.execution.dispatcher(ExecutionContext.Async)) {
            // An answer that cannot leave is not retried: the requester's timeout reports it.
            sendFrame(actualKind, request.from, request.type, answer, request.correlation, timeoutMillis = 0)
        }
    }

    private fun failurePayload(code: Byte, reason: String): ByteArray = byteArrayOf(code) + reason.take(MAX_REASON).toByteArray()

    private fun <R> failureFrom(to: String, type: String, payload: ByteArray): SculkResult<R> {
        val reason = if (payload.size > 1) String(payload, 1, payload.size - 1) else "no reason given"
        return if (payload.firstOrNull() == NO_RESPONDER) NetworkFailure.NoResponder(to, type) else NetworkFailure.Remote(to, type, reason)
    }

    private fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = try {
        cbor.decodeFromByteArray(serializer, bytes)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    /** Frames seen within the age window, by sender and id. Bounded: past [CAPACITY] the oldest sighting is forgotten. */
    private class ReplayWindow(private val windowMillis: Long) {
        private val seen = LinkedHashMap<String, Long>()

        fun firstSighting(from: String, id: Long, now: Long): Boolean = synchronized(seen) {
            val iterator = seen.values.iterator()
            while (iterator.hasNext()) {
                if (now - iterator.next() <= 2 * windowMillis && seen.size < CAPACITY) break
                iterator.remove()
            }
            seen.putIfAbsent("$from/$id", now) == null
        }

        private companion object {
            const val CAPACITY = 100_000
        }
    }

    companion object {
        private const val NO_RESPONDER: Byte = 1
        private const val REMOTE: Byte = 2
        private const val MAX_REASON = 500

        suspend fun open(runtime: SculkRuntime, transport: NetworkTransport, settings: NetworkSettings): SculkResult<Network> {
            val network = NetworkNode(runtime, transport, settings)
            val opened = try {
                transport.open(settings.node, network::receive)
            } catch (cancelled: CancellationException) {
                network.close()
                throw cancelled
            } catch (error: Exception) {
                SculkFailure.OperationFailed("open ${transport.name} for ${settings.node}", error)
            }
            return when (opened) {
                is SculkResult.Success -> {
                    network.inbound = opened.value
                    runtime.scope.resources.own(network)
                    SculkResult.success(network)
                }

                is SculkFailure -> {
                    network.close()
                    opened
                }
            }
        }
    }
}
