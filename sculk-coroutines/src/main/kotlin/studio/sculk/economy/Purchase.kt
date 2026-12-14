package studio.sculk.economy

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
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
 * A [purchase] took the price and delivered nothing, because of [reason]. [refund] is the deposit that
 * gave the price back: a success holding the balance afterwards when reported, or the failure that left
 * the account charged, which then needs putting right by hand.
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
