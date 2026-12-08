package studio.sculk.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.cbor.Cbor
import studio.sculk.CborBounds
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class NetworkNode private constructor(
    private val parent: SculkScope,
    private val onFailure: FailureReporter,
    private val clock: SculkClock,
    private val transport: NetworkTransport,
    private val settings: NetworkSettings,
) : Network {
    override val node: String = settings.node

    private val codec = FrameCodec(settings.secret, settings.identity, settings.node)
    private val scope: SculkScope = parent.child("network")
    private val inboundLimit = minOf(transport.maxFrameSize, settings.maxPayload + FrameCodec.OVERHEAD)
    private val listeners = ConcurrentHashMap<String, Listener<*>>()
    private val responders = ConcurrentHashMap<String, Responder<*, *>>()
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val replays = ReplayWindow(settings.maxFrameAge.inWholeMilliseconds, settings.replayCapacity)
    private val lastFullWarning = AtomicLong(Long.MIN_VALUE)
    private val answers = Answers()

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

    override suspend fun <Q : Any, R : Any> request(
        to: String,
        type: RequestType<Q, R>,
        request: Q,
        timeout: Duration?,
        idempotencyKey: String?,
    ): SculkResult<R> {
        NetworkSettings.requireNodeName(to)
        val limit = timeout ?: settings.requestTimeout
        require(limit.isPositive() && limit.isFinite()) { "A request timeout is positive and finite, not $limit." }
        val key = idempotencyKey?.toByteArray(Charsets.UTF_8)
        require(idempotencyKey == null || idempotencyKey.length in 1..MAX_KEY) {
            "An idempotency key has 1 to $MAX_KEY characters, not ${idempotencyKey?.length}."
        }
        if (closed.get()) return SculkFailure.Closed("The network of $node")
        val correlation = ids.incrementAndGet()
        val waiting = Pending(to, CompletableDeferred())
        pending[correlation] = waiting
        try {
            val encoded = cbor.encodeToByteArray(type.request, request)
            val payload = if (key == null) encoded else byteArrayOf(key.size.toByte()) + key + encoded
            val kind = if (key == null) FrameKind.REQUEST else FrameKind.IDEMPOTENT_REQUEST
            val timeoutMillis = limit.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
            val leaving = sendFrame(kind, to, type.id, payload, correlation, timeoutMillis)
            if (leaving is SculkFailure) return leaving
            val answer = withTimeoutOrNull(limit) { waiting.answer.await() }
                ?: return if (closed.get()) {
                    SculkFailure.Closed(
                        "The network of $node",
                    )
                } else {
                    SculkFailure.Timeout("A ${type.id} request to $to", limit)
                }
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
        if (closed.get()) return SculkFailure.Closed("The network of $node")
        if (payload.size > settings.maxPayload) {
            oversized.incrementAndGet()
            return NetworkFailure.TooLarge(type, payload.size, settings.maxPayload)
        }
        val frame =
            Frame(kind, ids.incrementAndGet(), correlation, clock.now().toEpochMilli(), timeoutMillis, node, to, type, payload)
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
        val now = clock.now().toEpochMilli()
        if (abs(now - frame.sentAtMillis) > settings.maxFrameAge.inWholeMilliseconds) {
            rejectedReplay.incrementAndGet()
            return
        }
        when (replays.sight(frame.from, frame.id, now)) {
            Sighting.FIRST -> Unit

            Sighting.REPEATED -> return run { rejectedReplay.incrementAndGet() }

            Sighting.FULL -> return run {
                rejectedReplay.incrementAndGet()
                val last = lastFullWarning.get()
                if (now - last >= FULL_WARNING_INTERVAL && lastFullWarning.compareAndSet(last, now)) {
                    onFailure.report(
                        NetworkFailure.Dropped(
                            node,
                            "frames, since ${settings.replayCapacity} arrived within ${settings.maxFrameAge * 2}",
                            "Raise NetworkSettings.replayCapacity if this traffic is genuine.",
                        ),
                    )
                }
            }
        }
        received.incrementAndGet()
        when (frame.kind) {
            FrameKind.MESSAGE -> listeners[frame.type]?.deliver(frame) ?: unhandled.incrementAndGet()

            FrameKind.REQUEST, FrameKind.IDEMPOTENT_REQUEST -> responders[frame.type]?.handle(frame) ?: run {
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
        // Messages waiting per sender; a sender has an entry exactly while one coroutine drains it, so
        // one sender's messages run one at a time in arrival order, and different senders in parallel.
        private val waiting = HashMap<String, ArrayDeque<T>>()

        fun deliver(frame: Frame) {
            val message = decode(type.serializer, frame.payload)
            if (message == null) {
                malformed.incrementAndGet()
                return
            }
            val start = synchronized(waiting) {
                val queue = waiting[frame.from]
                when {
                    queue == null -> {
                        waiting[frame.from] = ArrayDeque(listOf(message))
                        true
                    }

                    queue.size >= MAX_WAITING -> {
                        unhandled.incrementAndGet()
                        onFailure.report(
                            NetworkFailure.Dropped(node, "a ${type.id} message from ${frame.from}, since $MAX_WAITING are already waiting"),
                        )
                        false
                    }

                    else -> {
                        queue.addLast(message)
                        false
                    }
                }
            }
            if (start) launch(dispatcher) { drain(frame.from) }
        }

        private suspend fun drain(from: String) {
            var drained = false
            try {
                while (!drained) {
                    val next = synchronized(waiting) {
                        waiting.getValue(from).removeFirstOrNull().also { if (it == null) waiting.remove(from) }
                    }
                    if (next == null) drained = true else run(from, next)
                }
            } finally {
                // Cancelled with messages left: they are dropped, and the next one starts a new drain.
                if (!drained) synchronized(waiting) { waiting.remove(from) }
            }
        }

        private suspend fun run(from: String, message: T) {
            try {
                withTimeoutOrNull(settings.handlerTimeout) { handler(from, message) }
                    ?: onFailure.report(handlerTimeout("handle a ${type.id} message from $from"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure.report(SculkFailure.OperationFailed("handle a ${type.id} message from $from on $node", error))
            }
        }
    }

    private inner class Responder<Q : Any, R : Any>(
        private val type: RequestType<Q, R>,
        private val dispatcher: CoroutineDispatcher,
        private val handler: suspend (String, Q) -> SculkResult<R>,
    ) {
        fun handle(frame: Frame) {
            val deadline = TimeSource.Monotonic.markNow() + frame.timeoutMillis.milliseconds
            val (key, body) = splitKey(frame) ?: return run {
                malformed.incrementAndGet()
                reply(frame, FrameKind.FAILURE, failurePayload(REMOTE, "the idempotency key is malformed"))
            }
            val request = decode(type.request, body) ?: return run {
                malformed.incrementAndGet()
                reply(
                    frame,
                    FrameKind.FAILURE,
                    failurePayload(REMOTE, "the request did not decode as ${type.request.descriptor.serialName}"),
                )
            }
            val (answer, first) = if (key == null) CompletableDeferred<Reply>() to true else answers.claim("${frame.from}/${type.id}/$key")
            launch(dispatcher) {
                if (first) {
                    // Never cut off at the deadline: a handler stopped half-way leaves a change half made.
                    try {
                        answer.complete(run(frame.from, request))
                    } finally {
                        answer.cancel()
                    }
                }
                val reply = answer.await()
                // The requester stopped waiting at its deadline; an answer after it would only be dropped there.
                if (deadline.hasNotPassedNow()) reply(frame, reply.kind, reply.payload)
            }
        }

        private suspend fun run(from: String, request: Q): Reply {
            val result = try {
                withTimeoutOrNull(settings.handlerTimeout) { handler(from, request) }
                    ?: handlerTimeout("answer a ${type.id} request from $from").also(onFailure::report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure.report(SculkFailure.OperationFailed("answer a ${type.id} request from $from on $node", error))
                SculkFailure.OperationFailed("answer ${type.id}", error)
            }
            return when (result) {
                is SculkResult.Success -> Reply(FrameKind.RESPONSE, cbor.encodeToByteArray(type.response, result.value))
                is SculkFailure -> Reply(FrameKind.FAILURE, failurePayload(REMOTE, result.describe()))
            }
        }
    }

    private fun handlerTimeout(what: String): SculkFailure = SculkFailure.Timeout(
        "A handler on $node to $what",
        settings.handlerTimeout,
        hint = "It was cancelled; make it faster, move slow work out of it, or raise NetworkSettings.handlerTimeout.",
    )

    internal class Reply(val kind: FrameKind, val payload: ByteArray)

    /** The idempotency key and the request body of [frame]; the key is null for a plain request, and the pair null when malformed. */
    private fun splitKey(frame: Frame): Pair<String?, ByteArray>? {
        if (frame.kind != FrameKind.IDEMPOTENT_REQUEST) return null to frame.payload
        val length = frame.payload.firstOrNull()?.toInt()?.and(0xFF) ?: return null
        if (length == 0 || frame.payload.size < 1 + length) return null
        val key = String(frame.payload, 1, length, Charsets.UTF_8)
        return key to frame.payload.copyOfRange(1 + length, frame.payload.size)
    }

    /**
     * The answers of idempotent requests by sender, type and key, so a retry gets the first run's
     * answer instead of running again. Bounded: an entry older than [RETENTION] or past [CAPACITY]
     * is forgotten, oldest first, but never while its handler still runs.
     */
    internal class Answers {
        private class Entry(val answer: CompletableDeferred<Reply>, val at: TimeMark)

        private val entries = LinkedHashMap<String, Entry>()

        /** The answer for [key], and whether the caller claimed it first and must run the handler. */
        fun claim(key: String): Pair<CompletableDeferred<Reply>, Boolean> = synchronized(entries) {
            val iterator = entries.values.iterator()
            while (iterator.hasNext()) {
                val oldest = iterator.next()
                val expired = oldest.at.elapsedNow() > RETENTION || entries.size >= CAPACITY
                if (!expired || !oldest.answer.isCompleted) break
                iterator.remove()
            }
            entries[key]?.let { existing -> if (!existing.answer.isCancelled) return existing.answer to false }
            val created = CompletableDeferred<Reply>()
            entries[key] = Entry(created, TimeSource.Monotonic.markNow())
            created to true
        }

        private companion object {
            val RETENTION = 10.minutes
            const val CAPACITY = 10_000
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

    internal enum class Sighting { FIRST, REPEATED, FULL }

    /**
     * Frames seen within the age window, by sender and id, holding at most [capacity]. A sighting is
     * forgotten only once its frame is too old to be accepted again; forgetting one sooner would let
     * that frame be replayed, so when the window is full a new frame is refused instead.
     */
    internal class ReplayWindow(private val windowMillis: Long, private val capacity: Int) {
        private val seen = LinkedHashMap<String, Long>()

        fun sight(from: String, id: Long, now: Long): Sighting = synchronized(seen) {
            val iterator = seen.values.iterator()
            // A frame is accepted while its sent-at is within the window of now, which spans 2 windows of arrival time.
            while (iterator.hasNext() && now - iterator.next() > 2 * windowMillis) iterator.remove()
            val key = "$from/$id"
            when {
                key in seen -> Sighting.REPEATED
                seen.size >= capacity -> Sighting.FULL
                else -> Sighting.FIRST.also { seen[key] = now }
            }
        }
    }

    companion object {
        private const val NO_RESPONDER: Byte = 1
        private const val REMOTE: Byte = 2
        private const val MAX_REASON = 500
        private const val MAX_KEY = 64
        private const val MAX_WAITING = 1024
        private const val FULL_WARNING_INTERVAL = 60_000L
        private val cbor = Cbor { ignoreUnknownKeys = true }

        /** [bytes] as a [T], or null when a peer sent bytes that are not one. */
        internal fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = if (!CborBounds.fits(bytes)) {
            null
        } else {
            try {
                cbor.decodeFromByteArray(serializer, bytes)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IndexOutOfBoundsException) {
                null
            }
        }

        suspend fun open(
            scope: SculkScope,
            settings: NetworkSettings,
            transport: NetworkTransport,
            clock: SculkClock,
            onFailure: FailureReporter,
        ): SculkResult<Network> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a network opened in it would never close." }
            val network = NetworkNode(scope, onFailure, clock, transport, settings)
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
                    scope.resources.own(network)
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
