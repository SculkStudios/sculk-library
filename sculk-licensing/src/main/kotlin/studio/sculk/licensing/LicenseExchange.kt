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

internal class ExchangeResult(
    val response: Response,
    val bytes: ByteArray? = null,
    val retry: Duration = Duration.ZERO,
    val issue: ConnectionIssue? = null,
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

    val issues = linkedMapOf<String, ContactFailure>()
    var lastRequestId: String? = null
        private set

    @Volatile
    var downloadRefusal: String? = null
        private set

    var alsoRefused: String? = null
        private set

    fun disclosure(): String {
        val hosts = product.endpoints.map { it.authority }.distinct().joinToString()
        val fields = mutableListOf(
            "licence key", "plugin ID and plugin version", "install ID", "request number", "time",
            "protocol and library versions", "platform", "Java version", "OS family",
        )
        if (platform?.minecraft != null) fields.add("server version")
        if (keys.markers?.user != null) fields.add("buyer ID")
        if (keys.markers?.nonces?.any { it != null } == true) fields.add("download codes")
        val last = fields.removeAt(fields.lastIndex)
        return "This plugin checks its licence with $hosts. It sends the ${fields.joinToString()} and $last."
    }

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
        lastRequestId = null
        issues.clear()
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
                        val host = endpoint.authority
                        // The global deadline may cancel the attempt before there is a per-attempt result.
                        issues[host] = ContactFailure(LicenseCode.LK_20, ConnectionIssue.TIMEOUT)
                        val attempt = withTimeoutOrNull(budget) { attempt(endpoint, deactivate) }
                            ?: ExchangeResult(Response.Unreachable("LK-20"), issue = ConnectionIssue.TIMEOUT)
                        if (retryRound && attempt.retry > gap) defer.add(endpoint)
                        retry = maxOf(retry, attempt.retry)
                        when (val response = attempt.response) {
                            is Response.Unreachable -> {
                                val issue = if (response.lk == "LK-21") ConnectionIssue.UNEXPECTED else attempt.issue
                                issues[host] = ContactFailure(LicenseCode.from(response.lk), issue)
                                if (best !is Response.Untrusted) best = response
                            }

                            is Response.Untrusted -> {
                                issues[host] = ContactFailure(LicenseCode.from(response.lk), ConnectionIssue.UNEXPECTED)
                                store.remember(response.revokedKids)
                                best = response
                            }

                            is Response.Verdict -> {
                                val refusal = response.answer.payload as? Payload.Refusal
                                val replacement = keys.replacement
                                if (!deactivate && refusal != null && refusal.code != RefusalCode.INSTALL_DEACTIVATED &&
                                    selected == keys.primary && replacement != null
                                ) {
                                    store.remember(response.answer.revokedKids)
                                    alsoRefused = selected.key.fingerprint
                                    downloadRefusal = refusal.lk
                                    selected = replacement
                                    lastRequestId = null
                                    best = Response.Unreachable("LK-20")
                                    continue
                                }
                                if (response.answer.payload is Payload.Lease) alsoRefused = null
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
        } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            return ExchangeResult(Response.Unreachable("LK-20"), issue = ConnectionIssue.of(failure))
        }
        currentCoroutineContext().ensureActive()
        if (reply.status != null) lastRequestId = reply.requestId
        val response = try {
            verify(reply.status, reply.bytes, context(), binding(selected), request.nonce)
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            Response.Untrusted("LK-30", store.state.revoked)
        }
        return ExchangeResult(response, reply.bytes, reply.retryAfter ?: Duration.ZERO, reply.issue)
    }
}
