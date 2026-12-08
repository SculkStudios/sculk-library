package studio.sculk.network.valkey

import io.lettuce.core.RedisClient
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.capability.Capability
import studio.sculk.network.Carrier
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.NetworkTransport
import studio.sculk.network.TransportInbound
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Frames over Valkey (or Redis) pub/sub. Every node subscribes to a channel of its own and to one
 * for broadcasts, so it is reachable whether or not players are online. Pub/sub keeps nothing: a
 * node that is not subscribed when a frame is published never sees it, and a send to a node that
 * nobody is subscribed as fails with [NetworkFailure.NoCarrier].
 *
 * The plugin owns [client] and shuts it down; the transport opens two connections on it, one to
 * publish and one to subscribe, and closes them with the network. Lettuce reconnects and
 * resubscribes by itself after a lost connection. Lettuce is not bundled: a Paper plugin lists
 * `io.lettuce:lettuce-core` under `libraries` in its plugin.yml so the server downloads it with
 * Netty and Reactor, which must never be shaded (LICENSING.md). Unless the plugin set its own, opening
 * gives [client] limits so an outage cannot pile up commands: at most 10 000 queued per connection,
 * commands refused while disconnected, and a ten-second command timeout. They apply to every
 * connection the client opens afterwards. A send that Valkey does not answer in ten seconds fails.
 *
 * [prefix] namespaces the channels, so several networks can share one Valkey server.
 *
 * A node name belongs to one running node: two nodes subscribed under one name would both receive,
 * and both apply, every frame sent to it. Opening fails while a node of that name is subscribed or
 * holds the name's lease, a key the open node renews every third of [leaseTime] and deletes when it
 * closes. A node that crashed leaves its lease to expire, so its replacement can open after at most
 * [leaseTime]. A node that loses its lease, such as after an outage longer than [leaseTime] during
 * which another node took the name, stops receiving and sending at once.
 */
@SculkExperimental
public class ValkeyTransport(
    private val client: RedisClient,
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

    override fun carrier(node: String): Capability<Carrier> {
        val connection = publisher ?: return Capability.Unavailable("the Valkey transport is not open")
        if (!connection.isOpen) return Capability.Unavailable("the connection to Valkey is down")
        return Capability.Native(Carrier("Valkey pub/sub"))
    }

    override suspend fun send(node: String, frame: ByteArray): SculkResult<Unit> {
        val connection = publisher ?: return NetworkFailure.NoCarrier(node, "the Valkey transport is not open")
        val receivers = try {
            connection.async().publish(channel(node), frame).awaitBounded()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return if (connection.isOpen) {
                SculkFailure.OperationFailed("publish a frame to $node on Valkey", error)
            } else {
                NetworkFailure.NoCarrier(node, "the connection to Valkey is down")
            }
        }
        // A broadcast always counts its sender, so only an addressed frame can find nobody listening.
        return if (node != Network.BROADCAST && receivers == 0L) {
            NetworkFailure.NoCarrier(node, "no node named $node is subscribed on Valkey")
        } else {
            SculkResult.ok()
        }
    }

    override suspend fun open(local: String, inbound: TransportInbound): SculkResult<SculkHandle> {
        check(publisher == null) { "This transport is already open." }
        ClientLimits.apply(client)
        var subscriber: StatefulRedisPubSubConnection<String, ByteArray>? = null
        var opened: StatefulRedisConnection<String, ByteArray>? = null
        return try {
            // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread.
            val publishing = withContext(Dispatchers.IO) { client.connect(CODEC) }.also { opened = it }
            val lease = Lease(publishing, "$prefix:lease:$local")
            nameTaken(publishing, local, lease)?.let { taken ->
                publishing.close()
                return taken
            }
            val subscribing = withContext(Dispatchers.IO) { client.connectPubSub(CODEC) }.also { subscriber = it }
            subscribing.addListener(
                object : RedisPubSubAdapter<String, ByteArray>() {
                    override fun message(channel: String, message: ByteArray) = inbound.receive(message)
                },
            )
            subscribing.async().subscribe(channel(local), channel(Network.BROADCAST)).awaitBounded()
            publisher = publishing
            val handle = SculkHandle.once {
                publisher = null
                lease.stop()
                subscribing.close()
                publishing.close()
            }
            lease.renewUntilLost { handle.close() }
            SculkResult.success(handle)
        } catch (cancelled: CancellationException) {
            subscriber?.close()
            opened?.close()
            throw cancelled
        } catch (error: Exception) {
            subscriber?.close()
            opened?.close()
            SculkFailure.OperationFailed("connect to Valkey for $local", error)
        }
    }

    /** Why [local] cannot open, or null once its lease is taken. */
    private suspend fun nameTaken(publishing: StatefulRedisConnection<String, ByteArray>, local: String, lease: Lease): SculkFailure? {
        val subscribed = publishing.async().pubsubNumsub(channel(local)).awaitBounded()[channel(local)] ?: 0L
        if (subscribed > 0 || !lease.acquire()) {
            return SculkFailure.InvalidInput(
                "Node name",
                "a name no running node uses",
                "$local, which another node holds",
                "Give every server its own node name. If the last node of that name crashed, its lease expires within $leaseTime.",
            )
        }
        return null
    }

    /** The key that says which running node holds a name; the value is a token only this node knows. */
    private inner class Lease(private val connection: StatefulRedisConnection<String, ByteArray>, private val key: String) {
        private val token = ByteArray(16).also(SecureRandom()::nextBytes)
        private val renewing = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        suspend fun acquire(): Boolean =
            connection.async().set(key, token, SetArgs.Builder.nx().px(leaseTime.inWholeMilliseconds)).awaitBounded() == "OK"

        /** Renews the lease until [stop]; when it was lost to another node, runs [lost] and stops. */
        fun renewUntilLost(lost: () -> Unit) {
            renewing.launch {
                while (true) {
                    delay(leaseTime / 3)
                    val held = try {
                        withTimeout(leaseTime / 3) { renew() }
                    } catch (cancelled: CancellationException) {
                        if (!isActive) throw cancelled
                        true
                    } catch (_: Exception) {
                        // Valkey is unreachable: nobody else can take the name either, so keep trying.
                        true
                    }
                    if (!held) return@launch lost()
                }
            }
        }

        private suspend fun renew(): Boolean =
            connection.async().eval<Long>(RENEW, ScriptOutputType.INTEGER, arrayOf(key), token, pxBytes()).awaitBounded() == 1L

        private fun pxBytes(): ByteArray = leaseTime.inWholeMilliseconds.toString().toByteArray()

        fun stop() {
            renewing.cancel()
            // Waits briefly so the name is free when close returns; an unreleased lease expires by itself.
            runCatching { connection.async().eval<Long>(RELEASE, ScriptOutputType.INTEGER, arrayOf(key), token).get(1, TimeUnit.SECONDS) }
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

        // Renews or releases the lease only while it still holds this node's token.
        private const val RENEW =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end"
        private const val RELEASE = "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end"
    }
}
