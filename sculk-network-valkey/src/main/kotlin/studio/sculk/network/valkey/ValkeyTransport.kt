@file:OptIn(SculkInternal::class)

package studio.sculk.network.valkey

import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.codec.StringCodec
import io.lettuce.core.pubsub.RedisPubSubAdapter
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.capability.Capability
import studio.sculk.network.Carrier
import studio.sculk.network.ExclusiveInbound
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.NetworkTransport
import studio.sculk.network.TransportInbound
import studio.sculk.valkey.ValkeyConnection
import java.security.SecureRandom
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Frames over Valkey (or Redis) pub/sub. Every node subscribes to a channel of its own and to one
 * for broadcasts, so it is reachable whether or not players are online. Pub/sub keeps nothing: a
 * node that is not subscribed when a frame is published never sees it, and a send to a node that
 * nobody is subscribed as fails with [NetworkFailure.NoCarrier].
 *
 * The transport opens two connections on [valkey], one to publish and one to subscribe, and closes
 * them with the network; [valkey] itself stays open for whatever else shares it. Lettuce reconnects
 * and resubscribes by itself after a lost connection. A send that Valkey does not answer within the
 * connection's command timeout fails.
 *
 * [prefix] namespaces the channels, so several networks can share one Valkey server.
 *
 * A node name belongs to one running node: two nodes subscribed under one name would both receive,
 * and both apply, every frame sent to it. Opening fails while a node of that name is subscribed or
 * holds the name's lease, a key the open node renews every third of [leaseTime] and deletes when it
 * closes. A node that crashed leaves its lease to expire, so its replacement can open after at most
 * [leaseTime]. While a node cannot prove it still holds its lease, such as after an outage longer than
 * [leaseTime], it neither sends nor takes frames in; it carries on once it renews the lease, and its
 * network closes, reporting why, when another node took the name meanwhile.
 */
@SculkExperimental
public class ValkeyTransport(
    private val valkey: ValkeyConnection,
    private val prefix: String = "sculk:net",
    override val maxFrameSize: Int = DEFAULT_MAX_FRAME,
    private val leaseTime: Duration = 30.seconds,
) : NetworkTransport {
    init {
        require(PREFIX.matches(prefix)) { "A channel prefix is letters, digits and ':', '_', '.' or '-', not '$prefix'." }
        require(maxFrameSize in 1..MAX_FRAME) { "maxFrameSize is between 1 and $MAX_FRAME bytes, not $maxFrameSize." }
        require(leaseTime >= 3.seconds && leaseTime.isFinite()) { "leaseTime is at least 3 seconds, not $leaseTime." }
    }

    override val name: String get() = "Valkey pub/sub"

    @Volatile
    private var publisher: StatefulRedisConnection<String, ByteArray>? = null

    @Volatile
    private var lease: Lease? = null

    override fun carrier(node: String): Capability<Carrier> {
        val connection = publisher ?: return Capability.Unavailable("the Valkey transport is not open")
        if (!connection.isOpen) return Capability.Unavailable("the connection to Valkey is down")
        if (lease?.isHeld != true) return Capability.Unavailable(LEASE_RAN_OUT)
        return Capability.Native(Carrier("Valkey pub/sub"))
    }

    override suspend fun send(node: String, frame: ByteArray): SculkResult<Unit> {
        val connection = publisher ?: return NetworkFailure.NoCarrier(node, "the Valkey transport is not open")
        val held = lease?.takeIf { it.isHeld } ?: return NetworkFailure.NoCarrier(node, LEASE_RAN_OUT)
        val receivers = try {
            held.publish(channel(node), frame).awaitBounded(valkey.settings.commandTimeout)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return if (connection.isOpen) {
                SculkFailure.OperationFailed("publish a frame to $node on Valkey", error)
            } else {
                NetworkFailure.NoCarrier(node, "the connection to Valkey is down")
            }
        }
        if (receivers == NOT_HELD) return NetworkFailure.NoCarrier(node, LEASE_RAN_OUT)
        // A broadcast always counts its sender, so only an addressed frame can find nobody listening.
        return if (node != Network.BROADCAST && receivers == 0L) {
            NetworkFailure.NoCarrier(node, "no node named $node is subscribed on Valkey")
        } else {
            SculkResult.ok()
        }
    }

    override suspend fun open(local: String, inbound: TransportInbound): SculkResult<SculkHandle> {
        check(publisher == null) { "This transport is already open." }
        if (valkey.isClosed) return SculkFailure.Closed("The Valkey connection")
        var subscriber: StatefulRedisPubSubConnection<String, ByteArray>? = null
        var opened: StatefulRedisConnection<String, ByteArray>? = null
        var attempted: Lease? = null

        // A name this node may have taken is given back first, so its next try does not wait for the lease to run out.
        suspend fun undo() {
            attempted?.abandon()
            subscriber?.close()
            opened?.close()
        }
        return try {
            // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread. Each connection is
            // noted inside the block: a cancelled withContext drops what its block returned.
            val publishing = withContext(Dispatchers.IO) { valkey.client.connect(CODEC).also { opened = it } }
            val lease = Lease(publishing, "$prefix:lease:$local").also { attempted = it }
            if (nameTaken(publishing, local, lease)) return nameFailure(local).also { undo() }
            val subscribing = withContext(Dispatchers.IO) { valkey.client.connectPubSub(CODEC).also { subscriber = it } }
            subscribing.addListener(
                object : RedisPubSubAdapter<String, ByteArray>() {
                    // Lettuce resubscribes by itself after an outage, by when another node may hold the name.
                    override fun message(channel: String, message: ByteArray) {
                        if (lease.isReceiving) inbound.receive(message)
                    }
                },
            )
            subscribing.async().subscribe(channel(local), channel(Network.BROADCAST)).awaitBounded(valkey.settings.commandTimeout)
            // Connecting may have outlasted the lease, so the name is confirmed again before a frame is taken in under it.
            if (!lease.renew()) return nameFailure(local).also { undo() }
            lease.receiveFrom(subscribing)
            this.lease = lease
            publisher = publishing
            val handle = SculkHandle.once {
                publisher = null
                this.lease = null
                lease.stop()
                subscribing.close()
                publishing.close()
            }
            lease.keep(subscribing) {
                handle.close()
                (inbound as? ExclusiveInbound)?.lost("another node took the name $local while Valkey was unreachable")
            }
            SculkResult.success(handle)
        } catch (cancelled: CancellationException) {
            undo()
            throw cancelled
        } catch (error: Exception) {
            undo()
            SculkFailure.OperationFailed("connect to Valkey for $local", error)
        }
    }

    /** Whether another node runs as [local]; when none does, [lease] is taken. */
    private suspend fun nameTaken(publishing: StatefulRedisConnection<String, ByteArray>, local: String, lease: Lease): Boolean {
        val subscribed = publishing.async().pubsubNumsub(channel(local)).awaitBounded(valkey.settings.commandTimeout)[channel(local)] ?: 0L
        return subscribed > 0 || !lease.acquire()
    }

    private fun nameFailure(local: String): SculkFailure = SculkFailure.InvalidInput(
        "Node name",
        "a name no running node uses",
        "$local, which another node holds",
        "Give every server its own node name. If the last node of that name crashed, its lease expires within $leaseTime.",
    )

    /** The key that says which running node holds a name; the value is a token only this node knows. */
    private inner class Lease(private val connection: StatefulRedisConnection<String, ByteArray>, private val key: String) {
        private val token = ByteArray(16).also(SecureRandom()::nextBytes)
        private val renewing = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var stopped = false

        // What Valkey is asked for, in whole milliseconds, so this node never counts on longer.
        private val millis = leaseTime.inWholeMilliseconds
        private val term = millis.milliseconds

        // Counted from before the request that was confirmed, so never past the moment Valkey lets the key expire.
        @Volatile
        private var confirmedAt: TimeMark = TimeSource.Monotonic.markNow()

        // False from a lapse until every frame published before it ended has been dropped; see receiveFrom.
        @Volatile
        private var caughtUp = false

        /** Whether no other node can hold the name: false once [leaseTime] passed without a confirmed renewal. */
        val isHeld: Boolean get() = confirmedAt.elapsedNow() < term

        /** Whether a frame that arrives now was published while this node held the name. */
        val isReceiving: Boolean get() = isHeld && caughtUp

        suspend fun acquire(): Boolean {
            val sentAt = TimeSource.Monotonic.markNow()
            val taken = connection.async().set(key, token, SetArgs.Builder.nx().px(millis))
                .awaitBounded(valkey.settings.commandTimeout) == "OK"
            if (taken) confirmedAt = sentAt
            return taken
        }

        /** Publishes [frame] only while Valkey itself still has this node as the name's holder; [NOT_HELD] otherwise. */
        fun publish(channel: String, frame: ByteArray): CompletionStage<Long> =
            connection.async().eval(PUBLISH, ScriptOutputType.INTEGER, arrayOf(key), token, channel.toByteArray(), frame)

        /**
         * Takes in what [subscribing] hears from now on. Frames published while another node held the name may still be
         * on their way here; the answer to a ping comes after all of them, and each is dropped as it arrives until then.
         */
        suspend fun receiveFrom(subscribing: StatefulRedisPubSubConnection<String, ByteArray>) {
            if (!isHeld || caughtUp) return
            subscribing.async().ping().awaitBounded(valkey.settings.commandTimeout)
            caughtUp = true
        }

        /** Keeps the lease, taking in what [subscribing] hears, until [stop]; when another node took it, runs [lost] and stops. */
        fun keep(subscribing: StatefulRedisPubSubConnection<String, ByteArray>, lost: () -> Unit) {
            renewing.launch {
                while (true) {
                    delay(if (isReceiving) leaseTime / 3 else RETRY)
                    val held = try {
                        withTimeout(leaseTime / 3) { renew().also { if (it) receiveFrom(subscribing) } }
                    } catch (cancelled: CancellationException) {
                        if (!isActive) throw cancelled
                        true
                    } catch (_: Exception) {
                        // Valkey is unreachable: keep trying, and once the lease has run out isHeld stops all traffic.
                        true
                    }
                    if (!held) return@launch lost()
                }
            }
        }

        /** Asks Valkey for another term; false when another node holds the name. */
        suspend fun renew(): Boolean {
            val sentAt = TimeSource.Monotonic.markNow()
            val term = millis.toString().toByteArray()
            // Never sent after the release: a renewal takes a free name, so it would hold it for a node that is gone.
            val answer = synchronized(this) {
                if (stopped) return true
                connection.async().eval<Long>(RENEW, ScriptOutputType.INTEGER, arrayOf(key), token, term)
            }
            val held = answer.awaitBounded(valkey.settings.commandTimeout) == 1L
            if (held) {
                // Before the new term is seen: another node may have run, and been sent frames, since the last one ended.
                if (!isHeld) caughtUp = false
                confirmedAt = sentAt
            }
            return held
        }

        /** Gives the name back, if this node has it, after a failed or cancelled open. */
        suspend fun abandon() {
            withContext(NonCancellable) { runCatching { release().awaitBounded(valkey.settings.commandTimeout) } }
        }

        private fun release() = connection.async().eval<Long>(RELEASE, ScriptOutputType.INTEGER, arrayOf(key), token)

        fun stop() {
            renewing.cancel()
            val released = synchronized(this) {
                stopped = true
                runCatching { release() }
            }
            // Waits briefly so the name is free when close returns; an unreleased lease expires by itself.
            runCatching { released.getOrThrow().get(1, TimeUnit.SECONDS) }
        }
    }

    private fun channel(node: String): String = if (node == Network.BROADCAST) "$prefix:all" else "$prefix:node:$node"

    @SculkExperimental
    public companion object {
        /** Valkey carries far larger messages; 1 MiB keeps one frame from stalling a connection. */
        public const val DEFAULT_MAX_FRAME: Int = 1024 * 1024

        private const val MAX_FRAME = 16 * 1024 * 1024 + 1024
        private val PREFIX = Regex("""[A-Za-z0-9:_.-]{1,64}""")
        private val CODEC: RedisCodec<String, ByteArray> = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)

        private const val LEASE_RAN_OUT = "this node's lease on its name ran out while Valkey was unreachable"
        private val RETRY = 1.seconds

        // Takes the lease again when it expired and nobody took the name; a name another node holds is never touched.
        private const val RENEW =
            "local holder = redis.call('get', KEYS[1]) " +
                "if holder and holder ~= ARGV[1] then return 0 end " +
                "redis.call('set', KEYS[1], ARGV[1], 'PX', ARGV[2]) return 1"

        // Checked where the frame leaves, as a frame held up on its way there may reach Valkey after the lease ran out.
        private const val PUBLISH =
            "if redis.call('get', KEYS[1]) ~= ARGV[1] then return -1 end return redis.call('publish', ARGV[2], ARGV[3])"
        private const val NOT_HELD = -1L
        private const val RELEASE = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end"
    }
}
