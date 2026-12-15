package studio.sculk.packet

import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.PacketBackend
import studio.sculk.runtime.SculkRuntime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends what belongs to one world on the viewer's own thread, the only one that moves them to another:
 * checked and sent anywhere else, a packet can land in a world where its entity id or position means
 * something different. A caller who owns the viewer sends at once, any other queues for their next tick,
 * and each viewer gets everything in the order it was asked for. A failed send is logged, never thrown.
 */
internal class Deliveries(private val runtime: SculkRuntime, private val source: PacketBackend, private val executor: () -> SculkExecutor) {
    /** What waits for one viewer, for one stay on the server: whoever rejoins starts with an empty one. */
    private class Line {
        val waiting = ConcurrentLinkedQueue<() -> Unit>()

        // Apart from the queue's size: what is being sent right now still comes before a later packet.
        val unsent = AtomicInteger()
        val scheduled = AtomicBoolean()

        @Volatile var left = false
    }

    private val lines = ConcurrentHashMap<UUID, Line>()
    private val logged = ConcurrentHashMap<String, Long>()

    /** Runs [send] on [viewer]'s thread, unless they are in another world than [world] by then, or gone. */
    fun deliver(viewer: UUID, world: WorldKey, send: () -> Unit) = run(viewer) { if (source.world(viewer) == world) send() }

    /** Queues [send] behind what still waits for [viewer]'s thread; false, with nothing left waiting or the caller owning it. */
    fun follow(viewer: UUID, send: () -> Unit): Boolean {
        val line = lines[viewer] ?: return false
        if (line.unsent.get() == 0) return false
        if (source.owns(viewer)) {
            drain(line)
            return false
        }
        run(viewer, send)
        return true
    }

    /** [viewer] left the server: what still waits for them never reaches a later session. */
    fun left(viewer: UUID) {
        lines.remove(viewer)?.left = true
    }

    /** Runs [step], which talks to the backend, and logs what it throws, so no caller's cleanup stops half-way. */
    fun contained(what: String, step: () -> Unit) {
        try {
            step()
        } catch (failure: RuntimeException) {
            report(what, failure)
        } catch (failure: LinkageError) {
            report(what, failure)
        }
    }

    private fun run(viewer: UUID, send: () -> Unit) {
        if (source.owns(viewer)) {
            lines[viewer]?.let(::drain)
            contained(SEND, send)
            return
        }
        val ref = source.entity(viewer) ?: return
        val line = lines.computeIfAbsent(viewer) { Line() }
        line.unsent.incrementAndGet()
        line.waiting += send
        if (!line.scheduled.compareAndSet(false, true)) return
        try {
            executor().schedule(
                ExecutionContext.Entity(ref),
                0,
                object : SculkExecutor.Work {
                    override fun run() = drain(line)

                    // The viewer left, or the plugin is being disabled: then this is the last chance to clean up their client.
                    override fun retired() = drain(line)
                },
            )
        } catch (_: IllegalStateException) {
            // Disabling: no task runs any more, and what is left to send is the cleanup.
            drain(line)
        }
    }

    private fun drain(line: Line) {
        // Cleared first: what is queued from here on is either sent below or schedules its own turn.
        line.scheduled.set(false)
        while (true) {
            val send = line.waiting.poll() ?: return
            if (!line.left) contained(SEND, send)
            line.unsent.decrementAndGet()
        }
    }

    // An entity that cannot be sent may fail for every viewer on every move.
    private fun report(what: String, failure: Throwable) {
        val now = runtime.clock.monotonicNanos()
        val last = logged[what]
        if (last != null && now - last < LOG_EVERY_NANOS) return
        logged[what] = now
        runtime.log.warn("${source.name} could not $what; viewers may see something outdated.", failure)
    }

    internal companion object {
        const val SEND = "send a virtual entity or client block"
        const val RESTORE = "restore the real blocks of client blocks"
        private const val LOG_EVERY_NANOS = 60_000_000_000L
    }
}
