package studio.sculk.economy

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityRef
import studio.sculk.execution.EntityResult
import studio.sculk.execution.withAsync
import studio.sculk.execution.withEntity
import studio.sculk.failureOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

/**
 * Takes [price] from [account] and hands over what was bought with [deliver]: the order that never
 * leaves a player paying for nothing, and never both delivers and refunds. Call it from a coroutine in
 * a Sculk scope, on any thread.
 *
 * The price is withdrawn first, from `ExecutionContext.Async`; a refused withdrawal returns this
 * balance's failure and [deliver] never runs. [deliver] then runs in [holder]'s own context, usually the
 * buying player's, where the holder and its inventory may be touched, and its value is returned. When
 * the holder is gone before it can run, or it throws, the price is deposited back and the result is an
 * [UndeliveredPurchase] saying whether that refund went through. When the calling coroutine is cancelled
 * before [deliver] starts, including while the withdrawal runs, the price is deposited back before the
 * cancellation goes on; once [deliver] has started nothing is refunded. [deliver] does not suspend, so
 * it runs whole or not at all. The refund runs in `ExecutionContext.Async`, as the withdrawal does. A
 * caller cancelled by the time it ends has no result to say that it failed, so its failure is then suppressed
 * on the cancellation and reported to the scope's failure handler with the account and the price.
 *
 * Cancelling the caller never cuts off the withdrawal or the refund, and the withdrawal's answer is
 * kept even when the caller's own context refuses to resume it, as when the caller runs on a player who
 * left. A withdrawal that itself stops part way, because the platform refused to resume it, as a closing
 * runtime does, returns an [UnsettledPurchase] for [UnsettledPurchase.Step.CHARGE]: whether the price
 * was taken is unknown, so nothing is refunded.
 */
@SculkExperimental
public suspend fun <A : Any, T> Balance<A>.purchase(account: UUID, holder: EntityRef, price: A, deliver: () -> T): SculkResult<T> {
    // Set on the Async thread, where the withdrawal returns: a caller whose own context then refuses to resume it, as
    // when the caller runs on a player who left, still learns whether the price was taken.
    val withdrawing = AtomicBoolean()
    val withdrawn = AtomicReference<SculkResult<A?>>()
    try {
        // Two steps: returning from Async to a cancelled caller throws and would lose a taken price, so the result lands
        // in NonCancellable first and the cancellation surfaces in the try below, which refunds.
        withContext(NonCancellable) {
            withAsync {
                withdrawing.set(true)
                withdrawn.set(withdraw(account, price))
            }
        }
    } catch (stopped: CancellationException) {
        // The platform refused Async before the withdrawal began: nothing was taken.
        if (!withdrawing.get()) throw stopped
        if (withdrawn.get() == null) return UnsettledPurchase(UnsettledPurchase.Step.CHARGE, null, stopped)
    }
    withdrawn.get()?.failureOrNull()?.let { return it }
    // Delivery does not suspend, so once it starts it completes or throws within one tick: never half done when refunding.
    val started = AtomicBoolean()
    val delivered = try {
        currentCoroutineContext().ensureActive()
        withEntity(holder) {
            started.set(true)
            deliver()
        }
    } catch (cancelled: CancellationException) {
        if (!started.get()) refund(account, price).failureOrNull()?.let { cancelled.owes("$price of $account", it) }
        throw cancelled
    } catch (failure: Exception) {
        return undelivered("$price of $account", UndeliveredPurchase("delivery failed", refund(account, price), failure))
    }
    return when (delivered) {
        is EntityResult.Ran -> SculkResult.success(delivered.value)

        is EntityResult.Gone ->
            undelivered("$price of $account", UndeliveredPurchase("${holder.description} was gone", refund(account, price)))
    }
}

/** Deposits [price] back from Async, whatever becomes of the caller; a throw is its failure, since the caller is owed an answer. */
@OptIn(SculkExperimental::class)
private suspend fun <A : Any> Balance<A>.refund(account: UUID, price: A): SculkResult<A?> {
    // Set on the Async thread, as for the withdrawal: a caller that cannot be resumed afterwards still learns the outcome.
    val depositing = AtomicBoolean()
    val deposited = AtomicReference<SculkResult<A?>>()
    return try {
        withContext(NonCancellable) {
            withAsync {
                depositing.set(true)
                val outcome = try {
                    deposit(account, price)
                } catch (stopped: CancellationException) {
                    throw stopped
                } catch (failure: Exception) {
                    SculkFailure.OperationFailed("refund a purchase", failure)
                }
                deposited.set(outcome)
                outcome
            }
        }
    } catch (stopped: CancellationException) {
        val unsettled = if (depositing.get()) REFUND_UNKNOWN else REFUND_REFUSED
        deposited.get() ?: SculkFailure.OperationFailed("refund a purchase", stopped, unsettled)
    }
}

/**
 * [result], for a caller that can still read it. One cancelled while the refund ran cannot, so a refund that failed is
 * recorded as [owes] does and the cancellation goes on.
 */
@OptIn(SculkExperimental::class)
private suspend fun <A : Any> undelivered(price: String, result: UndeliveredPurchase<A>): UndeliveredPurchase<A> {
    val failed = result.refund.failureOrNull() ?: return result
    try {
        currentCoroutineContext().ensureActive()
    } catch (cancelled: CancellationException) {
        cancelled.owes(price, failed)
        throw cancelled
    }
    return result
}

/**
 * Records that [price] of a cancelled purchase did not go back. The cancellation carries [refund] for a caller that
 * looks; nobody reads a background job's, so the scope's failure handler hears of it too.
 */
private suspend fun CancellationException.owes(price: String, refund: SculkFailure) {
    addSuppressed(SculkFailureException(refund))
    val context = currentCoroutineContext()
    context[CoroutineExceptionHandler]?.handleException(context, SculkFailureException(RefundOwed(price, refund)))
}

private class RefundOwed(price: String, refund: SculkFailure) : SculkFailure() {
    override val message: String = "A purchase was cancelled and $price did not go back: ${refund.message}"
    override val hint: String? = refund.hint
    override val cause: Throwable? = refund.cause
}

/**
 * A purchase whose steps are the caller's own: [charge] takes the price and returns a receipt, such as
 * a database transaction that locks the buyer's row, spends the price with a guarded update and
 * inserts a receipt row; [deliver] hands over what was bought; [refund] undoes [charge] from its
 * receipt, such as by giving the price back and deleting that row. Every step may suspend and runs
 * in the caller's context, so a delivery that must touch a player enters their context itself.
 *
 * Nothing is paid twice, and a purchase is never both delivered and refunded:
 * - [charge] runs once, and cancelling the caller never cuts it off, so a charge that returned is never
 *   lost. A failed charge is returned as it is, and nothing else runs.
 * - [deliver] runs at most once, after a successful charge, and cancelling the caller never cuts it off.
 * - [refund] runs at most once, never cut off by cancelling the caller, and only when nothing was
 *   delivered: when [deliver] returned a failure or threw, which comes back as an [UndeliveredPurchase],
 *   or when the caller was cancelled before [deliver] started, which then goes on after the refund. A refund
 *   that fails once the caller is cancelled is suppressed on the cancellation and reported to the scope's
 *   failure handler, since no result reaches anyone.
 *
 * Shielding a step from cancellation does not make it run to its end on a Sculk dispatcher. When the
 * platform refuses to resume a step in the caller's context, as when the player whose thread it runs on
 * leaves while it is suspended, or the runtime closes, the step ends at that suspension. Whether it took
 * the price or handed over what was bought is then unknown, so nothing is refunded and the result is an
 * [UnsettledPurchase] naming the step, holding the receipt once [charge] returned one.
 *
 * So [deliver] must hand over everything or nothing: a failure it returns, or an exception it throws,
 * means it delivered nothing, and the receipt is refunded. A charge that throws is rethrown and
 * nothing is delivered. A crash between [charge] and the end of [deliver] leaves the charge in place
 * with nothing refunded; a charge that writes a receipt, or queues the reward as a pending grant, lets
 * a restart settle it, and the same records settle an [UnsettledPurchase]. A refund that fails leaves
 * the buyer charged: [UndeliveredPurchase.refunded] is false, and it needs putting right by hand.
 */
@SculkExperimental
public suspend fun <R, T> purchase(
    charge: suspend () -> SculkResult<R>,
    refund: suspend (receipt: R) -> SculkResult<*>,
    deliver: suspend (receipt: R) -> SculkResult<T>,
): SculkResult<T> {
    // Shielded so a charge that went through is never lost to a cancellation; the check below refunds it instead.
    val receipt = when (val charged = shielded(charge)) {
        is Shielded.Stopped -> return UnsettledPurchase(UnsettledPurchase.Step.CHARGE, null, charged.cause)

        is Shielded.Returned -> when (val result = charged.value) {
            is SculkFailure -> return result
            is SculkResult.Success -> result.value
        }
    }
    val owed = "the price charged for receipt $receipt"
    try {
        currentCoroutineContext().ensureActive()
    } catch (cancelled: CancellationException) {
        settle(refund, receipt).failureOrNull()?.let { cancelled.owes(owed, it) }
        throw cancelled
    }
    // A delivery cut off half way could have handed over part of what the refund then gives back, so it is shielded, and
    // one the platform still stopped is never refunded.
    val delivered = try {
        shielded { deliver(receipt) }
    } catch (failure: Exception) {
        return undelivered(owed, UndeliveredPurchase("delivery failed", settle(refund, receipt), failure))
    }
    return when (delivered) {
        is Shielded.Stopped -> UnsettledPurchase(UnsettledPurchase.Step.DELIVERY, receipt, delivered.cause)

        is Shielded.Returned -> when (val result = delivered.value) {
            is SculkResult.Success -> result

            is SculkFailure -> undelivered(
                owed,
                UndeliveredPurchase("delivery failed: ${result.message}", settle(refund, receipt), SculkFailureException(result)),
            )
        }
    }
}

/** What a shielded step did: returned [Returned.value], or was stopped part way by the platform. */
private sealed interface Shielded<out T> {
    class Returned<out T>(val value: T) : Shielded<T>

    class Stopped(val cause: CancellationException) : Shielded<Nothing>
}

/**
 * Runs [step] shielded from the caller's cancellation. Inside the shield only a Sculk dispatcher that refused to resume
 * the step cancels it (ContextDispatcher.abandon), which ends it at that suspension, part way.
 */
private suspend fun <T> shielded(step: suspend () -> T): Shielded<T> = try {
    Shielded.Returned(withContext(NonCancellable) { step() })
} catch (stopped: CancellationException) {
    Shielded.Stopped(stopped)
}

/** Runs [refund] shielded; a throw is reported as its failure, since the caller is owed an answer either way. */
private suspend fun <R> settle(refund: suspend (R) -> SculkResult<*>, receipt: R): SculkResult<Any?> = try {
    withContext(NonCancellable) { refund(receipt) }
} catch (stopped: CancellationException) {
    SculkFailure.OperationFailed("refund a purchase", stopped, REFUND_UNKNOWN)
} catch (failure: Exception) {
    SculkFailure.OperationFailed("refund a purchase", failure)
}

private const val REFUND_REFUSED = "The refund never began, because the platform takes no more work: the price is still owed."

private const val REFUND_UNKNOWN = "The refund stopped part way, so whether it went through is unknown: check the balance first."

/**
 * A [purchase] took the price and delivered nothing, because of [reason]. [refund] is the deposit, or the
 * caller's refund step, that gave the price back: a success, holding the balance afterwards when a deposit
 * reports it, or the failure that left the account charged, which then needs putting right by hand. A
 * delivery that failed with a [SculkResult] carries it as a [SculkFailureException] in [cause].
 */
@SculkExperimental
public class UndeliveredPurchase<out A : Any>(
    public val reason: String,
    public val refund: SculkResult<A?>,
    override val cause: Throwable? = null,
) : SculkFailure() {
    /** Whether the price went back to the account. */
    public val refunded: Boolean get() = refund is SculkResult.Success

    override val message: String
        get() = when (val failed = refund.failureOrNull()) {
            null -> "The purchase was not delivered ($reason); the price was refunded."
            else -> "The purchase was not delivered ($reason) and the refund failed: ${failed.message}"
        }
}

/**
 * A [purchase] whose [step] stopped part way, so whether it took the price or handed over what was
 * bought is unknown, and nothing was refunded: the platform refused to resume the step in its context,
 * as when the player whose thread it ran on left, or the runtime closed. [receipt] is what the charge
 * returned, or null when the charge itself is the step that stopped. Settle it by hand or from the
 * charge's records; refunding it blindly could pay the buyer twice.
 */
@SculkExperimental
public class UnsettledPurchase<out R>(public val step: Step, public val receipt: R?, override val cause: Throwable? = null) :
    SculkFailure() {
    /** The step of a purchase that stopped part way. */
    @SculkExperimental
    public enum class Step {
        /** Taking the price: it may or may not have been taken. */
        CHARGE,

        /** Handing over what was bought: it may or may not have been handed over. */
        DELIVERY,
    }

    override val message: String
        get() = when (step) {
            Step.CHARGE -> "The purchase stopped while it took the price, so whether it was taken is unknown; nothing was delivered."
            Step.DELIVERY -> "The purchase stopped while it delivered, so whether it was delivered is unknown; nothing was refunded."
        }

    override val hint: String
        get() = "Check the buyer's balance and inventory, or the purchase's records, before giving anything back."
}
