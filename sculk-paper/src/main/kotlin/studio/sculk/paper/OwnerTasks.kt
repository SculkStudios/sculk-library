package studio.sculk.paper

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.runtime.SculkLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs short, non-suspending work on the thread that owns an entity, a region or the global tick, for
 * Sculk's own modules. Every hop goes through the runtime's [SculkExecutor], so it is tracked and
 * retired when the runtime closes (THREADING.md rule 7). Plugins use `withEntity` and the other
 * suspending helpers.
 *
 * One behaviour for every module:
 * - with `delayTicks = 0` the work runs here when this thread already owns the context, otherwise on
 *   the owner's next tick; a positive delay always waits.
 * - while the server is stopping it runs here, as nothing scheduled would run and every ownership
 *   check passes (THREADING.md rule 8).
 * - when the executor refuses the work, because the plugin is disabling or the runtime has closed,
 *   `refused` runs here instead and the first refusal is logged once per runtime.
 * - `settled` runs exactly once: after the work ran, once it never will (its entity left or the runtime
 *   retired it), or after `refused`.
 * - work handed over while the runtime closes is its cleanup (a menu closing, a display entity
 *   removed), so it goes to [cleanup], untracked, and still runs on the owner's next tick: tracked, the
 *   close would retire it a moment later and leave the menu open or the entity in the world.
 *
 * Work that throws on its owner's thread is logged; work run here throws to the caller.
 */
@SculkInternal
public class OwnerTasks(
    private val executor: SculkExecutor,
    private val log: SculkLog,
    private val name: String,
    private val stopping: () -> Boolean = Bukkit::isStopping,
    private val closing: () -> Boolean = { false },
    private val cleanup: Cleanup? = null,
) {
    /** Schedules cleanup work the runtime does not track; throws [IllegalStateException] when the platform refuses it. */
    @SculkInternal
    public fun interface Cleanup {
        /** Runs [work] in [context] after [delayTicks]; throws [IllegalStateException] when the platform refuses it. */
        public fun schedule(context: ExecutionContext, delayTicks: Long, work: SculkExecutor.Work)
    }

    private val warned = AtomicBoolean()

    /** Runs [action] on [entity]'s thread; see the class for the rules. */
    public fun onEntity(
        entity: Entity,
        delayTicks: Long = 0,
        refused: () -> Unit = {},
        settled: () -> Unit = {},
        action: () -> Unit,
    ): Unit = on(ExecutionContext.Entity(entity.ref), delayTicks, refused, settled, action)

    /** Runs [action] on the thread owning the chunk at [location]. */
    public fun onRegion(location: Location, delayTicks: Long = 0, refused: () -> Unit = {}, action: () -> Unit): Unit =
        on(location.regionContext(), delayTicks, refused, {}, action)

    /** Runs [action] on the global tick, where Canvas requires every scoreboard write. */
    public fun onGlobal(delayTicks: Long = 0, refused: () -> Unit = {}, action: () -> Unit): Unit =
        on(ExecutionContext.Global, delayTicks, refused, {}, action)

    /** Runs blocking [action] off every tick thread, never inline and never while stopping. */
    public fun onAsync(refused: () -> Unit = {}, action: () -> Unit): Unit = schedule(ExecutionContext.Async, 0, refused, {}, action)

    /** Runs [action] in [context]; see the class for the rules. */
    public fun on(context: ExecutionContext, delayTicks: Long, refused: () -> Unit, settled: () -> Unit, action: () -> Unit) {
        if (delayTicks <= 0 && (stopping() || executor.owns(context))) {
            try {
                action()
            } finally {
                settled()
            }
            return
        }
        schedule(context, delayTicks, refused, settled, action)
    }

    private fun schedule(context: ExecutionContext, delayTicks: Long, refused: () -> Unit, settled: () -> Unit, action: () -> Unit) {
        val once = AtomicBoolean()
        val settle = { if (once.compareAndSet(false, true)) settled() }
        try {
            val untracked = cleanup?.takeIf { closing() }
            val schedule: (SculkExecutor.Work) -> Unit = if (untracked != null) {
                { work -> untracked.schedule(context, delayTicks, work) }
            } else {
                { work -> executor.schedule(context, delayTicks, work) }
            }
            schedule(
                object : SculkExecutor.Work {
                    override fun run() {
                        try {
                            action()
                        } catch (failure: Exception) {
                            log.error("A $name task in $context failed.", failure)
                        } finally {
                            settle()
                        }
                    }

                    // Critical code on Paper: only bookkeeping runs here, never the world.
                    override fun retired() = settle()
                },
            )
        } catch (refusal: IllegalStateException) {
            if (warned.compareAndSet(false, true)) {
                log.warn("$name could not reach $context (${refusal.message}); cleaning up from the calling thread instead.")
            }
            try {
                refused()
            } finally {
                settle()
            }
        }
    }
}
