package studio.sculk.economy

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
import kotlin.coroutines.cancellation.CancellationException

/**
 * Takes [price] from [account] and hands over what was bought with [deliver]: the order that never
 * leaves a player paying for nothing. Call it from a coroutine in a Sculk scope, on any thread.
 *
 * The price is withdrawn first, from `ExecutionContext.Async`; a refused withdrawal returns this
 * balance's failure and [deliver] never runs. [deliver] then runs in [holder]'s own context, usually the
 * buying player's, where the holder and its inventory may be touched, and its value is returned. When
 * the holder is gone before it can run, or it throws, the price is deposited back and the result is an
 * [UndeliveredPurchase] saying whether that refund went through. When the calling coroutine is cancelled
 * before [deliver] starts, including while the withdrawal runs, the price is deposited back before the
 * cancellation goes on; once it has started, it runs to the end and nothing is refunded. The withdrawal
 * and the refund are never cancelled half way.
 */
@SculkExperimental
public suspend fun <A : Any, T> Balance<A>.purchase(account: UUID, holder: EntityRef, price: A, deliver: () -> T): SculkResult<T> {
    // Two steps: returning from Async to a cancelled caller throws and would lose a taken price, so the result lands in
    // NonCancellable first and the cancellation surfaces in the try below, which refunds.
    withContext(NonCancellable) { withAsync { withdraw(account, price) } }.failureOrNull()?.let { return it }
    // Delivery does not suspend, so once it starts it completes or throws within one tick: never half done when refunding.
    val started = AtomicBoolean()
    val delivered = try {
        currentCoroutineContext().ensureActive()
        withEntity(holder) {
            started.set(true)
            deliver()
        }
    } catch (cancelled: CancellationException) {
        if (!started.get()) refund(account, price)
        throw cancelled
    } catch (failure: Exception) {
        return UndeliveredPurchase("delivery failed", refund(account, price), failure)
    }
    return when (delivered) {
        is EntityResult.Ran -> SculkResult.success(delivered.value)
        is EntityResult.Gone -> UndeliveredPurchase("${holder.description} was gone", refund(account, price))
    }
}

@OptIn(SculkExperimental::class)
private suspend fun <A : Any> Balance<A>.refund(account: UUID, price: A): SculkResult<A?> =
    withContext(NonCancellable) { deposit(account, price) }

/**
 * A purchase whose steps are the caller's own: [charge] takes the price and returns a receipt, such as
 * a database transaction that locks the buyer's row, spends the price with a guarded update and
 * inserts a receipt row; [deliver] hands over what was bought; [refund] undoes [charge] from its
 * receipt, such as by giving the price back and deleting that row. Every step may suspend and runs
 * in the caller's context, so a delivery that must touch a player enters their context itself.
 *
 * Nothing is paid twice:
 * - [charge] runs once and is never cancelled half way, so its result is never lost. A failed charge
 *   is returned as it is, and nothing else runs.
 * - [deliver] runs at most once, after a successful charge, and once started it runs to the end even
 *   if the caller is cancelled, so it is never cut off between handing over and returning.
 * - [refund] runs at most once, never cancelled, and only when nothing was delivered: when [deliver]
 *   returned a failure or threw, which comes back as an [UndeliveredPurchase], or when the caller was
 *   cancelled before [deliver] started, which then goes on after the refund.
 *
 * So [deliver] must hand over everything or nothing: a failure it returns, or an exception it throws,
 * means it delivered nothing, and the receipt is refunded. A charge that throws is rethrown and
 * nothing is delivered. A crash between [charge] and the end of [deliver] leaves the charge in place
 * with nothing refunded; a charge that writes a receipt, or queues the reward as a pending grant, lets
 * a restart settle it. A refund that fails leaves the buyer charged: [UndeliveredPurchase.refunded]
 * is false, and it needs putting right by hand.
 */
@SculkExperimental
public suspend fun <R, T> purchase(
    charge: suspend () -> SculkResult<R>,
    refund: suspend (receipt: R) -> SculkResult<*>,
    deliver: suspend (receipt: R) -> SculkResult<T>,
): SculkResult<T> {
    // Non-cancellable so a charge that went through is never lost to a cancellation; the check below refunds it instead.
    val receipt = when (val charged = withContext(NonCancellable) { charge() }) {
        is SculkFailure -> return charged
        is SculkResult.Success -> charged.value
    }
    try {
        currentCoroutineContext().ensureActive()
    } catch (cancelled: CancellationException) {
        settle(refund, receipt).failureOrNull()?.let { cancelled.addSuppressed(SculkFailureException(it)) }
        throw cancelled
    }
    // A delivery cut off half way could have handed over part of what the refund then gives back, so it is never cut off.
    val delivered = try {
        withContext(NonCancellable) { deliver(receipt) }
    } catch (failure: Exception) {
        return UndeliveredPurchase("delivery failed", settle(refund, receipt), failure)
    }
    return when (delivered) {
        is SculkResult.Success -> delivered

        is SculkFailure -> UndeliveredPurchase(
            "delivery failed: ${delivered.message}",
            settle(refund, receipt),
            SculkFailureException(delivered),
        )
    }
}

/** Runs [refund] to its end; a throw is reported as its failure, since the caller is owed an answer either way. */
private suspend fun <R> settle(refund: suspend (R) -> SculkResult<*>, receipt: R): SculkResult<Any?> = withContext(NonCancellable) {
    try {
        refund(receipt)
    } catch (failure: Exception) {
        SculkFailure.OperationFailed("refund a purchase", failure)
    }
}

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
