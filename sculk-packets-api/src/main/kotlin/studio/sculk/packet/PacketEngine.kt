package studio.sculk.packet

import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.packet.spi.PacketKeys
import studio.sculk.packet.spi.PacketSink
import studio.sculk.packet.spi.PacketVerdict
import studio.sculk.runtime.SculkRuntime
import studio.sculk.time.ClickLimiter
import studio.sculk.version.MinecraftVersion
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The backend-neutral half of [Packets]: handler ordering and containment, virtual entities and
 * client blocks. The backend only moves bytes and reports chunk sends and departures.
 */
internal class PacketEngine(
    private val runtime: SculkRuntime,
    private val scope: SculkScope,
    internal val source: PacketBackend,
    internal val requested: List<String> = emptyList(),
) : Packets,
    PacketSink {
    private val sequence = AtomicLong()
    private val handlers = ConcurrentHashMap<PacketType<*>, List<Registration>>()
    private val entityStores = CopyOnWriteArrayList<EntityStore>()
    private val blockStores = CopyOnWriteArrayList<BlockStore>()

    // Virtual entity ids come from a per-world counter from 26.2 on, so an id alone is ambiguous.
    private val entitiesById = ConcurrentHashMap<Pair<WorldKey, Int>, VirtualEntityImpl>()
    private val clickGuard = AtomicBoolean()
    private val lastUse = ConcurrentHashMap<UUID, LastUse>()
    private val clicks = ClickLimiter<Unit>(runtime.clock, ClickLimiter.Flood(FLOOD_DROPS, FLOOD_WINDOW))
    private val deliveries = Deliveries(runtime, source) { executor }

    internal val executor: SculkExecutor get() = scope.execution.executor
    internal val version: MinecraftVersion? get() = runtime.platform.minecraft

    override val backend: String get() = source.name

    override val types: Set<PacketType<*>> get() = source.types

    init {
        scope.resources.own(source.start(this))
    }

    override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> = when {
        !canSend(packet.type) -> SculkFailure.UnsupportedCapability(
            "Sending ${packet.type} packets",
            "${source.name} cannot build them on this server",
        )

        // Behind the virtual entity this packet may be about, when that still waits for the viewer's thread.
        deliveries.follow(viewer) { source.send(viewer, packet, silently) } -> SculkResult.ok()

        else -> sendThroughBackend(viewer, packet, silently)
    }

    /** Sends [packets] to [viewer] on their own thread, unless they are in another world than [world] by then. */
    internal fun deliver(viewer: UUID, world: WorldKey, vararg packets: ClientboundPacket) =
        deliveries.deliver(viewer, world) { packets.forEach { source.send(viewer, it, silently = true) } }

    /** Runs [send] for [viewer] on their own thread, unless they are in another world than [world] by then. */
    internal fun deliver(viewer: UUID, world: WorldKey, send: () -> Unit) = deliveries.deliver(viewer, world, send)

    /** Gives [viewer] back the real blocks at [positions]. */
    internal fun restore(viewer: UUID, world: WorldKey, positions: Collection<BlockPosition>) =
        deliveries.contained(Deliveries.RESTORE) { source.resendBlocks(viewer, world, positions) }

    // A backend builds packets from upstream wrappers and server classes that can reject a value or a
    // version; that is a failed send for the caller, not a crash in whatever loop is sending.
    private fun sendThroughBackend(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> {
        val sent = try {
            source.send(viewer, packet, silently)
        } catch (failure: RuntimeException) {
            return SculkFailure.OperationFailed("send a ${packet.type} packet over ${source.name}", failure)
        } catch (failure: LinkageError) {
            return SculkFailure.OperationFailed("send a ${packet.type} packet over ${source.name}", failure)
        }
        return if (sent) SculkResult.ok() else offline(viewer)
    }

    override fun canSend(type: PacketType<*>): Boolean = when {
        type.direction != PacketDirection.CLIENTBOUND -> false
        type == PacketType.TELEPORT_ENTITY -> source.teleports
        else -> source.sends(type)
    }

    override fun protocolVersion(viewer: UUID): SculkResult<Int> =
        source.protocolVersion(viewer)?.let { SculkResult.success(it) } ?: offline(viewer)

    private fun offline(viewer: UUID) = SculkFailure.InvalidInput("viewer $viewer", "an online player", "nobody online with that id")

    override fun <P : Packet> observe(type: PacketType<P>, handler: (ObservedPacket<P>) -> Unit): PacketHandle =
        register(type, Int.MAX_VALUE, guard = false, GuardFailure.PASS, Int.MAX_VALUE, about = null) { event -> handler(event) }

    override fun <P : Packet> guard(
        type: PacketType<P>,
        priority: PacketPriority,
        onFailure: GuardFailure,
        maxFailures: Int,
        handler: (GuardedPacket<P>) -> Unit,
    ): PacketHandle {
        require(maxFailures >= 1) { "A guard detaches after at least one failure, but maxFailures was $maxFailures." }
        return register(type, priority.ordinal, guard = true, onFailure, maxFailures, about = null, handler)
    }

    override fun <P : Packet> guardEntities(
        type: PacketType<P>,
        about: (viewer: UUID, entityId: Int) -> Boolean,
        priority: PacketPriority,
        onFailure: GuardFailure,
        maxFailures: Int,
        handler: (GuardedPacket<P>) -> Unit,
    ): PacketHandle {
        require(type in ENTITY_KEYED) { "$type packets do not name one entity; guard them with guard()." }
        require(maxFailures >= 1) { "A guard detaches after at least one failure, but maxFailures was $maxFailures." }
        return register(type, priority.ordinal, guard = true, onFailure, maxFailures, { viewer, key ->
            about(viewer, key.toInt())
        }, handler)
    }

    // Sculk's own guards run before every plugin guard, at rank -1, so plugins see client blocks and claimed clicks.
    internal fun <P : Packet> register(
        type: PacketType<P>,
        rank: Int,
        guard: Boolean,
        onFailure: GuardFailure,
        maxFailures: Int,
        about: ((UUID, Long) -> Boolean)?,
        handler: (GuardedPacket<P>) -> Unit,
    ): PacketHandle {
        // dispatch passes a handler only packets of the type it registered for.
        @Suppress("UNCHECKED_CAST")
        val registration = Registration(
            type,
            rank,
            sequence.incrementAndGet(),
            guard,
            onFailure,
            maxFailures,
            about,
            handler as (
                GuardedPacket<Packet>,
            ) -> Unit,
        )
        if (type !in source.types) {
            runtime.log.warn("${source.name} does not decode $type packets; a handler for them would never run, so it was not registered.")
            registration.close()
            return registration
        }
        handlers.compute(type) { _, current -> (current.orEmpty() + registration).sortedWith(ORDER) }
        scope.resources.own(registration)
        return registration
    }

    private fun unregister(registration: Registration) {
        handlers.computeIfPresent(registration.type) { _, current -> (current - registration).ifEmpty { null } }
        scope.resources.release(registration)
    }

    override fun wants(type: PacketType<*>): Boolean = handlers[type] != null

    override fun interested(type: PacketType<*>, viewer: UUID, key: Long): Boolean =
        handlers[type]?.any { it.isActive && it.about(viewer, key) } ?: false

    override fun received(viewer: UUID, packet: Packet): PacketVerdict {
        val registrations = handlers[packet.type] ?: return PacketVerdict.Keep
        val event = Event(viewer, packet)
        val key = PacketKeys.of(packet)
        for (registration in registrations) {
            if (!registration.isActive) continue
            // A backend that could not read the key first decoded the packet anyway; the guard still sees only its own.
            if (key != null && !registration.about(viewer, key)) continue
            event.writable = registration.guard
            val before = event.packet
            val wasCancelled = event.cancelled
            try {
                registration.handler(event)
                registration.succeeded()
            } catch (failure: Exception) {
                event.restore(before, if (registration.guard && registration.onFailure == GuardFailure.DROP) true else wasCancelled)
                registration.failed(viewer, failure)
            }
        }
        return when {
            event.cancelled -> PacketVerdict.Cancel
            event.packet !== packet -> PacketVerdict.Replace(event.packet)
            else -> PacketVerdict.Keep
        }
    }

    override fun chunkSent(viewer: UUID, world: WorldKey, chunkX: Int, chunkZ: Int) {
        blockStores.forEach { it.chunkSent(viewer, world, chunkX, chunkZ) }
        entityStores.forEach { it.chunkSent(viewer, world, chunkX, chunkZ) }
    }

    override fun left(viewer: UUID) {
        blockStores.forEach { it.left(viewer) }
        entityStores.forEach { it.left(viewer) }
        deliveries.left(viewer)
        lastUse.remove(viewer)
        clicks.forget(viewer)
    }

    override fun entities(scope: SculkScope): VirtualEntities {
        ensureClickGuard()
        val store = EntityStore(this, scope)
        entityStores += store
        own(scope, store)
        if (store.isClosed) forget(store, scope)
        return store
    }

    override fun blocks(scope: SculkScope): ClientBlocks {
        val store = BlockStore(this, scope)
        blockStores += store
        own(scope, store)
        if (store.isClosed) forget(store, scope)
        return store
    }

    // Owned by the caller's scope and by this one: closing either closes it, and closing is idempotent.
    private fun own(scope: SculkScope, store: SculkHandle) {
        scope.resources.own(store)
        this.scope.resources.own(store)
    }

    internal fun forget(store: EntityStore, owner: SculkScope) {
        entityStores -= store
        disown(owner, store)
    }

    internal fun forget(store: BlockStore, owner: SculkScope) {
        blockStores -= store
        disown(owner, store)
    }

    // Whichever owner closed it first, the other lets go as well: this scope outlives thousands of short ones.
    private fun disown(owner: SculkScope, store: SculkHandle) {
        owner.resources.release(store)
        scope.resources.release(store)
    }

    internal fun claim(entity: VirtualEntityImpl) {
        entitiesById[entity.world to entity.entityId] = entity
    }

    internal fun release(entity: VirtualEntityImpl) {
        entitiesById.remove(entity.world to entity.entityId, entity)
    }

    private fun ensureClickGuard() {
        if (!clickGuard.compareAndSet(false, true)) return
        register(PacketType.INTERACT_ENTITY, -1, guard = true, GuardFailure.PASS, Int.MAX_VALUE, about = null) { event ->
            val click = event.packet
            val world = source.world(event.viewer) ?: return@register
            val entity = entitiesById[world to click.entityId] ?: return@register
            val showing = entity.showing(event.viewer) ?: return@register
            // The server knows no entity by this id; handing it on would only make it log the miss.
            event.cancelled = true
            entity.clicked(event.viewer, showing, click)
        }
    }

    /**
     * Whether [use] is the second half of one vanilla right click: the client sends INTERACT_AT and
     * then INTERACT for the same entity and hand in one tick. Attacks are never merged. [showing] stands
     * for the entity, whose id another world's may share.
     */
    internal fun repeatsLastUse(viewer: UUID, showing: Any, use: InteractEntity): Boolean {
        if (use.action == InteractEntity.Action.ATTACK) return false
        val now = runtime.clock.monotonicNanos()
        val previous = lastUse.put(viewer, LastUse(showing, use.action, use.hand, now))
        return previous != null &&
            previous.showing === showing &&
            previous.hand == use.hand &&
            previous.action != use.action &&
            now - previous.nanos <= SAME_CLICK_NANOS
    }

    private class LastUse(val showing: Any, val action: InteractEntity.Action, val hand: InteractEntity.Hand?, val nanos: Long)

    /**
     * Whether [viewer] may have one more click handled, on the connection's thread before anything is
     * scheduled. A guard that cancels a packet keeps it from Paper's own packet limiter, so this is
     * the limit for clicks on virtual entities; a viewer who keeps flooding past it is kicked once.
     */
    internal fun admitsClick(viewer: UUID): Boolean = when (clicks.take(viewer, Unit, CLICK_INTERVAL, CLICK_BURST)) {
        ClickLimiter.Outcome.ADMITTED -> true

        ClickLimiter.Outcome.DROPPED -> false

        ClickLimiter.Outcome.FLOODED -> {
            runtime.log.warn("$viewer sent more than $FLOOD_DROPS virtual entity clicks over the limit and was kicked.")
            onViewer(viewer, release = {}) { source.kick(viewer, "Too many entity interactions.") }
            false
        }
    }

    /**
     * Whether [viewer] can reach an entity standing at [target] in [world]; on the viewer's own thread.
     * The entity is taken as a player-sized box, and the tolerance is the one the server allows a real click.
     */
    internal fun reaches(viewer: UUID, world: WorldKey, target: EntityPosition): Boolean {
        val reach = source.reach(viewer) ?: return false
        if (reach.world != world) return false
        val dx = max(abs(reach.eye.x - target.x) - HALF_WIDTH, 0.0)
        val dz = max(abs(reach.eye.z - target.z) - HALF_WIDTH, 0.0)
        val dy = when {
            reach.eye.y < target.y -> target.y - reach.eye.y
            reach.eye.y > target.y + HEIGHT -> reach.eye.y - target.y - HEIGHT
            else -> 0.0
        }
        return sqrt(dx * dx + dy * dy + dz * dz) <= reach.range + REACH_TOLERANCE
    }

    /** Runs [action] on [viewer]'s own entity context, if they are still online; [release] runs once whatever happens. */
    internal fun onViewer(viewer: UUID, release: () -> Unit, action: () -> Unit) {
        val ref = source.entity(viewer)
        if (ref == null) {
            release()
            return
        }
        try {
            executor.schedule(
                ExecutionContext.Entity(ref),
                0,
                object : SculkExecutor.Work {
                    override fun run() {
                        try {
                            release()
                            action()
                        } catch (failure: Exception) {
                            runtime.log.error("A virtual entity click handler failed for $viewer.", failure)
                        }
                    }

                    override fun retired() = release()
                },
            )
        } catch (closing: IllegalStateException) {
            release()
            throw closing
        }
    }

    private inner class Registration(
        val type: PacketType<*>,
        val rank: Int,
        val order: Long,
        val guard: Boolean,
        val onFailure: GuardFailure,
        private val maxFailures: Int,
        private val interest: ((UUID, Long) -> Boolean)?,
        val handler: (GuardedPacket<Packet>) -> Unit,
    ) : PacketHandle {
        /** Whether this handler wants a packet to or from [viewer] about [key]; one with no interest wants every packet. */
        fun about(viewer: UUID, key: Long): Boolean = interest?.invoke(viewer, key) ?: true

        private val active = AtomicBoolean(true)
        private val failures = AtomicInteger()

        // Failure logs, apart from the count in a row: a guard failing for every packet must not log every packet.
        private val lastLogged = AtomicLong(NEVER)
        private val unlogged = AtomicInteger()

        override val isActive: Boolean get() = active.get()

        fun succeeded() {
            if (failures.get() != 0) failures.set(0)
        }

        fun failed(viewer: UUID, failure: Exception) {
            val what = if (guard) "A $type guard" else "A $type observer"
            val count = failures.incrementAndGet()
            if (count >= maxFailures && active.get()) {
                runtime.log.error("$what failed $count times in a row and was detached; the packets pass without it.", failure)
                close()
                return
            }
            val now = runtime.clock.monotonicNanos()
            val last = lastLogged.get()
            if ((last != NEVER && now - last < LOG_EVERY_NANOS) || !lastLogged.compareAndSet(last, now)) {
                unlogged.incrementAndGet()
                return
            }
            val outcome = if (guard && onFailure == GuardFailure.DROP) "dropped" else "passed unchanged by it"
            if (last == NEVER) {
                runtime.log.warn("$what failed for $viewer; the packet was $outcome.", failure)
            } else {
                val since = unlogged.getAndSet(0)
                runtime.log.warn(
                    "$what failed for $viewer and $since more times since it was last reported; each packet was $outcome. Last: $failure",
                )
            }
        }

        override fun close() {
            if (active.compareAndSet(true, false)) unregister(this)
        }
    }

    private class Event(override val viewer: UUID, packet: Packet) : GuardedPacket<Packet> {
        var writable = false
        private var current = packet
        private var dropped = false

        override var cancelled: Boolean
            get() = dropped
            set(value) {
                check(writable || dropped == value) { "An observer reads packets; cancel them from a guard." }
                dropped = value
            }

        override var packet: Packet
            get() = current
            set(value) {
                if (value !== current) {
                    val was = current
                    check(writable) { "An observer reads packets; replace them from a guard." }
                    check(was.type.rewritable) { "A ${was.type} packet can be read and cancelled, not replaced." }
                    check(value.type == was.type) { "A ${was.type} packet can only be replaced by another, not by ${value.type}." }
                    check(was !is ChatCommand || !was.signed) { "A signed command carries signatures of its text; cancel it instead." }
                    requireSameTarget(was, value)
                }
                current = value
            }

        // Backends write a replacement's contents into the packet they decoded, whose entity and positions stay as they were.
        private fun requireSameTarget(was: Packet, value: Packet) {
            if (was is EntityMetadata && value is EntityMetadata) {
                check(value.entityId == was.entityId) {
                    "A guard changes an entity's metadata, not which entity it is for: send another packet."
                }
            }
            if (was is BlockChange && value is BlockChange) {
                check(value.position == was.position) { "A guard changes the block, not its position: send another packet." }
            }
            if (was is MultiBlockChange && value is MultiBlockChange) {
                check(value.changes.keys == was.changes.keys) {
                    "A guard changes the blocks of a multi-block change, not which positions it holds: send another packet."
                }
            }
            if (value is ChatCommand) check(!value.signed) { "A guard cannot sign a command." }
        }

        // The engine undoes a failed handler's changes; that write is not the handler's.
        fun restore(packet: Packet, cancelled: Boolean) {
            current = packet
            dropped = cancelled
        }
    }

    private companion object {
        val ORDER: Comparator<Registration> = compareBy<Registration> { it.rank }.thenBy { it.order }

        const val NEVER = Long.MIN_VALUE
        const val LOG_EVERY_NANOS = 60_000_000_000L

        val ENTITY_KEYED: Set<PacketType<*>> =
            setOf(PacketType.ENTITY_METADATA, PacketType.SPAWN_ENTITY, PacketType.TELEPORT_ENTITY, PacketType.INTERACT_ENTITY)

        // One tick: both halves of one click are sent together, and a second click comes far later.
        const val SAME_CLICK_NANOS: Long = 50_000_000

        // A burst of 20 clicks, then 20 a second; dropping more than 100 in 5 seconds is far beyond a hand on a mouse.
        const val CLICK_BURST = 20
        val CLICK_INTERVAL = 50.milliseconds
        const val FLOOD_DROPS = 100
        val FLOOD_WINDOW = 5.seconds

        // Vanilla allows a click this far beyond the interaction range, for latency (ServerGamePacketListenerImpl).
        const val REACH_TOLERANCE = 3.0
        const val HALF_WIDTH = 0.5
        const val HEIGHT = 2.0
    }
}
