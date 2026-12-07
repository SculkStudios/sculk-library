package studio.sculk.network.valkey

import io.lettuce.core.RedisClient
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.codec.StringCodec
import io.lettuce.core.pubsub.RedisPubSubAdapter
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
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
import kotlin.coroutines.cancellation.CancellationException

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
 * Netty and Reactor, which must never be shaded (LICENSING.md).
 *
 * [prefix] namespaces the channels, so several networks can share one Valkey server.
 */
@SculkExperimental
public class ValkeyTransport(
    private val client: RedisClient,
    private val prefix: String = "sculk:net",
    override val maxFrameSize: Int = DEFAULT_MAX_FRAME,
) : NetworkTransport {
    init {
        require(PREFIX.matches(prefix)) { "A channel prefix is letters, digits and ':', '_', '.' or '-', not '$prefix'." }
        require(maxFrameSize in 1..MAX_FRAME) { "maxFrameSize is between 1 and $MAX_FRAME bytes, not $maxFrameSize." }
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
            connection.async().publish(channel(node), frame).await()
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
        var subscriber: StatefulRedisPubSubConnection<String, ByteArray>? = null
        var opened: StatefulRedisConnection<String, ByteArray>? = null
        return try {
            // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread.
            val subscribing = withContext(Dispatchers.IO) { client.connectPubSub(CODEC) }.also { subscriber = it }
            val publishing = withContext(Dispatchers.IO) { client.connect(CODEC) }.also { opened = it }
            subscribing.addListener(
                object : RedisPubSubAdapter<String, ByteArray>() {
                    override fun message(channel: String, message: ByteArray) = inbound.receive(message)
                },
            )
            subscribing.async().subscribe(channel(local), channel(Network.BROADCAST)).await()
            publisher = publishing
            SculkResult.success(
                SculkHandle.once {
                    publisher = null
                    publishing.close()
                    subscribing.close()
                },
            )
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

    private fun channel(node: String): String = if (node == Network.BROADCAST) "$prefix:all" else "$prefix:node:$node"

    @SculkExperimental
    public companion object {
        /** Valkey carries far larger messages; 1 MiB keeps one frame from stalling a connection. */
        public const val DEFAULT_MAX_FRAME: Int = 1024 * 1024

        private const val MAX_FRAME = 16 * 1024 * 1024 + 1024
        private val PREFIX = Regex("""[A-Za-z0-9:_.-]{1,64}""")
        private val CODEC: RedisCodec<String, ByteArray> = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)
    }
}
