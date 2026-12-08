package studio.sculk.task

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.concurrent.atomic.AtomicReference

/**
 * What a player answered when asked something: a prompt, a sign, a dialog or a confirmation. Every ask
 * ends in exactly one of these, also when the player leaves or what asked shuts down.
 */
@SculkExperimental
public sealed interface Answer<out T> {
    /** The player answered [value]. */
    @SculkExperimental
    public data class Given<out T>(public val value: T) : Answer<T>

    /** The ask ended without an answer, for [reason]. */
    @SculkExperimental
    public data class Cancelled(public val reason: Reason) : Answer<Nothing>

    /** Why an ask ended without an answer. */
    @SculkExperimental
    public enum class Reason {
        /** The player closed what asked, or the plugin closed it. */
        CLOSED,

        /** Something else was shown to the player in its place. */
        REPLACED,

        /** The player left the server. */
        LEFT,

        /** What asked shut down with its plugin. */
        SHUT_DOWN,

        /** This server cannot show it; the module's guide names what to check first. */
        UNSUPPORTED,

        /** The player did not answer in the time the ask allowed. */
        TIMED_OUT,
    }
}

/** The answer given, or null when the ask was cancelled. */
@SculkExperimental
public fun <T> Answer<T>.getOrNull(): T? = (this as? Answer.Given)?.value

/**
 * An ask that settles exactly once, whichever of an answer and a cancellation comes first, from any
 * thread; every later attempt is refused. The one primitive behind prompts, signs and dialogs.
 */
@SculkInternal
@OptIn(SculkExperimental::class)
public class AnswerOnce<T> {
    private val outcome = AtomicReference<Answer<T>?>()
    private val done = CompletableDeferred<Answer<T>>()

    /** How it settled, or null while it is open. */
    public val settled: Answer<T>? get() = outcome.get()

    /** True once an answer or a cancellation is recorded; it never turns false again. */
    public val isSettled: Boolean get() = outcome.get() != null

    /** Settles with [answer]; true only for the one call that settled it. */
    public fun settle(answer: Answer<T>): Boolean {
        if (!outcome.compareAndSet(null, answer)) return false
        done.complete(answer)
        return true
    }

    /** Settles with [value] as the answer; true only when this call settled it. */
    public fun answer(value: T): Boolean = settle(Answer.Given(value))

    /** Settles as cancelled for [reason]; true only when this call settled it. */
    public fun cancel(reason: Answer.Reason): Boolean = settle(Answer.Cancelled(reason))

    /**
     * Suspends until settled and returns how. Cancelling the caller settles it as [Answer.Reason.CLOSED]
     * and, when that settled it, runs [dismiss] to take the question away from the player; the
     * cancellation then propagates.
     */
    public suspend fun await(dismiss: () -> Unit = {}): Answer<T> = try {
        done.await()
    } catch (cancelled: CancellationException) {
        if (cancel(Answer.Reason.CLOSED)) dismiss()
        throw cancelled
    }
}
