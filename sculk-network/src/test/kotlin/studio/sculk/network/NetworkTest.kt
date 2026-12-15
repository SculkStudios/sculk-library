package studio.sculk.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encoding.Encoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.messaging.PluginMessaging
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakePluginNetwork
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
data class Announcement(val text: String, val priority: Int = 0)

@Serializable
data class BalanceQuery(val player: String)

@Serializable
data class Balance(val player: String, val coins: Long)

val ANNOUNCE = MessageType("test:announce", Announcement.serializer())
val BALANCE = RequestType("test:balance", BalanceQuery.serializer(), Balance.serializer())

/** Reads a [Balance] but never writes one, as a serializer with a bug may not. */
object UnsendableSerializer : KSerializer<Balance> by Balance.serializer() {
    override fun serialize(encoder: Encoder, value: Balance): Unit = throw SerializationException("a balance that cannot be written")
}

/** Writes a [Balance] as a serializer does whose class failed to load: with an error, not an exception. */
object BrokenSerializer : KSerializer<Balance> by Balance.serializer() {
    override fun serialize(encoder: Encoder, value: Balance): Unit = throw AssertionError("a broken serializer")
}

class NetworkTest {
    private val wires = FakePluginNetwork()
    private val runtimes = CopyOnWriteArrayList<FakeRuntime>()

    private fun node(
        name: String,
        messaging: PluginMessaging,
        secret: String = SECRET,
        clock: FakeClock? = null,
        handlerTimeout: Duration = 30.seconds,
    ): Network {
        val platform = if (messaging.isProxy) FakeRuntime.velocity() else FakeRuntime.paper()
        val runtime = if (clock == null) FakeRuntime(name, platform) else FakeRuntime(name, platform, clock = clock)
        runtime.start()
        runtimes += runtime
        return await(runtime) {
            Network.open(
                runtime.scope,
                NetworkSettings(name, Secret(secret), handlerTimeout = handlerTimeout),
                PluginMessagingTransport(messaging),
                runtime.clock,
            ).getOrThrow()
        }
    }

    /** Runs [block] on [runtime] while every runtime in the test ticks, as servers run side by side. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> await(runtime: FakeRuntime, block: suspend () -> T): T {
        val result = runtime.scope.async { block() }
        tickUntil { result.isCompleted }
        return result.getCompleted()
    }

    private fun tickUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5.seconds.inWholeNanoseconds
        while (!done()) {
            check(System.nanoTime() < deadline) { "The condition did not hold within 5 seconds." }
            runtimes.forEach { it.executor.tick() }
            if (!done()) Thread.sleep(1)
        }
    }

    private fun node(name: String, bus: Bus, identity: NodeIdentity): Network {
        val runtime = FakeRuntime(name, if (name == Network.PROXY) FakeRuntime.velocity() else FakeRuntime.paper()).also { it.start() }
        runtimes += runtime
        return await(runtime) {
            Network.open(
                runtime.scope,
                NetworkSettings(name, Secret(SECRET), identity = identity),
                bus.transport(),
                runtime.clock,
            )
                .getOrThrow()
        }
    }

    /** A pub/sub bus in memory, as Valkey is: every subscriber of a broadcast hears it, its sender included. */
    private class Bus {
        private val inboxes = java.util.concurrent.ConcurrentHashMap<String, TransportInbound>()

        fun deliver(to: String, frame: ByteArray) = inboxes.getValue(to).receive(frame)

        fun transport(): NetworkTransport = object : NetworkTransport {
            override val name: String get() = "bus"
            override val maxFrameSize: Int get() = 1 shl 20

            override fun carrier(node: String): Capability<Carrier> = Capability.Native(Carrier("bus"))

            override suspend fun send(node: String, frame: ByteArray): SculkResult<Unit> {
                if (node == Network.BROADCAST) inboxes.values.forEach { it.receive(frame) } else deliver(node, frame)
                return SculkResult.ok()
            }

            override suspend fun open(local: String, inbound: TransportInbound): SculkResult<SculkHandle> {
                inboxes[local] = inbound
                return SculkResult.success(SculkHandle.once { inboxes.remove(local, inbound) })
            }
        }
    }

    private fun runtimeOf(network: Network): FakeRuntime = runtimes.first { it.name == network.node }

    @Test
    fun `openAsync completes with the node that open would return`() {
        val runtime = FakeRuntime("lobby", FakeRuntime.paper()).also { it.start() }
        runtimes += runtime
        val settings = NetworkSettings("lobby", Secret(SECRET))
        val opened = Network.openAsync(runtime.scope, settings, PluginMessagingTransport(wires.server("lobby")), runtime.clock)
        tickUntil { opened.isDone }
        assertEquals("lobby", opened.get().getOrThrow().node)
    }

    @Test
    fun `a typed message and a request cross between proxy and backend in both directions`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val heard = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Global) { from, message -> heard += "$from:${message.text}" }
        proxy.listen(ANNOUNCE, ExecutionContext.Proxy) { from, message -> heard += "$from:${message.text}" }
        lobby.respond(BALANCE, ExecutionContext.Async) { _, query -> SculkResult.success(Balance(query.player, 42)) }
        proxy.respond(BALANCE, ExecutionContext.Async) { _, query -> SculkResult.success(Balance(query.player, 7)) }

        assertEquals(SculkResult.ok(), await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("restart soon")) })
        assertEquals(SculkResult.ok(), await(runtimeOf(lobby)) { lobby.send(Network.PROXY, ANNOUNCE, Announcement("lobby is up")) })
        tickUntil { heard.size == 2 }
        val fromProxy = await(runtimeOf(proxy)) { proxy.request("lobby", BALANCE, BalanceQuery("Steve")) }
        val fromLobby = await(runtimeOf(lobby)) { lobby.request(Network.PROXY, BALANCE, BalanceQuery("Alex")) }

        assertEquals(setOf("proxy:restart soon", "lobby:lobby is up"), heard.toSet())
        assertEquals(SculkResult.success(Balance("Steve", 42)), fromProxy)
        assertEquals(SculkResult.success(Balance("Alex", 7)), fromLobby)
    }

    @Test
    fun `with no player on the target there is no carrier and a send fails instead of queueing`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        val heard = CopyOnWriteArrayList<Announcement>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message -> heard += message }

        assertInstanceOf(Capability.Unavailable::class.java, proxy.carrier("lobby"))
        assertInstanceOf(Capability.Unavailable::class.java, lobby.carrier(Network.PROXY))
        val fromProxy = await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("anyone?")) }
        val fromLobby = await(runtimeOf(lobby)) { lobby.request(Network.PROXY, BALANCE, BalanceQuery("Steve")) }
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, fromProxy)
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, fromLobby)

        wires.connect("Steve", "lobby")
        tickUntil { true }
        assertTrue(proxy.carrier("lobby").isAvailable)
        assertTrue(heard.isEmpty(), "a failed send must not be delivered later: $heard")
    }

    @Test
    fun `a backend drops frames that are forged, signed with another secret, replayed or stale, before decoding them`() {
        // A proxy without the channel open forwards whatever a client sends, which is the case a backend must survive.
        val clock = FakeClock()
        val lobby = node("lobby", wires.server("lobby"), clock = clock)
        wires.connect("Mallory", "lobby")
        val heard = CopyOnWriteArrayList<Announcement>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message -> heard += message }
        val payload = kotlinx.serialization.cbor.Cbor.encodeToByteArray(Announcement.serializer(), Announcement("op me"))
        fun frame(secret: String, id: Long, sentAt: Long = clock.now().toEpochMilli()) =
            FrameCodec(Secret(secret)).encode(Frame(FrameKind.MESSAGE, id, 0, sentAt, 0, Network.PROXY, "lobby", ANNOUNCE.id, payload))

        val genuine = frame(SECRET, 1)
        val tampered = genuine.copyOf().also { it[it.size - 40] = (it[it.size - 40] + 1).toByte() }
        listOf(
            "not a frame".toByteArray(),
            tampered,
            frame("another-secret-entirely-of-thirty-two-bytes", 2),
            genuine,
            genuine,
            frame(SECRET, 3, sentAt = clock.now().toEpochMilli() - 61_000),
        ).forEach { wires.clientSends("Mallory", PluginMessagingTransport.DEFAULT_CHANNEL, it) }
        tickUntil { heard.isNotEmpty() }
        runtimes.forEach { it.executor.tick(5) }

        val stats = lobby.stats()
        assertEquals(listOf(Announcement("op me")), heard.toList())
        assertEquals(3, stats.rejectedAuthentication)
        assertEquals(2, stats.rejectedReplay)
        assertEquals(1, stats.received)
    }

    @Test
    fun `a full replay window refuses new frames instead of forgetting one that could be replayed`() {
        val clock = FakeClock()
        val runtime = FakeRuntime("lobby", FakeRuntime.paper(), clock = clock).also { it.start() }
        runtimes += runtime
        val bus = Bus()
        val settings = NetworkSettings("lobby", Secret(SECRET), replayCapacity = 2)
        val lobby = await(runtime) { Network.open(runtime.scope, settings, bus.transport(), runtime.clock).getOrThrow() }
        val heard = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message -> heard += message.text }
        val codec = FrameCodec(Secret(SECRET))
        fun frame(id: Long, text: String): ByteArray {
            val payload = kotlinx.serialization.cbor.Cbor.encodeToByteArray(Announcement.serializer(), Announcement(text))
            return codec.encode(
                Frame(FrameKind.MESSAGE, id, 0, clock.now().toEpochMilli(), 0, Network.PROXY, "lobby", ANNOUNCE.id, payload),
            )
        }
        val first = frame(1, "first")

        bus.deliver("lobby", first)
        bus.deliver("lobby", frame(2, "second"))
        bus.deliver("lobby", frame(3, "third"))
        bus.deliver("lobby", first)
        tickUntil { heard.size == 2 }
        runtimes.forEach { it.executor.tick(5) }

        assertEquals(listOf("first", "second"), heard.toList())
        assertEquals(2, lobby.stats().rejectedReplay)
    }

    @Test
    fun `a proxy with the channel open consumes a client's frames so no backend sees them`() {
        node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Mallory", "lobby")
        assertFalse(wires.clientSends("Mallory", PluginMessagingTransport.DEFAULT_CHANNEL, ByteArray(64)))
        assertEquals(0, lobby.stats().rejectedAuthentication)
    }

    @Test
    fun `the proxy drops a frame a backend signs in another node's name, even with the shared secret`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        val rogue = wires.server("rogue").open(PluginMessagingTransport.DEFAULT_CHANNEL) { _, _ -> }
        wires.connect("Steve", "lobby")
        wires.connect("Mallory", "rogue")
        val heard = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { from, message -> heard += "lobby<-$from:${message.text}" }
        proxy.listen(ANNOUNCE, ExecutionContext.Async) { from, message -> heard += "proxy<-$from:${message.text}" }
        val payload = kotlinx.serialization.cbor.Cbor.encodeToByteArray(Announcement.serializer(), Announcement("op Mallory"))
        val now = runtimeOf(lobby).clock.now().toEpochMilli()
        fun forged(id: Long, from: String, to: String) =
            FrameCodec(Secret(SECRET)).encode(Frame(FrameKind.MESSAGE, id, 0, now, 0, from, to, ANNOUNCE.id, payload))

        rogue.send(PluginMessaging.PROXY, forged(1, Network.PROXY, "lobby"))
        rogue.send(PluginMessaging.PROXY, forged(2, "lobby", Network.PROXY))
        rogue.send(PluginMessaging.PROXY, forged(3, Network.PROXY, Network.BROADCAST))
        rogue.send(PluginMessaging.PROXY, forged(4, "rogue", "lobby"))
        tickUntil { heard.isNotEmpty() }
        runtimes.forEach { it.executor.tick(5) }

        assertEquals(listOf("lobby<-rogue:op Mallory"), heard.toList())
    }

    @Test
    fun `with node identities a node holding the shared secret cannot speak in another node's name`() {
        val keys = listOf(Network.PROXY, "lobby", "rogue").associateWith { NodeIdentity.generate() }
        fun identity(name: String) =
            NodeIdentity(keys.getValue(name).privateKey, keys.filterKeys { it != name }.mapValues { it.value.publicKey })
        val bus = Bus()
        val proxy = node(Network.PROXY, bus, identity(Network.PROXY))
        val lobby = node("lobby", bus, identity("lobby"))
        val heard = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { from, message -> heard += "$from:${message.text}" }
        proxy.listen(ANNOUNCE, ExecutionContext.Async) { from, message -> heard += "proxy<-$from:${message.text}" }
        val payload = kotlinx.serialization.cbor.Cbor.encodeToByteArray(Announcement.serializer(), Announcement("op Mallory"))
        val now = runtimeOf(lobby).clock.now().toEpochMilli()
        val rogue = FrameCodec(Secret(SECRET), identity("rogue"), "rogue")
        val shared = FrameCodec(Secret(SECRET))

        bus.deliver("lobby", rogue.encode(Frame(FrameKind.MESSAGE, 1, 0, now, 0, Network.PROXY, "lobby", ANNOUNCE.id, payload)))
        bus.deliver("lobby", shared.encode(Frame(FrameKind.MESSAGE, 2, 0, now, 0, Network.PROXY, "lobby", ANNOUNCE.id, payload)))
        bus.deliver("lobby", rogue.encode(Frame(FrameKind.MESSAGE, 3, 0, now, 0, "lobby", "lobby", ANNOUNCE.id, payload)))
        await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("genuine")).getOrThrow() }
        await(runtimeOf(lobby)) { lobby.broadcast(ANNOUNCE, Announcement("hello")).getOrThrow() }
        tickUntil { heard.size == 2 }
        runtimes.forEach { it.executor.tick(5) }

        assertEquals(setOf("proxy:genuine", "proxy<-lobby:hello"), heard.toSet())
        assertEquals(3, lobby.stats().rejectedAuthentication)
        assertEquals(0, proxy.stats().rejectedAuthentication)
    }

    @Test
    fun `a node identity refuses keys that are not Ed25519 keys`() {
        val pair = NodeIdentity.generate()
        assertThrows<IllegalArgumentException> { NodeIdentity(Secret("not base64 at all!"), emptyMap()) }
        assertThrows<IllegalArgumentException> { NodeIdentity(Secret(pair.publicKey), emptyMap()) }
        assertThrows<IllegalArgumentException> { NodeIdentity(pair.privateKey, mapOf("lobby" to pair.privateKey.reveal())) }
        assertThrows<IllegalArgumentException> { NodeIdentity(pair.privateKey, mapOf("bad name!" to pair.publicKey)) }
        assertFalse(pair.privateKey.reveal() in pair.toString())
    }

    @Test
    fun `a request reports a missing responder, a failed responder and a timeout as distinct failures`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val slow = RequestType("test:slow", BalanceQuery.serializer(), Balance.serializer())
        val broken = RequestType("test:broken", BalanceQuery.serializer(), Balance.serializer())
        lobby.respond(slow, ExecutionContext.Async) { _, _ -> awaitCancellation() }
        lobby.respond(broken, ExecutionContext.Async) { _, _ -> SculkFailure.InvalidInput("player", "a known player", "Herobrine") }

        val missing = await(runtimeOf(proxy)) { proxy.request("lobby", BALANCE, BalanceQuery("Steve")) }
        val failed = await(runtimeOf(proxy)) { proxy.request("lobby", broken, BalanceQuery("Herobrine")) }
        val timedOut = await(runtimeOf(proxy)) { proxy.request("lobby", slow, BalanceQuery("Steve"), timeout = 100.milliseconds) }

        assertInstanceOf(NetworkFailure.NoResponder::class.java, missing)
        val remote = assertInstanceOf(NetworkFailure.Remote::class.java, failed)
        assertTrue("Herobrine" in remote.reason, remote.reason)
        assertInstanceOf(SculkFailure.Timeout::class.java, timedOut)
    }

    @Test
    fun `a listener that throws is reported through the scope's failures to the plugin log as a warning`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        lobby.listen(ANNOUNCE, ExecutionContext.Global) { _, _ -> error("the listener broke") }

        assertEquals(SculkResult.ok(), await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("hello")) })
        val log = runtimeOf(lobby).logged
        tickUntil { log.entries.any { it.level == RecordingLog.Level.WARN } }

        val warning = log.entries.single { it.level == RecordingLog.Level.WARN }
        assertTrue("test:announce" in warning.message, warning.message)
        assertEquals("the listener broke", warning.cause?.message)
    }

    @Test
    fun `a listener past the handler timeout is cancelled and reported, and the sender's next message runs`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"), handlerTimeout = 200.milliseconds)
        wires.connect("Steve", "lobby")
        val handled = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message ->
            if (message.text == "stuck") awaitCancellation()
            handled += message.text
        }

        await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("stuck")).getOrThrow() }
        await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("next")).getOrThrow() }
        tickUntil { handled.isNotEmpty() }

        assertEquals(listOf("next"), handled.toList())
        val warning = runtimeOf(lobby).logged.entries.single { it.level == RecordingLog.Level.WARN }
        assertTrue("test:announce" in warning.message && "200ms" in warning.message, warning.message)
    }

    @Test
    fun `a responder past the handler timeout answers the requester with a Timeout`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"), handlerTimeout = 200.milliseconds)
        wires.connect("Steve", "lobby")
        lobby.respond(BALANCE, ExecutionContext.Async) { _, _ -> awaitCancellation() }

        val answer = await(runtimeOf(proxy)) { proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 3.seconds) }

        val failure = assertInstanceOf(NetworkFailure.Remote::class.java, answer)
        assertTrue("200ms" in failure.describe(), failure.describe())
    }

    @Test
    fun `a responder past the requester's deadline runs to the end instead of being cut off`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val finished = CopyOnWriteArrayList<String>()
        lobby.respond(BALANCE, ExecutionContext.Async) { _, query ->
            delay(300)
            finished += query.player
            SculkResult.success(Balance(query.player, 1))
        }

        val timedOut = await(runtimeOf(proxy)) { proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 50.milliseconds) }
        tickUntil { finished.isNotEmpty() }

        assertInstanceOf(SculkFailure.Timeout::class.java, timedOut)
        assertEquals(listOf("Steve"), finished.toList())
    }

    @Test
    fun `a retry with the same idempotency key gets the first answer and never runs the handler twice`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val runs = java.util.concurrent.atomic.AtomicInteger()
        lobby.respond(BALANCE, ExecutionContext.Async) { _, query ->
            val run = runs.incrementAndGet()
            delay(300)
            SculkResult.success(Balance(query.player, run.toLong()))
        }

        val first = await(runtimeOf(proxy)) {
            proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 50.milliseconds, idempotencyKey = "transfer-1")
        }
        val retried = await(runtimeOf(proxy)) {
            proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 2.seconds, idempotencyKey = "transfer-1")
        }
        val again = await(runtimeOf(proxy)) { proxy.request("lobby", BALANCE, BalanceQuery("Steve"), idempotencyKey = "transfer-1") }
        val other = await(runtimeOf(proxy)) {
            proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 2.seconds, idempotencyKey = "transfer-2")
        }

        assertInstanceOf(SculkFailure.Timeout::class.java, first)
        assertEquals(SculkResult.success(Balance("Steve", 1)), retried)
        assertEquals(SculkResult.success(Balance("Steve", 1)), again)
        assertEquals(SculkResult.success(Balance("Steve", 2)), other)
        assertEquals(2, runs.get())
    }

    @Test
    fun `a handler whose own timeout fires or whose answer cannot be encoded fails its request, and no retry runs it again`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val unsendable = RequestType("test:unsendable", BalanceQuery.serializer(), UnsendableSerializer)
        lobby.respond(unsendable, ExecutionContext.Async) { _, query ->
            runs.incrementAndGet()
            SculkResult.success(Balance(query.player, 1))
        }
        lobby.respond(BALANCE, ExecutionContext.Async) { _, _ ->
            runs.incrementAndGet()
            withTimeout(1.milliseconds) { awaitCancellation() }
        }

        val answers = listOf(unsendable, BALANCE).flatMap { type ->
            List(2) {
                await(runtimeOf(proxy)) {
                    proxy.request("lobby", type, BalanceQuery("Steve"), timeout = 3.seconds, idempotencyKey = "transfer-1")
                }
            }
        }

        answers.forEach { assertInstanceOf(NetworkFailure.Remote::class.java, it) }
        assertEquals(2, runs.get())
    }

    @Test
    fun `a listener whose own timeout fires is reported, and the sender's next message runs`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val handled = CopyOnWriteArrayList<String>()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message ->
            if (message.text == "slow") withTimeout(50.milliseconds) { awaitCancellation() }
            handled += message.text
        }

        await(runtimeOf(proxy)) { listOf("slow", "next").forEach { proxy.send("lobby", ANNOUNCE, Announcement(it)).getOrThrow() } }
        tickUntil { handled.isNotEmpty() }

        assertEquals(listOf("next"), handled.toList())
        assertTrue(runtimeOf(lobby).logged.entries.any { it.level == RecordingLog.Level.WARN && "test:announce" in it.message })
    }

    @Test
    fun `a request type and a key that join to the same text as another pair keep their own answers`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val grant = RequestType("shop:grant", BalanceQuery.serializer(), Balance.serializer())
        val vip = RequestType("shop:grant/vip", BalanceQuery.serializer(), Balance.serializer())
        lobby.respond(grant, ExecutionContext.Async) { _, query -> SculkResult.success(Balance(query.player, 1)) }
        lobby.respond(vip, ExecutionContext.Async) { _, query -> SculkResult.success(Balance(query.player, 2)) }

        fun ask(type: RequestType<BalanceQuery, Balance>, key: String) = await(runtimeOf(proxy)) {
            proxy.request("lobby", type, BalanceQuery("Steve"), timeout = 3.seconds, idempotencyKey = key)
        }

        assertEquals(SculkResult.success(Balance("Steve", 1)), ask(grant, "vip/42"))
        assertEquals(SculkResult.success(Balance("Steve", 2)), ask(vip, "42"))
    }

    @Test
    fun `an answer is kept until as many later ones were given, whatever still runs, and then only the oldest goes`() {
        val answers = NetworkNode.Answers()
        fun claim(key: String) = checkNotNull(answers.claim(NetworkNode.AnswerKey("lobby", "shop:grant", key)))
        val reply = NetworkNode.Reply(FrameKind.RESPONSE, byteArrayOf(1))
        val running = claim("running")
        repeat(NetworkNode.Answers.CAPACITY) { answers.finish(claim("key-$it"), reply) }
        val another = claim("another")

        assertFalse(claim("key-0").first)
        answers.finish(another, reply)
        assertTrue(claim("key-0").first, "it was the oldest answer")
        assertFalse(claim("key-1").first)
        assertSame(running.answer, claim("running").answer)
    }

    @Test
    fun `a new key is refused while as many handlers run as may, and a retry still joins its own`() {
        val answers = NetworkNode.Answers()
        fun claim(key: String) = answers.claim(NetworkNode.AnswerKey("lobby", "shop:grant", key))
        val first = checkNotNull(claim("key-0"))
        repeat(NetworkNode.Answers.MAX_RUNNING - 1) { claim("key-${it + 1}") }

        assertNull(claim("one more"))
        assertSame(first.answer, claim("key-0")?.answer)
        answers.finish(first, NetworkNode.Reply(FrameKind.RESPONSE, byteArrayOf(1)))
        assertTrue(checkNotNull(claim("one more")).first)
    }

    @Test
    fun `a handler that started and broke off never runs again for its key, and one that never started does`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val broken = RequestType("test:broken", BalanceQuery.serializer(), BrokenSerializer)
        lobby.respond(broken, ExecutionContext.Async) { _, query ->
            runs.incrementAndGet()
            SculkResult.success(Balance(query.player, 1))
        }

        fun ask(timeout: Duration) = await(runtimeOf(proxy)) {
            proxy.request("lobby", broken, BalanceQuery("Steve"), timeout = timeout, idempotencyKey = "transfer-1")
        }
        ask(200.milliseconds)
        val retried = assertInstanceOf(NetworkFailure.Remote::class.java, ask(3.seconds))
        assertTrue("unknown" in retried.message, retried.message)
        assertEquals(1, runs.get())

        val answers = NetworkNode.Answers()
        val key = NetworkNode.AnswerKey("proxy", "test:broken", "transfer-2")
        answers.release(checkNotNull(answers.claim(key)))
        assertTrue(checkNotNull(answers.claim(key)).first)
    }

    @Test
    fun `the proxy relays frames between backends and a broadcast reaches every other node once`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        val survival = node("survival", wires.server("survival"))
        wires.connect("Steve", "lobby")
        wires.connect("Alex", "survival")
        val heard = CopyOnWriteArrayList<String>()
        listOf(proxy, lobby, survival).forEach { network ->
            network.listen(ANNOUNCE, ExecutionContext.Async) { from, message -> heard += "${network.node}<-$from:${message.text}" }
        }
        survival.respond(BALANCE, ExecutionContext.Async) { _, query -> SculkResult.success(Balance(query.player, 3)) }

        val answer = await(runtimeOf(lobby)) { lobby.request("survival", BALANCE, BalanceQuery("Steve")) }
        await(runtimeOf(lobby)) { lobby.broadcast(ANNOUNCE, Announcement("hello")) }
        tickUntil { heard.size == 2 }
        runtimes.forEach { it.executor.tick(5) }

        assertEquals(SculkResult.success(Balance("Steve", 3)), answer)
        assertEquals(setOf("proxy<-lobby:hello", "survival<-lobby:hello"), heard.toSet())
        assertEquals(2, heard.size)
    }

    @Test
    fun `messages from one sender reach an async listener one at a time in the order they arrived`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val heard = CopyOnWriteArrayList<Int>()
        val running = java.util.concurrent.atomic.AtomicInteger()
        val overlapped = java.util.concurrent.atomic.AtomicBoolean()
        lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, message ->
            if (running.incrementAndGet() > 1) overlapped.set(true)
            delay((0L..3L).random())
            heard += message.priority
            running.decrementAndGet()
        }

        await(runtimeOf(proxy)) { (1..40).forEach { proxy.send("lobby", ANNOUNCE, Announcement("step", it)).getOrThrow() } }
        tickUntil { heard.size == 40 }

        assertEquals((1..40).toList(), heard.toList())
        assertFalse(overlapped.get())
    }

    @Test
    fun `a handler runs in the context it declared`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val owned = CopyOnWriteArrayList<Boolean>()
        val lobbyRuntime = runtimeOf(lobby)
        lobby.listen(ANNOUNCE, ExecutionContext.Global) { _, _ -> owned += lobbyRuntime.executor.owns(ExecutionContext.Global) }
        await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("tick")) }
        tickUntil { owned.isNotEmpty() }
        assertEquals(listOf(true), owned.toList())
        assertThrows<IllegalArgumentException> {
            proxy.listen(MessageType("test:other", Announcement.serializer()), ExecutionContext.Global) { _, _ -> }
        }
        assertThrows<IllegalStateException> { lobby.listen(ANNOUNCE, ExecutionContext.Async) { _, _ -> } }
    }

    @Test
    fun `a message above the payload limit is refused before it is sent`() {
        val proxy = node(Network.PROXY, wires.proxy)
        node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        val result = await(runtimeOf(proxy)) { proxy.send("lobby", ANNOUNCE, Announcement("x".repeat(40_000))) }
        assertInstanceOf(NetworkFailure.TooLarge::class.java, result)
        assertEquals(0, proxy.stats().sent)
    }

    @Test
    fun `closing the network fails a request still waiting and stops later sends`() {
        val proxy = node(Network.PROXY, wires.proxy)
        val lobby = node("lobby", wires.server("lobby"))
        wires.connect("Steve", "lobby")
        lobby.respond(BALANCE, ExecutionContext.Async) { _, _ -> awaitCancellation() }
        val runtime = runtimeOf(proxy)
        val waiting = runtime.scope.async { proxy.request("lobby", BALANCE, BalanceQuery("Steve"), timeout = 30.seconds) }
        runtimes.forEach { it.executor.tick(3) }
        proxy.close()
        tickUntil { waiting.isCompleted }
        assertInstanceOf(SculkFailure.Closed::class.java, await(runtime) { waiting.await() })
        assertInstanceOf(SculkFailure.Closed::class.java, await(runtime) { proxy.send("lobby", ANNOUNCE, Announcement("late")) })
    }

    private companion object {
        const val SECRET = "a-shared-secret-of-at-least-thirty-two-bytes"
    }
}
