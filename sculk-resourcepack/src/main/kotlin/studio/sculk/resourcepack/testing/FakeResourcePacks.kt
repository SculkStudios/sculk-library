package studio.sculk.resourcepack.testing

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.resourcepack.Attempt
import studio.sculk.resourcepack.HostedPack
import studio.sculk.resourcepack.JoinPack
import studio.sculk.resourcepack.PackAttempt
import studio.sculk.resourcepack.PackDelivery
import studio.sculk.resourcepack.PackDescriptor
import studio.sculk.resourcepack.PackHost
import studio.sculk.resourcepack.PackStack
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.ResourcePacks
import studio.sculk.resourcepack.Sha1
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A [ResourcePacks] for tests of code that offers packs and waits for them, without a server or a
 * client. [connect] stands for a player connecting: they are offered [joinPacks]. The test answers
 * for the client with [FakePackStack.answer], which runs the same state machine as the real one, so
 * out-of-order answers are ignored exactly as they are on a server.
 *
 * It has no players and no connection, so it does not hold, kick or render prompts: check
 * [JoinPack.policy] against the states your test drives, and test holding and kicking on a server,
 * as `integration-tests/resourcepacks` does. Thread-safe.
 */
@SculkExperimental
public class FakeResourcePacks(
    override val joinPacks: List<JoinPack> = emptyList(),
    override val delivery: PackDelivery = PackDelivery.CONFIGURATION,
) : ResourcePacks {
    private val stacks = ConcurrentHashMap<UUID, FakePackStack>()

    override fun stack(playerId: UUID): FakePackStack? = stacks[playerId]

    /** A player connecting: a new stack, offered every join pack. Connecting twice throws [IllegalStateException]. */
    public fun connect(playerId: UUID): FakePackStack {
        val stack = FakePackStack(playerId)
        check(stacks.putIfAbsent(playerId, stack) == null) { "Player $playerId is already connected." }
        joinPacks.forEach { stack.offer(it.pack) }
        return stack
    }

    /** The player leaving: every attempt not yet terminal ends [PackState.DISCONNECTED] and the stack goes. */
    public fun disconnect(playerId: UUID) {
        stacks.remove(playerId)?.disconnect()
    }
}

/** A [PackStack] whose client is the test. */
@SculkExperimental
public class FakePackStack internal constructor(override val playerId: UUID) : PackStack {
    private val latest = LinkedHashMap<UUID, Attempt>()

    @Volatile private var gone = false

    /** Every pack id the client was told to drop, in order. */
    public val removed: List<UUID> get() = synchronized(latest) { removals.toList() }
    private val removals = ArrayList<UUID>()

    override val attempts: List<PackAttempt> get() = synchronized(latest) { latest.values.toList() }

    override fun attempt(id: UUID): PackAttempt? = synchronized(latest) { latest[id] }

    override fun offer(pack: PackDescriptor): PackAttempt {
        val attempt = Attempt(pack)
        if (gone) {
            attempt.advance(PackState.DISCONNECTED)
            return attempt
        }
        val previous = synchronized(latest) { latest.put(pack.id, attempt) }
        previous?.advance(PackState.DISCARDED)
        return attempt
    }

    override fun remove(id: UUID): Boolean {
        val attempt = synchronized(latest) { latest[id]?.also { removals += id } } ?: return false
        attempt.advance(PackState.REMOVED)
        return true
    }

    /**
     * Answers for the client: each of [states] in turn for pack [id], as a client's status packets.
     * Returns whether the last one was applied. Answering a pack never offered throws [IllegalArgumentException].
     */
    public fun answer(id: UUID, vararg states: PackState): Boolean {
        val attempt = requireNotNull(synchronized(latest) { latest[id] }) { "Pack $id was never offered to $playerId." }
        return states.map { attempt.advance(it) }.lastOrNull() ?: false
    }

    internal fun disconnect() {
        gone = true
        synchronized(latest) { latest.values.toList() }.forEach { it.advance(PackState.DISCONNECTED) }
    }

    override fun toString(): String = "FakePackStack($playerId, ${attempts.size} packs)"
}

/**
 * A [PackHost] that keeps packs in memory and serves them from [baseUrl], which nothing listens on:
 * for tests of code that publishes packs and offers what comes back. [served] returns the bytes a
 * client would download. Thread-safe.
 */
@SculkExperimental
public class FakePackHost(public val baseUrl: URI = URI.create("http://packs.test")) : PackHost {
    private val packs = ConcurrentHashMap<String, Pair<HostedPack, ByteArray>>()

    override val name: String get() = "Fake"

    override suspend fun publish(packName: String, bytes: ByteArray): SculkResult<HostedPack> {
        HostedPack.requireName(packName)
        val sha1 = Sha1.of(bytes)
        val hosted = HostedPack(packName, URI.create("$baseUrl/packs/$sha1.zip"), sha1, bytes.size.toLong())
        packs[packName] = hosted to bytes.copyOf()
        return SculkResult.success(hosted)
    }

    /** The pack published as [packName], or null. */
    public fun published(packName: String): HostedPack? = packs[packName]?.first

    /** The bytes a client downloading [url] gets, or null when no published pack is there. */
    public fun served(url: URI): ByteArray? = packs.values.firstOrNull { it.first.url == url }?.second?.copyOf()
}
