package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.licensing.LicenseProvider
import studio.sculk.licensing.LicenseRequest
import studio.sculk.licensing.LicenseResponse
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/** Records attempts and runs scripted providers in order before returning to [fallback]. */
@SculkExperimental
public class FakeLicenseProvider(
    private val fallback: LicenseProvider = LicenseProvider { LicenseResponse(null) },
) : LicenseProvider {
    private val pending = ConcurrentLinkedQueue<LicenseProvider>()
    private val recorded = CopyOnWriteArrayList<LicenseRequest>()

    /** A snapshot. Request bodies contain private data and must never be logged. */
    public val requests: List<LicenseRequest> get() = recorded.toList()

    /** Enqueues one provider per attempt, including retries. */
    public fun sequence(vararg answers: LicenseProvider): FakeLicenseProvider = apply { pending.addAll(answers.toList()) }

    override suspend fun validate(request: LicenseRequest): LicenseResponse {
        recorded += request
        return (pending.poll() ?: fallback).validate(request)
    }
}
