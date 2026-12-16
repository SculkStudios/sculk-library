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
internal class RunningCoroutine(private val tree: CloseTree) : CopyableThreadContextElement<RunningCoroutine.Frame?> {
    /** One coroutine on a thread's stack; [below] is the one that was running when it was resumed there. */
    class Frame(val coroutine: RunningCoroutine, val current: Job?, val below: Frame?)

    // The launched coroutine itself, which is the first to run with this copy.
    @Volatile
    private var job: Job? = null

    override val key: CoroutineContext.Key<*> get() = Key

    override fun updateThreadContext(context: CoroutineContext): Frame? {
        if (job == null) job = context[Job]
        val below = frames.get()
        frames.set(Frame(this, context[Job], below))
        return below
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: Frame?) {
        if (oldState == null) frames.remove() else frames.set(oldState)
    }

    override fun copyForChild(): RunningCoroutine = RunningCoroutine(tree)

    override fun mergeForChild(overwritingElement: CoroutineContext.Element): CoroutineContext = RunningCoroutine(tree)

    companion object Key : CoroutineContext.Key<RunningCoroutine> {
        private val frames = ThreadLocal<Frame?>()

        fun belongsTo(tree: CloseTree): Boolean {
            var frame = frames.get()
            while (frame != null) {
                if (frame.coroutine.tree === tree) return true
                frame = frame.below
            }
            return false
        }

        /** The jobs that cannot complete before the calling code returns: the coroutines on this thread's stack and every parent of theirs. */
        fun heldByThisThread(): Set<Job> = buildSet {
            fun include(start: Job?) {
                var job = start
                while (job != null && add(job)) job = job.parent
            }
            var frame = frames.get()
            while (frame != null) {
                include(frame.current)
                include(frame.coroutine.job)
                frame = frame.below
            }
        }
    }
}
