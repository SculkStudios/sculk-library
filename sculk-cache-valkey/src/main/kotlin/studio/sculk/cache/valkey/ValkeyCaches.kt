package studio.sculk.cache.valkey

import io.lettuce.core.RedisFuture
import io.lettuce.core.ScanArgs
import io.lettuce.core.SetArgs
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.pubsub.RedisPubSubAdapter
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.future.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheSettings
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import studio.sculk.valkey.ValkeyConnection
import studio.sculk.valkey.requireKeyPrefix
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Caches shared by every server connected to one Valkey (or Redis) server.
 *
 * Each server keeps its own copy of the entries it uses, so a read never waits for the network and
 * every cache keeps the contract of [Cache] exactly as [Cache.open] does. What one server stores
 * reaches the others: a loaded or [Cache.put] value is written to Valkey and published, and every
 * other server holding the cache takes it in, so the others need not load it again; an
 * invalidation is published the same way and drops the entry everywhere. A server that starts
 * later fills its copy from what Valkey holds, in the background. Remembered absences stay on the
 * server that found them.
 *
 * These caches are eventually consistent and never the source of truth: two servers can hold
 * different values for one key for as long as publication takes, or until expiry when a message is
 * lost. Never keep a balance, an item's owner or anything else that must not be spent twice only
 * here; keep it in the database and change it there with a guarded update.
 *
 * Publication is asynchronous and not ordered across servers: a value written on one server and
 * invalidated on another at the same moment may survive on a third until it expires. Values in
 * Valkey expire after [CacheSettings.expireAfterWrite] (or [CacheSettings.expireAfterAccess] when
 * only that is set) by Valkey's own clock; [CacheSettings.maximumSize] bounds each server's copy,
 * and Valkey's `maxmemory` policy bounds the shared one.
 *
 * Lettuce is not bundled: a Paper plugin lists `io.lettuce:lettuce-core` under `libraries` in its
 * plugin.yml (LICENSING.md). These caches open two connections on a [ValkeyConnection], whose
 * settings bound queued commands and command time, and close them when [close] is called or the
 * scope they were opened in ends; the [ValkeyConnection] stays open for whatever else shares it.
 * While the connection is down, writes and invalidations stay local and are not sent.
 */
@SculkExperimental
public class ValkeyCaches private constructor(
    private val scope: SculkScope,
    private val valkey: ValkeyConnection,
    private val commands: StatefulRedisConnection<ByteArray, ByteArray>,
    private val events: StatefulRedisPubSubConnection<ByteArray, ByteArray>,
    private val prefix: String,
    private val signing: CacheSigning,
    private val clock: SculkClock,
    private val onFailure: FailureReporter,
) : SculkHandle {
    private val origin: ByteArray = uuidBytes(UUID.randomUUID())
    private val caches = ConcurrentHashMap<String, ValkeyCache<*, *>>()
    private val channel = "$prefix:events".toByteArray()

    /**
     * The cache named [name] on every server, with [keys] and [values] encoded by CBOR. Every server
     * sharing it uses the same name, settings and types. One cache per name: a second throws
     * [IllegalStateException] until the first one closes or its [scope] ends. [clock] times entries as
     * [Cache.open] does and stamps what is shared, so servers sharing a cache keep their clocks in
     * step; loads follow [Cache.open], [loadContext] and [onFailure] for a failed refresh included.
     */
    public fun <K : Any, V : Any> cache(
        name: String,
        settings: CacheSettings,
        keys: KSerializer<K>,
        values: KSerializer<V>,
        scope: SculkScope = this.scope,
        clock: SculkClock = SculkClock.SYSTEM,
        loadContext: CoroutineContext? = null,
        onFailure: FailureReporter = scope.failures,
    ): Cache<K, V> = cache(name, settings, ValkeyCodec.cbor(keys), ValkeyCodec.cbor(values), scope, clock, loadContext, onFailure)

    /** As the other overload, with codecs of the plugin's choosing. */
    public fun <K : Any, V : Any> cache(
        name: String,
        settings: CacheSettings,
        keys: ValkeyCodec<K>,
        values: ValkeyCodec<V>,
        scope: SculkScope = this.scope,
        clock: SculkClock = SculkClock.SYSTEM,
        loadContext: CoroutineContext? = null,
        onFailure: FailureReporter = scope.failures,
    ): Cache<K, V> {
        require(NAME.matches(name)) { "A cache name is 1 to 64 letters, digits, '_', '.' or '-', not '$name'." }
        val shared = Shared(name, settings, keys, values, clock)
        val cache = ValkeyCache(scope, settings, clock, loadContext, onFailure, shared) { caches.remove(name, it) }
        check(caches.putIfAbsent(name, cache) == null) { "A cache named $name is already open." }
        requireNotNull(scope.coroutineContext[Job]) { "A cache needs a scope with a Job to own its loads." }
            .invokeOnCompletion { caches.remove(name, cache) }
        cache.bootstrap()
        return cache
    }

    override fun close() {
        caches.clear()
        events.close()
        commands.close()
    }

    /** What one cache shares through Valkey: its keys under `prefix:name:` and its events on the shared channel. */
    internal inner class Shared<K : Any, V : Any>(
        private val name: String,
        private val settings: CacheSettings,
        val keys: ValkeyCodec<K>,
        val values: ValkeyCodec<V>,
        private val clock: SculkClock,
    ) {
        private val keyPrefix = "$prefix:$name:".toByteArray()
        private val nameBytes = name.toByteArray()

        fun nowMillis(): Long = clock.now().toEpochMilli()

        fun ttlMillis(): Long? = (settings.expireAfterWrite ?: settings.expireAfterAccess)?.inWholeMilliseconds

        /** Stores [value] and tells the other servers. Called inside the cache's per-key lock: it only queues commands. */
        fun written(key: K, value: V, writtenAt: Long) {
            if (!commands.isOpen) return
            val keyBytes = keys.encode(key)
            val stored = seal(keyBytes, ByteBuffer.allocate(8).putLong(writtenAt).array() + values.encode(value))
            val ttl = ttlMillis()
            val set = if (ttl == null) {
                commands.async().set(keyPrefix + keyBytes, stored)
            } else {
                commands.async().set(keyPrefix + keyBytes, stored, SetArgs.Builder.px(ttl))
            }
            report(set)
            publish(WRITE, keyBytes, stored)
        }

        fun invalidated(key: K) {
            if (!commands.isOpen) return
            val keyBytes = keys.encode(key)
            report(commands.async().unlink(keyPrefix + keyBytes))
            publish(INVALIDATE, keyBytes, ByteArray(0))
        }

        /** Tells the other servers at once, then deletes what Valkey holds in the background. */
        fun invalidatedAll(cacheScope: CoroutineScope) {
            publish(INVALIDATE_ALL, ByteArray(0), ByteArray(0))
            background(cacheScope) {
                scan { batch ->
                    commands.async().unlink(*batch.toTypedArray()).awaitBounded(valkey.settings.commandTimeout)
                    true
                }
                // A copy opened after the first event can still read keys pending deletion. Keep its live writes.
                caches[name]?.discardSeeds()
                publish(DISCARD_SEEDS, ByteArray(0), ByteArray(0))
            }
        }

        fun invalidatedIf(cacheScope: CoroutineScope, predicate: (K) -> Boolean) {
            background(cacheScope) {
                scan { batch ->
                    batch.forEach { stored ->
                        val keyBytes = stored.copyOfRange(keyPrefix.size, stored.size)
                        val key = decodeOrNull { keys.decode(keyBytes) } ?: return@forEach
                        if (predicate(key)) {
                            report(commands.async().unlink(stored))
                            publish(INVALIDATE, keyBytes, ByteArray(0))
                        }
                    }
                    true
                }
            }
        }

        fun bootstrap(cacheScope: CoroutineScope, store: ReplicaStore<K, V>) {
            background(cacheScope) {
                try {
                    entries(store)
                } finally {
                    store.seeded()
                }
            }
        }

        fun decodeKey(bytes: ByteArray): K? = decodeOrNull { keys.decode(bytes) }

        private suspend fun entries(store: ReplicaStore<K, V>) {
            scan(store::seeding) { batch ->
                val found = commands.async().mget(*batch.toTypedArray()).awaitBounded(valkey.settings.commandTimeout)
                found.forEach { pair ->
                    if (!pair.hasValue()) return@forEach
                    val keyBytes = pair.key.copyOfRange(keyPrefix.size, pair.key.size)
                    val key = decodeOrNull { keys.decode(keyBytes) } ?: return@forEach
                    val entry = decodeEntry(keyBytes, pair.value) ?: return@forEach
                    if (!store.seed(key, entry.first, entry.second)) return@scan false
                }
                true
            }
        }

        /** [entry] followed by its signature over this cache's name and [key], when the caches are signed. */
        private fun seal(key: ByteArray, entry: ByteArray): ByteArray =
            signing.signer?.let { entry + it.sign(nameBytes, key, entry) } ?: entry

        /**
         * The value and write time of [stored], held under [key], or null when it is malformed or not
         * signed for this cache and key: a value moved from another key or cache fails too.
         */
        fun decodeEntry(key: ByteArray, stored: ByteArray): Pair<V, Long>? {
            val signer = signing.signer
            val entry = if (signer == null) {
                stored
            } else {
                if (stored.size < CacheSigner.SIZE) return unsigned()
                val body = stored.copyOfRange(0, stored.size - CacheSigner.SIZE)
                if (!signer.verifies(stored.copyOfRange(body.size, stored.size), nameBytes, key, body)) return unsigned()
                body
            }
            if (entry.size < 8) return null
            val writtenAt = ByteBuffer.wrap(entry, 0, 8).long
            val value = decodeOrNull { values.decode(entry.copyOfRange(8, entry.size)) } ?: return null
            return value to writtenAt
        }

        private fun unsigned(): Nothing? {
            fail(SecurityException("A value in Valkey for cache $name is not signed with the cache secret and was ignored."))
            return null
        }

        /** Hands this cache's keys in Valkey to [each], a batch at a time, until it returns false. */
        private suspend fun scan(keepGoing: () -> Boolean = { true }, each: suspend (List<ByteArray>) -> Boolean) {
            if (!keepGoing()) return
            val match = ScanArgs.Builder.matches(keyPrefix + "*".toByteArray()).limit(SCAN_BATCH)
            var cursor = commands.async().scan(match).awaitBounded(valkey.settings.commandTimeout)
            while (true) {
                if (cursor.keys.isNotEmpty() && !each(cursor.keys)) return
                if (cursor.isFinished || !keepGoing()) return
                cursor = commands.async().scan(cursor, match).awaitBounded(valkey.settings.commandTimeout)
            }
        }

        private fun publish(kind: Byte, key: ByteArray, payload: ByteArray) {
            if (!commands.isOpen) return
            val message = CacheEvent(origin, kind, clock.now().toEpochMilli(), name, key, payload).encode(signing.signer)
            report(commands.async().publish(channel, message))
        }
    }

    private fun background(cacheScope: CoroutineScope, block: suspend () -> Unit) {
        if (cacheScope.coroutineContext[Job]?.isActive == false) return
        cacheScope.launch(Dispatchers.Default) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                fail(error)
            }
        }
    }

    private fun fail(error: Throwable) {
        val operation = if (error is SecurityException) "accept a cache change from Valkey" else "share a cache change through Valkey"
        onFailure.report(SculkFailure.OperationFailed(operation, error))
    }

    private fun report(future: RedisFuture<*>) {
        future.whenComplete { _, error -> if (error != null) fail(error) }
    }

    /** A message on the events channel: who sent it, what happened, to which cache and key. */
    private fun received(message: ByteArray) {
        try {
            val event = CacheEvent.decode(message, signing.signer)
            if (event == null) {
                val why = if (signing.isSigned) "malformed or not signed with the cache secret" else "malformed"
                fail(SecurityException("A cache event that was $why was dropped."))
                return
            }
            if (event.sender.contentEquals(origin)) return
            // A captured event replayed later would bring back a value or an invalidation long gone.
            if (abs(clock.now().toEpochMilli() - event.sentAt) > MAX_EVENT_AGE.inWholeMilliseconds) {
                fail(
                    SecurityException(
                        "A cache event older than $MAX_EVENT_AGE, or from the future, was dropped; keep server clocks in step.",
                    ),
                )
                return
            }
            caches[event.cache]?.applyRemote(event.kind, event.key, event.payload)
        } catch (error: RuntimeException) {
            fail(error)
        }
    }

    private fun subscribe() {
        events.addListener(
            object : RedisPubSubAdapter<ByteArray, ByteArray>() {
                override fun message(channel: ByteArray, message: ByteArray) = received(message)
            },
        )
    }

    private fun <T> decodeOrNull(block: () -> T): T? = try {
        block()
    } catch (error: RuntimeException) {
        fail(error)
        null
    }

    @SculkExperimental
    public companion object {
        internal const val WRITE: Byte = 1
        internal const val INVALIDATE: Byte = 2
        internal const val INVALIDATE_ALL: Byte = 3
        internal const val DISCARD_SEEDS: Byte = 4
        private const val SCAN_BATCH = 200L

        /** How far an event's send time may be from this server's clock: transit plus clock skew between servers. */
        public val MAX_EVENT_AGE: Duration = 60.seconds
        private val NAME = Regex("""[A-Za-z0-9_.-]{1,64}""")

        /**
         * Opens two connections on [valkey] and subscribes to cache events under [prefix]. The
         * connections are owned by [scope]: they close with it at the latest, or earlier with
         * [close]. [scope] is also the default scope of each cache. Fails with [SculkFailure.Closed] when [valkey] is closed. Throws
         * [IllegalStateException] when [scope] is already closed.
         * [signing] authenticates every event and stored value ([CacheSigning.of] with a secret every
         * server shares); there is no default, so going unsigned is a visible choice. [clock] stamps
         * events, and one more than [MAX_EVENT_AGE] away from it on arrival is dropped.
         * [onFailure] hears about Valkey commands that failed in the background, such as a write
         * that did not reach Valkey, and dropped events or values that were unsigned or stale, each as
         * [SculkFailure.OperationFailed]; the caches keep working locally meanwhile. It defaults to
         * the scope's [SculkScope.failures], runs on a Lettuce thread and must not block.
         */
        public suspend fun open(
            scope: SculkScope,
            valkey: ValkeyConnection,
            signing: CacheSigning,
            prefix: String = "sculk:cache",
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<ValkeyCaches> {
            requireKeyPrefix(prefix)
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; caches opened in it would never close." }
            if (valkey.isClosed) return SculkFailure.Closed("The Valkey connection")
            var commands: StatefulRedisConnection<ByteArray, ByteArray>? = null
            var events: StatefulRedisPubSubConnection<ByteArray, ByteArray>? = null
            return try {
                // Lettuce connects synchronously; Dispatchers.IO keeps that off the caller's thread. Each connection is
                // noted inside the block: a cancelled withContext drops what its block returned.
                val writing = withContext(Dispatchers.IO) {
                    valkey.client.connect(ByteArrayCodec.INSTANCE).also { commands = it }
                }
                val listening = withContext(Dispatchers.IO) {
                    valkey.client.connectPubSub(ByteArrayCodec.INSTANCE).also { events = it }
                }
                val caches = ValkeyCaches(scope, valkey, writing, listening, prefix, signing, clock, onFailure)
                caches.subscribe()
                listening.async().subscribe(caches.channel).awaitBounded(valkey.settings.commandTimeout)
                scope.resources.own(caches)
                SculkResult.success(caches)
            } catch (cancelled: CancellationException) {
                events?.close()
                commands?.close()
                throw cancelled
            } catch (error: Exception) {
                events?.close()
                commands?.close()
                SculkFailure.OperationFailed("connect to Valkey for shared caches", error)
            }
        }

        /** [open] for Java: runs in [scope] and completes the future with the caches or why they could not open. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            valkey: ValkeyConnection,
            signing: CacheSigning,
            prefix: String = "sculk:cache",
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): CompletableFuture<SculkResult<ValkeyCaches>> = scope.future { open(scope, valkey, signing, prefix, clock, onFailure) }

        private fun uuidBytes(id: UUID): ByteArray =
            ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()
    }
}
