package studio.sculk.npc.packets

import studio.sculk.SculkHandle
import studio.sculk.execution.EntityRef
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One repeating task per viewer, on their own thread: at most one each, and none that outlives [close]. */
internal class ViewerTicks(private val executor: () -> SculkExecutor) {
    /** One viewer's task, listed before it is scheduled: ended first, it closes the task as soon as there is one. */
    private class Session {
        private var task: SculkHandle? = null
        private var ended = false

        fun bind(scheduled: SculkHandle) {
            val late = synchronized(this) {
                task = scheduled
                ended
            }
            if (late) scheduled.close()
        }

        fun end() {
            val running = synchronized(this) {
                ended = true
                task
            }
            running?.close()
        }
    }

    private val sessions = ConcurrentHashMap<UUID, Session>()

    @Volatile private var closed = false

    fun has(viewer: UUID): Boolean = sessions.containsKey(viewer)

    /** Runs [work] every [period] ticks for [player], with the ticks since its first run, in place of what ran for them. */
    fun start(player: EntityRef, period: Int, work: (tick: Long) -> Unit) {
        val session = Session()
        sessions.put(player.id, session)?.end()
        // Asked once it is listed: whoever closes this from then on ends the session too.
        if (closed) return forget(player.id, session)
        var tick = 0L
        val repeating = object : SculkExecutor.Work {
            override fun run() {
                work(tick)
                tick += period
            }

            override fun retired() = forget(player.id, session)
        }
        val task = try {
            executor().scheduleRepeating(ExecutionContext.Entity(player), period, period, repeating)
        } catch (_: IllegalStateException) {
            return forget(player.id, session)
        }
        session.bind(task)
    }

    // Only this session: a rejoined viewer has another one under the same id.
    private fun forget(viewer: UUID, session: Session) {
        sessions.remove(viewer, session)
    }

    fun stop(viewer: UUID) {
        sessions.remove(viewer)?.end()
    }

    fun close() {
        closed = true
        sessions.keys.forEach(::stop)
    }
}
