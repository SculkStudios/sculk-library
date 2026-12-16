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

internal class ExchangeResult(
    val response: Response,
    val bytes: ByteArray? = null,
    val retry: Duration = Duration.ZERO,
)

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

    fun stored(): StoredDecision {
        val initial = store.offline(binding(selected), context())
        val other = keys.replacement
        if (other == null || selected == other || initial.result is OfflineLease.Allowed) return initial
        val alternate = store.offline(binding(other), context())
        if (alternate.result is OfflineLease.Allowed || store.state.refusedKey == other.key.fingerprint) {
            selected = other
            return alternate
        }
        return initial
    }

    suspend fun ask(boot: Boolean, deactivate: Boolean = false): ExchangeResult {
        var best: Response = Response.Unreachable("LK-20")
        var retry = Duration.ZERO
        var verdict: ExchangeResult? = null
        // One deadline for DNS, all bodies, the gap between rounds and any configured replacement.
        withTimeoutOrNull(requestLimit) {
            repeat(if (boot) 2 else 1) { round ->
                if (round > 0) {
                    if (retry >= requestLimit) return@withTimeoutOrNull
                    delay(maxOf(2500.milliseconds, retry))
                }
                for (endpoint in product.endpoints) {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val attempt = attempt(endpoint, deactivate)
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
