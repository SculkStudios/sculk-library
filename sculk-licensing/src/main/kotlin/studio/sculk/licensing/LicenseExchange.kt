package studio.sculk.licensing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.runtime.PlatformInfo
import studio.sculk.time.SculkClock
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal class ExchangeResult(val response: Response, val bytes: ByteArray? = null, val retry: Duration = Duration.ZERO)

internal class LicenseExchange(
    val product: LicenseProduct,
    val store: LeaseStore,
    val clock: SculkClock,
    val install: String,
    val keys: ResolvedKeys,
    version: String,
    private val platform: PlatformInfo?,
    private val provider: LicenseProvider,
    private val verify: (Int?, ByteArray?, VerificationContext, Binding, String) -> Response = Envelope::verify,
) {
    private val version = version.take(32).dropLastWhile(Char::isHighSurrogate)
    private val major = majorOf(version)

    @Volatile
    var selected = keys.primary
        private set

    fun context(): VerificationContext = product.context(store.state.revoked, clock.now().epochSecond)

    private fun binding(key: ResolvedKey): Binding = Binding(install, product.id, key.key.fingerprint, major)

    fun stored(): Pair<ResolvedKey, StoredDecision> {
        val initial = store.offline(binding(selected), context())
        val other = if (selected == keys.primary) keys.replacement else keys.primary
        if (other == null || initial.result is OfflineLease.Allowed) return selected to initial
        val alternate = store.offline(binding(other), context())
        if (alternate.result is OfflineLease.Allowed || store.state.refusedKey == other.key.fingerprint) {
            // A replacement may be awaiting its first answer while the download's lease covers this boot.
            if (other == keys.replacement) selected = other
            return other to alternate
        }
        return selected to initial
    }

    suspend fun ask(boot: Boolean, deactivate: Boolean = false): ExchangeResult {
        var best: Response = Response.Unreachable("LK-20")
        var retry = Duration.ZERO
        var verdict: ExchangeResult? = null
        val gap = 2500.milliseconds
        val start = clock.monotonicNanos()
        val defer = mutableSetOf<URI>()
        // Reserve time for the next endpoint and the startup retry. The outer limit also covers replacement keys.
        withTimeoutOrNull(requestLimit) {
            repeat(if (boot) 2 else 1) { round ->
                if (round > 0) delay(gap)
                val endpoints = if (round == 0) {
                    product.endpoints
                } else {
                    product.endpoints.filterNot(defer::contains).ifEmpty { product.endpoints }
                }
                val retryRound = boot && round == 0
                for ((index, endpoint) in endpoints.withIndex()) {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val elapsed = (clock.monotonicNanos() - start).nanoseconds
                        val remaining = requestLimit - elapsed - if (retryRound) gap else Duration.ZERO
                        val attempts = endpoints.size - index + if (retryRound) endpoints.size else 0
                        val budget = minOf(5.seconds, remaining / attempts)
                        val attempt = withTimeoutOrNull(budget) { attempt(endpoint, deactivate) }
                            ?: ExchangeResult(Response.Unreachable("LK-20"))
                        if (retryRound && attempt.retry > gap) defer.add(endpoint)
                        retry = maxOf(retry, attempt.retry)
                        when (val response = attempt.response) {
                            is Response.Unreachable -> if (best !is Response.Untrusted) best = response

                            is Response.Untrusted -> {
                                store.remember(response.revokedKids)
                                best = response
                            }

                            is Response.Verdict -> {
                                val refusal = response.answer.payload as? Payload.Refusal
                                val replacement = keys.replacement
                                if (!deactivate && refusal?.code == RefusalCode.KEY_REVOKED &&
                                    selected == keys.primary && replacement != null
                                ) {
                                    store.remember(response.answer.revokedKids)
                                    selected = replacement
                                    continue
                                }
                                verdict = attempt
                                return@withTimeoutOrNull
                            }
                        }
                        break
                    }
                }
            }
        }
        return verdict ?: ExchangeResult(best, retry = retry)
    }

    private suspend fun attempt(base: URI, deactivate: Boolean): ExchangeResult {
        val path = if (deactivate) "deactivate" else "lease"
        val request = LicenseRequest(
            URI.create("$base/v1/$path"),
            selected.key.normalised,
            product.id,
            version,
            install,
            newId(),
            deactivate,
            clock.now().epochSecond,
            platform,
            keys.markers,
        )
        val reply = try {
            provider.validate(request)
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            return ExchangeResult(Response.Unreachable("LK-20"))
        }
        currentCoroutineContext().ensureActive()
        val response = try {
            verify(reply.status, reply.bytes, context(), binding(selected), request.nonce)
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            Response.Untrusted("LK-30", store.state.revoked)
        }
        return ExchangeResult(response, reply.bytes, reply.retryAfter ?: Duration.ZERO)
    }
}
