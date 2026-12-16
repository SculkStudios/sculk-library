package studio.sculk.execution

import kotlinx.coroutines.CopyableThreadContextElement
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlin.coroutines.CoroutineContext

/**
 * Knows which coroutines of Sculk scopes each thread is running, so a close that blocks its thread does not wait for
 * the ones that cannot end before it returns. Every launched coroutine has a copy of its own, which `withContext`
 * keeps: inside `withContext(NonCancellable)` the job in the context no longer leads to the coroutine it is part of.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
internal class RunningCoroutine : CopyableThreadContextElement<RunningCoroutine.Frame?> {
    /** One coroutine on a thread's stack; [below] is the one that was running when it was resumed there. */
    class Frame(val coroutine: RunningCoroutine, val below: Frame?)

    // The launched coroutine itself, which is the first to run with this copy.
    @Volatile
    private var job: Job? = null

    override val key: CoroutineContext.Key<*> get() = Key

    override fun updateThreadContext(context: CoroutineContext): Frame? {
        if (job == null) job = context[Job]
        val below = frames.get()
        frames.set(Frame(this, below))
        return below
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: Frame?) {
        frames.set(oldState)
    }

    override fun copyForChild(): RunningCoroutine = RunningCoroutine()

    override fun mergeForChild(overwritingElement: CoroutineContext.Element): CoroutineContext = RunningCoroutine()

    companion object Key : CoroutineContext.Key<RunningCoroutine> {
        private val frames = ThreadLocal<Frame?>()

        /** The jobs that cannot complete before the calling code returns: the coroutines on this thread's stack and every parent of theirs. */
        fun heldByThisThread(): Set<Job> = buildSet {
            var frame = frames.get()
            while (frame != null) {
                var job = frame.coroutine.job
                while (job != null && add(job)) job = job.parent
                frame = frame.below
            }
        }
    }
}
