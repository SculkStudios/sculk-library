@file:OptIn(ExperimentalSerializationApi::class)

package studio.sculk.testkit

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.cbor.Cbor
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrElse
import studio.sculk.network.Carrier
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.NetworkSettings
import studio.sculk.network.NetworkStats
import studio.sculk.network.RequestType
import studio.sculk.testing.Faults
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Nodes of a [Network] in memory, for testing the code that sends, listens and answers without a
 * runtime, a transport or a secret. Every message and request is encoded as CBOR and decoded at the
 * other end, so a type that does not serialize, or a message above [maxPayload], fails as it would
 * on a server.
 *
 * Handlers run in [scope], never in the context they declare: give it a `runTest` scope's
 * `backgroundScope` and deliver with `runCurrent` or `advanceTimeBy` (`advanceUntilIdle` skips
 * background work); request timeouts run in the same virtual time. A context the
 * node could not run in is still refused: the node named [Network.PROXY] has `Proxy` and `Async`,
 * every other node all but `Proxy`. The guarantees a plugin relies on hold as on a server: messages
 * from one sender reach a listener one at a time in the order sent, at most 1024 waiting; a
 * responder runs to the end past the requester's timeout; a request with an idempotency key runs its
 * handler once per key and sender, for the fake's lifetime. A [disconnect]ed node has no carrier, so
 * a send to or from it fails with [NetworkFailure.NoCarrier] and nothing is queued.
 *
 * Frames are not modelled: nothing here signs, forges or replays one. Test frame security with
 * [Network.open] over [FakePluginNetwork] instead. A handler that throws is kept in [failures].
 *
 * ```kotlin
 * val network = FakeNetwork(backgroundScope)
 * val lobby = network.node("lobby")
 * network.node(Network.PROXY).send("lobby", ANNOUNCE, Announcement("restart"))
 * ```
 */
@SculkExperimental
public class FakeNetwork(
    private val scope: CoroutineScope,
    public val maxPayload: Int = NetworkSettings.DEFAULT_MAX_PAYLOAD,
    public val requestTimeout: Duration = 5.seconds,
) {
    private val cbor = Cbor { ignoreUnknownKeys = true }
    private val nodes = ConcurrentHashMap<String, Node>()
    private val offline: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val thrown = CopyOnWriteArrayList<Throwable>()

    init {
        require(maxPayload in 1..NetworkSettings.MAX_PAYLOAD_LIMIT) {
            "maxPayload is between 1 and ${NetworkSettings.MAX_PAYLOAD_LIMIT} bytes, not $maxPayload."
        }
        require(requestTimeout.isPositive() && requestTimeout.isFinite()) { "requestTimeout is positive and finite, not $requestTimeout." }
    }

    /**
     * Faults to inject, for every node. Operations are named `send <type>`, `broadcast <type>` and
     * `request <type>`, with the type's id, such as `request economy:balance`.
     * [Faults.Kind.FAIL] returns the failure given, nothing sent. [Faults.Kind.DROP] loses the
     * message, or the answer to a request: the sender is told it went, a listener never sees it, and
     * a responder's handler runs but its answer never returns, so the requester times out, as when a
     * server stops after acting. [Faults.Kind.TIME_OUT] applies to requests: the request never
     * arrives and the requester times out.
     */
    public val faults: Faults = Faults("FakeNetwork", emptyMap())

    /** Every exception a listener or responder threw, oldest first. */
    public val failures: List<Throwable> get() = thrown.toList()

    /** The node named [name], created on first use and connected. Throws [IllegalArgumentException] for an invalid node name. */
    public fun node(name: String): Network {
        NetworkSettings.requireNodeName(name)
        return nodes.computeIfAbsent(name) { Node(it) }
    }

    /** Takes [name] off the network, as a server is when its last player leaves: nothing reaches it and it reaches nothing. */
    public fun disconnect(name: String) {
        offline += name
    }

    /** Puts [name] back on the network. */
    public fun connect(name: String) {
        offline -= name
    }

    private fun reachable(from: String, to: String): String? = when {
        from in offline -> "$from is disconnected"
        to in offline -> "$to is disconnected"
        nodes[to]?.isOpen != true -> "no node $to is on the network"
        else -> null
    }

    private fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T? = try {
        cbor.decodeFromByteArray(serializer, bytes)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private sealed interface Reply {
        class Answer(val bytes: ByteArray) : Reply

        class Failed(val reason: String) : Reply

        data object NoResponder : Reply
    }

    private inner class Node(override val node: String) : Network {
        private val listeners = ConcurrentHashMap<String, Listener<*>>()
        private val responders = ConcurrentHashMap<String, Responder<*, *>>()
        private val answers = ConcurrentHashMap<Triple<String, String, String>, CompletableDeferred<Reply>>()
        private val closing = CompletableDeferred<Unit>()
        private val sent = AtomicLong()
        private val received = AtomicLong()
        private val malformed = AtomicLong()
        private val unhandled = AtomicLong()
        private val oversized = AtomicLong()

        val isOpen: Boolean get() = !closing.isCompleted

        override fun carrier(node: String): Capability<Carrier> {
            if (!isOpen) return Capability.Unavailable("the network of ${this.node} is closed")
            if (node == this.node) return Capability.Native(Carrier("this node"))
            if (node == Network.BROADCAST) {
                return if (this.node in offline) Capability.Unavailable("${this.node} is disconnected") else Capability.Native(CARRIER)
            }
            return reachable(this.node, node)?.let { Capability.Unavailable(it) } ?: Capability.Native(CARRIER)
        }

        override suspend fun <T : Any> send(to: String, type: MessageType<T>, message: T): SculkResult<Unit> {
            NetworkSettings.requireNodeName(to)
            val bytes = encode(type.id, type.serializer, message).getOrElse { return it }
            val target = target(to).getOrElse { return it }
            val fault = faults.take("send ${type.id}", ONE_WAY)
            fault?.failure?.let { return it }
            sent.incrementAndGet()
            if (fault == null) target.deliver(node, type.id, bytes)
            return SculkResult.ok()
        }

        override suspend fun <T : Any> broadcast(type: MessageType<T>, message: T): SculkResult<Unit> {
            val bytes = encode(type.id, type.serializer, message).getOrElse { return it }
            if (node in offline) return NetworkFailure.NoCarrier(Network.BROADCAST, "$node is disconnected")
            val fault = faults.take("broadcast ${type.id}", ONE_WAY)
            fault?.failure?.let { return it }
            sent.incrementAndGet()
            if (fault != null) return SculkResult.ok()
            nodes.values.filter { it !== this && it.isOpen && it.node !in offline }.forEach { it.deliver(node, type.id, bytes) }
            return SculkResult.ok()
        }

        override suspend fun <Q : Any, R : Any> request(
            to: String,
            type: RequestType<Q, R>,
            request: Q,
            timeout: Duration?,
            idempotencyKey: String?,
        ): SculkResult<R> {
            NetworkSettings.requireNodeName(to)
            val limit = timeout ?: requestTimeout
            require(limit.isPositive() && limit.isFinite()) { "A request timeout is positive and finite, not $limit." }
            require(idempotencyKey == null || idempotencyKey.length in 1..MAX_KEY) {
                "An idempotency key has 1 to $MAX_KEY characters, not ${idempotencyKey?.length}."
            }
            val bytes = encode(type.id, type.request, request).getOrElse { return it }
            val target = target(to).getOrElse { return it }
            val fault = faults.take("request ${type.id}", Faults.Kind.entries.toSet())
            fault?.failure?.let { return it }
            sent.incrementAndGet()
            val delivered = if (fault?.kind == Faults.Kind.TIME_OUT) null else target.answer(node, type.id, bytes, idempotencyKey)
            // A dropped answer and a request that never arrived both leave the requester waiting for nothing.
            val answer = if (fault == null && delivered != null) delivered else CompletableDeferred()
            val reply = withTimeoutOrNull(limit) {
                select {
                    answer.onAwait { it }
                    closing.onAwait { null }
                }
            }
            return when (reply) {
                null -> if (isOpen) {
                    SculkFailure.Timeout(
                        "A ${type.id} request to $to",
                        limit,
                    )
                } else {
                    SculkFailure.Closed("The network of $node")
                }

                Reply.NoResponder -> NetworkFailure.NoResponder(to, type.id)

                is Reply.Failed -> NetworkFailure.Remote(to, type.id, reply.reason)

                is Reply.Answer -> decode(type.response, reply.bytes)?.let { SculkResult.success(it) }
                    ?: SculkFailure.InvalidInput(
                        "The answer to ${type.id} from $to",
                        "a ${type.response.descriptor.serialName}",
                        "bytes that do not decode",
                    )
            }
        }

        override fun <T : Any> listen(
            type: MessageType<T>,
            context: ExecutionContext,
            handler: suspend (from: String, message: T) -> Unit,
        ): SculkHandle {
            requireContext(context)
            val listener = Listener(type, handler)
            check(listeners.putIfAbsent(type.id, listener) == null) { "${type.id} already has a handler on $node." }
            return SculkHandle.once { listeners.remove(type.id, listener) }
        }

        override fun <Q : Any, R : Any> respond(
            type: RequestType<Q, R>,
            context: ExecutionContext,
            handler: suspend (from: String, request: Q) -> SculkResult<R>,
        ): SculkHandle {
            requireContext(context)
            val responder = Responder(type, handler)
            check(responders.putIfAbsent(type.id, responder) == null) { "${type.id} already has a responder on $node." }
            return SculkHandle.once { responders.remove(type.id, responder) }
        }

        override fun stats(): NetworkStats =
            NetworkStats(sent.get(), received.get(), 0, 0, malformed.get(), unhandled.get(), oversized.get())

        override fun close() {
            if (!closing.complete(Unit)) return
            listeners.clear()
            responders.clear()
        }

        private fun requireContext(context: ExecutionContext) {
            val supported = if (node == Network.PROXY) {
                context == ExecutionContext.Proxy || context == ExecutionContext.Async
            } else {
                context != ExecutionContext.Proxy
            }
            require(supported) { "$context is not available on ${if (node == Network.PROXY) "a proxy" else "a server"}." }
        }

        private fun <T> encode(type: String, serializer: KSerializer<T>, value: T): SculkResult<ByteArray> {
            if (!isOpen) return SculkFailure.Closed("The network of $node")
            val bytes = cbor.encodeToByteArray(serializer, value)
            if (bytes.size > maxPayload) {
                oversized.incrementAndGet()
                return NetworkFailure.TooLarge(type, bytes.size, maxPayload)
            }
            return SculkResult.success(bytes)
        }

        private fun target(to: String): SculkResult<Node> {
            if (to == node) return SculkResult.success(this)
            reachable(node, to)?.let { return NetworkFailure.NoCarrier(to, it) }
            return SculkResult.success(nodes.getValue(to))
        }

        fun deliver(from: String, type: String, bytes: ByteArray) {
            if (!isOpen) return
            received.incrementAndGet()
            listeners[type]?.deliver(from, bytes) ?: unhandled.incrementAndGet()
        }

        fun answer(from: String, type: String, bytes: ByteArray, key: String?): CompletableDeferred<Reply> {
            received.incrementAndGet()
            val responder = responders[type] ?: return run {
                unhandled.incrementAndGet()
                CompletableDeferred<Reply>(Reply.NoResponder)
            }
            if (key == null) return CompletableDeferred<Reply>().also { responder.start(from, bytes, it) }
            val claimed = CompletableDeferred<Reply>()
            val existing = answers.putIfAbsent(Triple(from, type, key), claimed)
            if (existing == null) responder.start(from, bytes, claimed)
            return existing ?: claimed
        }

        private inner class Listener<T : Any>(private val type: MessageType<T>, private val handler: suspend (String, T) -> Unit) {
            // A sender has an entry exactly while one coroutine drains it, so its messages run one at a time in order.
            private val waiting = HashMap<String, ArrayDeque<T>>()

            fun deliver(from: String, bytes: ByteArray) {
                val message = decode(type.serializer, bytes) ?: return run { malformed.incrementAndGet() }
                val start = synchronized(waiting) {
                    val queue = waiting[from]
                    when {
                        queue == null -> true.also { waiting[from] = ArrayDeque(listOf(message)) }
                        queue.size >= MAX_WAITING -> false.also { unhandled.incrementAndGet() }
                        else -> false.also { queue.addLast(message) }
                    }
                }
                if (start) scope.launch { drain(from) }
            }

            private suspend fun drain(from: String) {
                while (true) {
                    val next = synchronized(waiting) {
                        waiting.getValue(from).removeFirstOrNull().also { if (it == null) waiting.remove(from) }
                    } ?: return
                    try {
                        handler(from, next)
                    } catch (error: Exception) {
                        // A handler's own withTimeout fails that message only, as on a server; the scope closing ends the drain.
                        if (!currentCoroutineContext().isActive) synchronized(waiting) { waiting.remove(from) }
                        currentCoroutineContext().ensureActive()
                        thrown += error
                    }
                }
            }
        }

        private inner class Responder<Q : Any, R : Any>(
            private val type: RequestType<Q, R>,
            private val handler: suspend (String, Q) -> SculkResult<R>,
        ) {
            fun start(from: String, bytes: ByteArray, answer: CompletableDeferred<Reply>) {
                val request = decode(type.request, bytes) ?: return run {
                    malformed.incrementAndGet()
                    answer.complete(Reply.Failed("the request did not decode as ${type.request.descriptor.serialName}"))
                }
                // Launched apart from the requester, so its timeout never cuts a handler off half-way through a change.
                scope.launch {
                    try {
                        answer.complete(reply(handler(from, request)))
                    } catch (error: Exception) {
                        if (!currentCoroutineContext().isActive) answer.complete(Reply.Failed("the handler was cancelled"))
                        currentCoroutineContext().ensureActive()
                        thrown += error
                        answer.complete(Reply.Failed(SculkFailure.OperationFailed("answer ${type.id}", error).describe()))
                    }
                }
            }

            private fun reply(result: SculkResult<R>): Reply = when (result) {
                is SculkResult.Success -> {
                    val bytes = cbor.encodeToByteArray(type.response, result.value)
                    if (bytes.size > maxPayload) Reply.Failed("the answer is above the size limit") else Reply.Answer(bytes)
                }

                is SculkFailure -> Reply.Failed(result.describe())
            }
        }
    }

    private companion object {
        val CARRIER = Carrier("FakeNetwork")
        val ONE_WAY = setOf(Faults.Kind.FAIL, Faults.Kind.DROP)
        const val MAX_KEY = 64
        const val MAX_WAITING = 1024
    }
}
