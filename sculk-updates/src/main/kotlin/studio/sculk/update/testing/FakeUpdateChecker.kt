package studio.sculk.update.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.update.UpdateChecker
import studio.sculk.update.UpdateStatus
import java.util.concurrent.atomic.AtomicInteger

/** An [UpdateChecker] that answers with [answer] and counts the checks, for tests of code that reacts to updates. */
@SculkExperimental
public class FakeUpdateChecker(
    override val current: String,
    @Volatile public var answer: SculkResult<UpdateStatus> = SculkResult.success(UpdateStatus.UpToDate(current)),
) : UpdateChecker {
    @Volatile
    override var last: UpdateStatus? = null
        private set

    @Volatile
    override var lastFailure: SculkFailure? = null
        private set

    private val count = AtomicInteger()

    /** How many times [check] ran. */
    public val checks: Int get() = count.get()

    override suspend fun check(): SculkResult<UpdateStatus> {
        count.incrementAndGet()
        val result = answer
        when (result) {
            is SculkResult.Success -> {
                last = result.value
                lastFailure = null
            }

            is SculkFailure -> lastFailure = result
        }
        return result
    }

    /** Answers that [latest] is available from [page]. */
    public fun publish(latest: String, page: String = "https://example.invalid/$latest") {
        answer = SculkResult.success(UpdateStatus.Available(current, latest, page))
    }
}
