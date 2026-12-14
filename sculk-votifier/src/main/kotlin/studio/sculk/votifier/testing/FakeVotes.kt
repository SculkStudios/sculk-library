package studio.sculk.votifier.testing

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import studio.sculk.votifier.Vote
import studio.sculk.votifier.Votes
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [Votes] for tests, with no Votifier plugin: [fire] delivers a vote to every handler as the plugin
 * would. Listeners run on the calling thread before [fire] returns; observers are launched in their
 * own scope in [context] and run when its executor runs them, as `FakeExecutor.tick` does. A failing
 * observer goes to its scope's failure handler. Thread-safe.
 */
@SculkExperimental
public class FakeVotes(
    override val scope: SculkScope,
    private val context: ExecutionContext = ExecutionContext.Global,
    private val clock: SculkClock = SculkClock.SYSTEM,
) : Votes {
    private class Handler(val scope: SculkScope, val listener: ((Vote) -> Unit)?, val observer: (suspend (Vote) -> Unit)?)

    private val handlers = CopyOnWriteArrayList<Handler>()
    private val delivered = CopyOnWriteArrayList<Vote>()

    /** Every vote fired so far, oldest first. */
    public val fired: List<Vote> get() = delivered.toList()

    /** How many handlers are registered and not yet closed, for leak checks. */
    public val handlerCount: Int get() = handlers.size

    override fun listen(scope: SculkScope, handler: (Vote) -> Unit): SculkHandle = register(Handler(scope, handler, null))

    override fun observe(scope: SculkScope, handler: suspend (Vote) -> Unit): SculkHandle = register(Handler(scope, null, handler))

    /**
     * Delivers [vote] to every handler and returns it. Every listener runs even when one throws; the
     * first failure is then rethrown, with the others suppressed, so the test sees it.
     */
    public fun fire(vote: Vote): Vote {
        delivered += vote
        var failure: Exception? = null
        handlers.forEach { handler ->
            val listener = handler.listener ?: return@forEach
            try {
                listener(vote)
            } catch (thrown: Exception) {
                val first = failure
                if (first == null) failure = thrown else first.addSuppressed(thrown)
            }
        }
        handlers.forEach { handler ->
            val observer = handler.observer ?: return@forEach
            handler.scope.launch(handler.scope.execution.dispatcher(context)) { observer(vote) }
        }
        failure?.let { throw it }
        return vote
    }

    /** Delivers a vote from [username] on [service], received now by the clock, and returns it. */
    public fun fire(username: String, service: String = "TestList", uniqueId: UUID? = null, address: String = "127.0.0.1"): Vote {
        val now = clock.now()
        return fire(Vote(service, username, uniqueId, address, now.toEpochMilli().toString(), now))
    }

    private fun register(handler: Handler): SculkHandle {
        handlers += handler
        return handler.scope.resources.ownedHandle { handlers -= handler }
    }
}
