package studio.sculk.licensing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.runtime.PlatformInfo
import studio.sculk.time.SculkClock
import java.net.URI
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal class ExchangeResult(
    val response: Response,
    val bytes: ByteArray? = null,
    val retry: Duration = Duration.ZERO,
    val issue: ConnectionIssue? = null,
    val status: Int? = null,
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
    private var cause: String = "local"
    val supportCause: String get() = if (store.writeFailed) "storage" else cause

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

    suspend fun stored(): Pair<ResolvedKey, StoredDecision> {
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

    private suspend fun covered(): Boolean {
        if (clock.now() >= product.checksEnd && store.state.refused == null) return true
        return listOfNotNull(keys.primary, keys.replacement).any {
            store.offline(binding(it), context()).result is OfflineLease.Allowed
        }
    }

    private suspend fun canSwitch(refusal: Payload.Refusal, replacement: ResolvedKey, boot: Boolean): Boolean {
        if (refusal.code != RefusalCode.INSTALL_DEACTIVATED) return true
        // Never take a place back during renewal. At boot the configured key may already own this install.
        return boot && store.offline(binding(replacement), context()).answer != null
    }

    suspend fun ask(boot: Boolean, deactivate: Boolean = false): ExchangeResult {
        lastRequestId = null
        issues.clear()
        var best: Response = Response.Unreachable("LK-20")
        var retry = Duration.ZERO
        var verdict: ExchangeResult? = null
        val schedule = RequestSchedule(clock, boot)
        withTimeoutOrNull(requestLimit) {
            for (round in schedule.rounds) {
                if (round == 2 && covered()) break
                val endpoints = schedule.endpoints(product.endpoints, round)
                for ((index, endpoint) in endpoints.withIndex()) {
                    schedule.awaitTurn(endpoint, round)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val budget = schedule.budget(round, endpoints.size, index)
                        if (budget <= Duration.ZERO) break
                        val host = endpoint.authority
                        // The global deadline may cancel the attempt before there is a per-attempt result.
                        cause = "timeout"
                        issues[host] = ContactFailure(LicenseCode.LK_20, ConnectionIssue.TIMEOUT)
                        val attempt = withTimeoutOrNull(budget) { attempt(endpoint, deactivate) }
                            ?: ExchangeResult(Response.Unreachable("LK-20"), issue = ConnectionIssue.TIMEOUT)
                        schedule.record(endpoint, attempt)
                        cause = attempt.status?.takeIf { it in 100..599 }?.let { "http-$it" }
                            ?: attempt.issue?.name?.lowercase() ?: "connection"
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
                                // Disk retries can exhaust the deadline before we know whether a switch is possible.
                                verdict = attempt
                                val refusal = response.answer.payload as? Payload.Refusal
                                val replacement = keys.replacement
                                if (refusal != null) store.remember(response.answer.revokedKids)
                                if (!deactivate && refusal != null && selected == keys.primary && replacement != null &&
                                    canSwitch(refusal, replacement, boot)
                                ) {
                                    alsoRefused = selected.key.fingerprint
                                    downloadRefusal = refusal.lk
                                    selected = replacement
                                    verdict = null
                                    lastRequestId = null
                                    best = Response.Unreachable("LK-20")
                                    continue
                                }
                                if (response.answer.payload is Payload.Lease) alsoRefused = null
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
        return ExchangeResult(response, reply.bytes, reply.retryAfter ?: Duration.ZERO, reply.issue, reply.status)
    }
}

/** All endpoints and both keys share the same monotonic deadline. */
private class RequestSchedule(private val clock: SculkClock, private val boot: Boolean) {
    val rounds = if (boot) 0..2 else 0..0
    private val start = clock.monotonicNanos()
    private val second = Random.nextLong(2400, 3601).milliseconds
    private val lastPause = Random.nextLong(5600, 8401).milliseconds
    private val third = second + lastPause
    private val retryAt = mutableMapOf<URI, Duration>()
    private val dns = mutableMapOf<URI, Duration>()

    private fun elapsed() = (clock.monotonicNanos() - start).nanoseconds

    fun record(endpoint: URI, attempt: ExchangeResult) {
        if (attempt.retry > Duration.ZERO) retryAt[endpoint] = elapsed() + attempt.retry
        if (attempt.issue == ConnectionIssue.DNS) {
            // A cached failure in round two doesn't restart the negative lookup's lifetime.
            dns.getOrPut(endpoint) {
                // Sample within the remaining window. Clamping early samples to one instant would
                // send a large fraction of servers back together as the negative cache expires.
                val expiry = minOf(14000L, elapsed().inWholeMilliseconds + 10001)
                val latest = maxOf(expiry, second.inWholeMilliseconds + 8400)
                Random.nextLong(expiry, latest + 1).milliseconds
            }
        }
    }

    fun endpoints(all: List<URI>, round: Int): List<URI> {
        if (round == 0) return all
        val eligible = all.filter { (retryAt[it] ?: Duration.ZERO) < requestLimit }
        val now = elapsed()
        return eligible.sortedBy { maxOf(now, due(it, round)) }
    }

    private fun due(endpoint: URI, round: Int): Duration {
        val target = when (round) {
            0 -> Duration.ZERO
            1 -> second
            else -> dns[endpoint] ?: third
        }
        return maxOf(target, retryAt[endpoint] ?: Duration.ZERO)
    }

    suspend fun awaitTurn(endpoint: URI, round: Int) {
        val target = due(endpoint, round)
        val wait = target - elapsed()
        if (wait > Duration.ZERO) delay(wait)
        // A long Retry-After can move round two past the usual last round. Keep the pauses
        // separate unless the service supplies a new retry time in its next response.
        if (round == 1 && target > second) retryAt[endpoint] = target + lastPause
    }

    fun budget(round: Int, size: Int, index: Int): Duration {
        val spent = elapsed()
        // Divide a silent round between the remaining hosts and at least one more startup round.
        val attempts = size - index + if (boot && round == 0) size else 0
        // Slow peers in round two must leave time for a fresh lookup and its reply.
        val deadline = if (round == 1 && dns.isNotEmpty() && spent < 10.seconds) 13.seconds else requestLimit
        return minOf(5.seconds, (deadline - spent) / attempts)
    }
}
