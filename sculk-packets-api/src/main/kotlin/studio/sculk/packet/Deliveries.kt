package studio.sculk.packet

import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.runtime.SculkRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Sends what must reach a viewer on their own thread, the only one that moves them to another world or
 * disconnects them, in the order it was asked for. A caller who owns the viewer sends before they return; from any
 * other thread it waits for the viewer's next tick. A failed send is logged, never thrown.
 *
 * What waits for that tick stands in one line, which exists only while something waits and belongs to the
 * connection it was made for: whatever ends the wait, the last send, a quit or a task that never runs, removes it.
 */
internal class Deliveries(private val runtime: SculkRuntime, private val source: PacketBackend, private val executor: () -> SculkExecutor) {
    /**
     * One send, made only while its viewer is in [world], or wherever they are when that is null. It stands in [line],
     * or in none when the thread that asked for it owns the viewer and sends it itself.
     */
    internal class Delivery(internal val line: Line?, internal val world: WorldKey?, internal val send: () -> Unit) {
        @Volatile internal var started = false
    }

    /** What waits for one connection. Its state is read and changed only inside the atomic calls of [lines]. */
    internal class Line(internal val viewer: UUID, internal val connection: Any) {
        internal val waiting = ArrayDeque<Delivery>()
        internal var sending = false
        internal var scheduled = false
    }

    private val lines = ConcurrentHashMap<UUID, Line>()

    @Volatile private var logged: Long? = null

    @Volatile private var closed = false

    /** Sends to [viewer] with [send], in their turn and while they are in [world], or anywhere; null when they are offline. */
    fun deliver(viewer: UUID, world: WorldKey?, send: () -> Unit): Delivery? = when {
        sendsItself(viewer) -> sendItself(viewer, world, send)
        else -> source.connection(viewer)?.let { connection -> line(viewer, connection, world, send) }
    }

    // With a line there, what waits in it comes first, for its owner as well.
    private fun sendsItself(viewer: UUID): Boolean = lines[viewer] == null && source.owns(viewer)

    private fun sendItself(viewer: UUID, world: WorldKey?, send: () -> Unit): Delivery =
        Delivery(null, world, send).also { afterChange { start(viewer, it) } }

    /** Whether [delivery] still waits: it goes out after whatever its viewer is sent now. */
    fun waits(delivery: Delivery?): Boolean {
        if (delivery == null || delivery.started) return false
        val line = delivery.line ?: return true
        return lines[line.viewer] === line
    }

    /**
     * Puts [packet] behind what waits for [viewer]; false, with nothing sent, when nothing does. It waits as it is
     * now, and one about an entity or a place waits for the world the viewer is in now.
     */
    fun follow(viewer: UUID, packet: ClientboundPacket, send: (ClientboundPacket) -> Unit): Boolean {
        if (CHANGE.get() == null) {
            val line = lines[viewer] ?: return false
            if (source.owns(viewer)) drain(line)
            // Still there for an owner only when this call comes from one of its sends.
            if (lines[viewer] == null) return false
        }
        val world = if (packet.isAboutWorld) source.world(viewer) ?: return false else null
        val snapshot = packet.snapshot()
        if (sendsItself(viewer)) {
            sendItself(viewer, world) { send(snapshot) }
        } else {
            // Online here, so a stay that ends from now on takes the packet with it: it is never for the next one.
            line(viewer, source.connection(viewer) ?: return false, world) { send(snapshot) }
        }
        return true
    }

    /** [viewer] left the server, and what waits for them goes with them. */
    fun left(viewer: UUID) {
        lines.remove(viewer)
    }

    /** Sends what waits for the viewers this thread owns, as the thread disabling a plugin does, when no task will. */
    fun close() {
        closed = true
        lines.values.forEach(::flush)
    }

    /** Puts [send] in the line of [connection]; null when that stay is over. */
    private fun line(viewer: UUID, connection: Any, world: WorldKey?, send: () -> Unit): Delivery? {
        var added: Delivery? = null
        lines.compute(viewer) { _, here ->
            val line = when {
                here?.connection === connection -> here

                // Asked in here, where a quit takes the line away after it: a stay that is over gets no line.
                source.connection(viewer) === connection -> Line(viewer, connection)

                else -> return@compute here
            }
            line.also { it.waiting += Delivery(it, world, send).also { delivery -> added = delivery } }
        }
        added?.line?.let { afterChange { flush(it) } }
        return added
    }

    private fun flush(line: Line) = if (source.owns(line.viewer)) drain(line) else schedule(line)

    private fun schedule(line: Line) {
        var first = false
        lines.computeIfPresent(line.viewer) { _, here ->
            // Whoever sends from it now sends all of it.
            if (here === line && !here.scheduled && !here.sending) {
                here.scheduled = true
                first = true
            }
            here
        }
        if (!first) return
        val ref = source.entity(line.viewer) ?: return drop(line)
        try {
            executor().schedule(
                ExecutionContext.Entity(ref),
                0,
                object : SculkExecutor.Work {
                    override fun run() = drain(line)

                    override fun retired() = drop(line)
                },
            )
        } catch (_: IllegalStateException) {
            // The scope is closing: close, which comes last, sends what waits if its thread owns the viewer.
            lines.computeIfPresent(line.viewer) { _, here -> here.also { if (it === line) it.scheduled = false } }
            if (closed) drop(line)
        }
    }

    private fun drop(line: Line) {
        lines.remove(line.viewer, line)
    }

    /** On the viewer's own thread: sends all of [line]. A call from inside one of its sends leaves the rest to that one. */
    private fun drain(line: Line) {
        if (source.connection(line.viewer) !== line.connection) return drop(line)
        var mine = false
        lines.computeIfPresent(line.viewer) { _, here ->
            if (here === line && !here.sending) {
                here.sending = true
                mine = true
            }
            here
        }
        if (!mine) return
        try {
            while (true) start(line.viewer, next(line) ?: return)
        } finally {
            drop(line)
        }
    }

    // Nothing once the line was dropped, and the last one out removes it: a later send starts a line of its own.
    private fun next(line: Line): Delivery? {
        var next: Delivery? = null
        lines.computeIfPresent(line.viewer) { _, here ->
            if (here !== line) return@computeIfPresent here
            next = here.waiting.removeFirstOrNull()
            if (next == null) null else here
        }
        return next
    }

    private fun start(viewer: UUID, delivery: Delivery) {
        delivery.started = true
        try {
            if (delivery.world == null || source.world(viewer) == delivery.world) delivery.send()
        } catch (failure: RuntimeException) {
            report(failure)
        } catch (failure: LinkageError) {
            report(failure)
        }
    }

    // An entity that cannot be sent may fail for every viewer on every move.
    private fun report(failure: Throwable) {
        val now = runtime.clock.monotonicNanos()
        val last = logged
        if (last != null && now - last < LOG_EVERY_NANOS) return
        logged = now
        runtime.log.warn(
            "${source.name} could not send a virtual entity, a client block or a packet behind one; viewers may see something outdated.",
            failure,
        )
    }

    internal companion object {
        private const val LOG_EVERY_NANOS = 60_000_000_000L

        // What this thread sends once its change is over and no lock of sendingAfter is held; null outside one.
        internal val CHANGE = ThreadLocal<ArrayDeque<() -> Unit>?>()

        private fun afterChange(step: () -> Unit) {
            val after = CHANGE.get()
            if (after != null) after += step else step()
        }
    }
}

/**
 * Runs [change] holding [lock]. What [change] sends through [Packets] takes its place in each viewer's order
 * right away and goes out once the lock is released, or the outermost one when they nest: a guard that a packet
 * runs into never runs under the lock, and two threads' changes arrive in the order the lock put them.
 */
@SculkInternal
public fun <T> sendingAfter(lock: Any, change: () -> T): T {
    if (Deliveries.CHANGE.get() != null) return synchronized(lock) { change() }
    val after = ArrayDeque<() -> Unit>()
    Deliveries.CHANGE.set(after)
    try {
        return synchronized(lock) { change() }
    } finally {
        try {
            // A change made by a guard along the way adds its own sends behind these.
            while (true) (after.removeFirstOrNull() ?: break)()
        } finally {
            Deliveries.CHANGE.set(null)
        }
    }
}
