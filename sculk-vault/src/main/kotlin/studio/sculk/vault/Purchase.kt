package studio.sculk.vault

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityRef
import studio.sculk.execution.EntityResult
import studio.sculk.execution.withAsync
import studio.sculk.execution.withEntity
import studio.sculk.failureOrNull
import studio.sculk.paper.ref
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Charges [player] [price] in [currency], the default when null, and hands over what they bought with
 * [deliver]: the order that never leaves a player paying for nothing. Call it from a coroutine in a
 * Sculk scope, on any thread.
 *
 * The price is withdrawn first, from `ExecutionContext.Async`; a refused withdrawal returns the
 * provider's failure and [deliver] never runs. [deliver] then runs on [player]'s own thread, where the
 * player and their inventory may be touched, and its value is returned. When the player is gone before
 * it can run, or it throws, the price is deposited back and the result is a [PurchaseFailure] saying
 * whether that refund went through. When the calling coroutine is cancelled before [deliver] starts,
 * the price is deposited back before the cancellation goes on; once it has started, it runs to the end
 * and nothing is refunded. A timed-out withdrawal or refund has the unknown outcome [Economy] describes.
 */
@SculkExperimental
public suspend fun <T> Economy.purchase(player: Player, price: BigDecimal, currency: String? = null, deliver: () -> T): SculkResult<T> =
    purchase(player.uniqueId, player.ref, price, currency, deliver)

/** [purchase] for [account], delivering in [holder]'s context. */
internal suspend fun <T> Economy.purchase(
    account: UUID,
    holder: EntityRef,
    price: BigDecimal,
    currency: String?,
    deliver: () -> T,
): SculkResult<T> {
    // Two steps: returning from Async to a cancelled caller throws and would lose a taken price, so the result lands in
    // NonCancellable first and the cancellation surfaces in the try below, which refunds.
    withContext(NonCancellable) { withAsync { withdraw(account, price, currency) } }.failureOrNull()?.let { return it }
    // Delivery does not suspend, so once it starts it completes or throws within one tick: never half done when refunding.
    val started = AtomicBoolean()
    val delivered = try {
        currentCoroutineContext().ensureActive()
        withEntity(holder) {
            started.set(true)
            deliver()
        }
    } catch (cancelled: CancellationException) {
        if (!started.get()) refund(account, price, currency)
        throw cancelled
    } catch (failure: Exception) {
        return PurchaseFailure("delivery failed", refund(account, price, currency), failure)
    }
    return when (delivered) {
        is EntityResult.Ran -> SculkResult.success(delivered.value)
        is EntityResult.Gone -> PurchaseFailure("${holder.description} was gone", refund(account, price, currency))
    }
}

private suspend fun Economy.refund(account: UUID, price: BigDecimal, currency: String?): SculkResult<BigDecimal?> =
    withContext(NonCancellable) { deposit(account, price, currency) }

/**
 * A purchase took the price and delivered nothing, because of [reason]. [refund] is the deposit that
 * gave the price back: a success, or the failure that left the player charged, whose balance then
 * needs checking by hand.
 */
@SculkExperimental
public class PurchaseFailure(
    public val reason: String,
    public val refund: SculkResult<BigDecimal?>,
    override val cause: Throwable? = null,
) : SculkFailure() {
    /** Whether the price went back to the player. */
    public val refunded: Boolean get() = refund is SculkResult.Success

    override val message: String
        get() = when (val failed = refund.failureOrNull()) {
            null -> "The purchase was not delivered ($reason); the price was refunded."
            else -> "The purchase was not delivered ($reason) and the refund failed: ${failed.message}"
        }
}
