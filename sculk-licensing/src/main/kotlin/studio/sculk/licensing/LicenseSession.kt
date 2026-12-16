package studio.sculk.licensing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class LicenseSession(
    private val owner: SculkScope,
    private val dispatcher: CoroutineDispatcher,
    private val exchange: LicenseExchange,
    private val console: LicenseConsole,
) {
    private val mutex = Mutex()
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val store = exchange.store
    private val product = exchange.product
    private val clock = exchange.clock
    private var stopped = false
    private var interval = 1.minutes
    private var backoff = 1.minutes
    private var near = false
    private var expired = false
    private var diskWarning = false
    private var readWarning = false
    private var loopWarning = false

    @Volatile
    private var diagnostics = Diagnostics(exchange.selected)

    @Volatile
    private var notices = emptyList<String>()

    val key: ResolvedKey get() = diagnostics.key

    fun facts(): LicenseFacts = diagnostics.facts(product.id, exchange.install, clock.now().epochSecond, exchange.downloadRefusal, notices)

    private suspend fun ask(boot: Boolean, deactivate: Boolean = false): ExchangeResult {
        if (!store.state.disclosed) {
            line(exchange.disclosure())
            store.disclosed()
        }
        return exchange.ask(boot, deactivate)
    }

    private fun source(key: ResolvedKey) {
        val label = key.origin.label
        val description = when {
            key.origin != LicenseSource.EMBEDDED -> "Using the key from $label."
            exchange.downloadRefusal != null -> "Using the saved licence while the configured key cannot be checked."
            else -> "Using $label."
        }
        if (exchange.downloadRefusal == null) line(description) else explainSwitch(description)
    }

    private fun explainSwitch(next: String) {
        val code = exchange.downloadRefusal ?: return
        line("[$code] The key in this download was refused. $next${product.help(code)}", warn = true)
    }

    private suspend fun announce(info: LeaseInfo) {
        if (info.notices.isEmpty()) return
        notices = (notices + info.notices).distinct()
        store.newNotices(info.notices).forEach { line(it) }
    }

    suspend fun boot(runtime: SculkFailure?): SculkResult<Unit> {
        val check = if (runtime == null) ask(boot = true) else ExchangeResult(Response.Unreachable("LK-20"))
        val response = check.response
        val result = if (response is Response.Verdict) {
            record(response, check.bytes, boot = true, deactivate = false)
        } else {
            offline(check, runtime)
        }
        if (result is SculkFailure) {
            if (exchange.downloadRefusal != null) explainSwitch("Tried the key from ${exchange.selected.origin.label}.")
            if (response !is Response.Verdict) console.contacts(exchange.issues)
        }
        warnDisk()
        return result
    }

    private suspend fun offline(check: ExchangeResult, runtime: SculkFailure?): SculkResult<Unit> {
        val (selected, stored) = exchange.stored()
        diagnostics = Diagnostics(selected)
        val state = store.state
        if (state.refused != null && state.refusedKey == selected.key.fingerprint) {
            val code = LicenseCode.refusal(state.refused, state.unknownRefusal)
            return LicenseFailure(code, LicenseMessages.message(LicenseCode.LK_20), state.refused)
        }
        val info = when (val result = stored.result) {
            is OfflineLease.Allowed -> LeaseInfo(checkNotNull(stored.answer), checkNotNull(stored.lease).received, selected)

            is OfflineLease.Denied -> {
                if (runtime != null && clock.now() < product.checksEnd) {
                    return LicenseBroken("This Java installation cannot verify licences. Install a supported JDK.", runtime.cause)
                }
                if (clock.now() < product.checksEnd) {
                    val code = if (state.refusedKey != null) LicenseCode.LK_05 else LicenseCode.from(result.lk)
                    return LicenseFailure(code, LicenseMessages.message(check.problem()))
                }
                null
            }
        }
        diagnostics = Diagnostics(selected, info)
        if (info != null) {
            source(selected)
            announce(info)
        }
        outage(check)
        return SculkResult.ok()
    }

    fun startRefresh() {
        owner.launch(dispatcher) {
            while (true) {
                try {
                    val snapshot = mutex.withLock {
                        if (stopped) return@launch
                        diagnostics to interval
                    }
                    if (withTimeoutOrNull(snapshot.second) { changed.receive() } != null) continue
                    mutex.withLock {
                        // A manual operation that won the lock has already scheduled the next check.
                        if (!stopped && diagnostics === snapshot.first) refresh(false)
                    }
                } catch (_: Throwable) {
                    currentCoroutineContext().ensureActive()
                    mutex.withLock {
                        if (!loopWarning) line("Licence renewal failed. Retrying in a minute.", warn = true)
                        loopWarning = true
                        interval = 1.minutes
                    }
                }
            }
        }
    }

    suspend fun manual(deactivate: Boolean): SculkResult<Unit> {
        if (owner.isClosed) return SculkFailure.Closed("Licence")
        return try {
            owner.onWorker(dispatcher) {
                mutex.withLock {
                    if (stopped) return@withLock LicenseFailure(LicenseCode.LK_40).withHelp(product)
                    refresh(deactivate).also { changed.trySend(Unit) }
                }
            }
        } catch (failure: IllegalStateException) {
            // Closing the owner can race either dispatch or await. Caller cancellation must still propagate.
            currentCoroutineContext().ensureActive()
            if (owner.isClosed) SculkFailure.Closed("Licence") else throw failure
        }
    }

    private suspend fun refresh(deactivate: Boolean): SculkResult<Unit> {
        store.resetWriteFailure()
        val check = ask(boot = false, deactivate = deactivate)
        val response = check.response
        val result = if (response is Response.Verdict) {
            record(response, check.bytes, boot = false, deactivate = deactivate)
        } else {
            outage(check)
            LicenseFailure(check.problem()).withHelp(product)
        }
        loopWarning = false
        warnDisk()
        return result
    }

    private suspend fun record(verdict: Response.Verdict, bytes: ByteArray?, boot: Boolean, deactivate: Boolean): SculkResult<Unit> {
        val answer = verdict.answer
        val selected = exchange.selected
        val skew = verdict.warnings.firstOrNull()?.let(LicenseCode::from)
        val previous = diagnostics
        val result = when (val payload = answer.payload) {
            is Payload.Lease -> {
                val received = clock.now().epochSecond
                val saved = store.accept(checkNotNull(bytes), received, answer)
                val online = LeaseInfo(answer, received, selected)
                if (boot || previous.key != selected) source(selected)
                announce(online)
                val receipt = if (saved) {
                    online
                } else {
                    previous.lease ?: exchange.stored().let { (key, disk) ->
                        disk.answer?.let { LeaseInfo(it, checkNotNull(disk.lease).received, key) }
                    }
                }
                diagnostics = Diagnostics(selected, receipt, skew = skew, unsaved = !saved || store.writeFailed || store.readFailed)
                if (previous.offline || previous.refusal != null) line("The licence has been renewed.")
                if (deactivate) LicenseFailure(LicenseCode.LK_35).withHelp(product) else SculkResult.ok()
            }

            is Payload.Refusal, Payload.Deactivated -> {
                val refusal = payload as? Payload.Refusal
                stopped = refusal == null || refusal.code == RefusalCode.INSTALL_DEACTIVATED
                val lk = if (stopped) LicenseCode.LK_40.lk else checkNotNull(refusal).lk
                val code = LicenseCode.refusal(lk, refusal?.code == RefusalCode.OTHER)
                val failure = LicenseFailure(code, lk = lk, sentence = refusal?.message?.ownerText(selected))
                store.refuse(answer, code, stopped, exchange.context(), exchange.alsoRefused)
                diagnostics = Diagnostics(selected, refusal = failure, skew = skew)
                if (!boot && previous.refusal?.message != failure.message) {
                    if (previous.key != selected) explainSwitch("Tried the key from ${selected.origin.label}.")
                    line("${failure.message} This plugin keeps running until the server restarts.${product.help(lk)}", error = true)
                    if (refusal != null) {
                        console.support(
                            lk,
                            selected,
                            exchange.install,
                            exchange.lastRequestId,
                            exchange.downloadRefusal,
                            exchange.supportCause,
                        )
                    }
                }
                when {
                    deactivate && refusal == null -> SculkResult.ok()
                    boot -> failure
                    else -> failure.withHelp(product)
                }
            }
        }
        if (skew != null && skew != previous.skew) line(LicenseMessages.message(skew) + product.help(skew.lk), warn = true)
        backoff = 1.minutes
        near = false
        expired = false
        if (!stopped) schedule(Random.nextLong(6.hours.inWholeSeconds * 4 / 5, 6.hours.inWholeSeconds * 6 / 5 + 1).seconds)
        return result
    }

    private fun outage(check: ExchangeResult) {
        val info = diagnostics.lease
        val now = clock.now().epochSecond
        if (!diagnostics.offline) {
            val detail = when {
                info != null -> info.restartAdvice(now)
                diagnostics.unsaved -> "The last renewal was not saved. Reconnect before restarting."
                diagnostics.refusal != null -> "The previous licence decision still applies at restart."
                else -> "The check period for this release has ended. Startup will continue."
            }
            if (exchange.issues.isEmpty()) {
                val code = check.problem()
                line("${LicenseMessages.message(code)} $detail${product.help(code.lk)}", warn = true)
            } else {
                console.contacts(exchange.issues, detail)
            }
        }
        if (info != null && now > info.until && !expired) {
            expired = true
            line("The saved licence has expired. This plugin keeps running. Reconnect before restarting.", error = true)
        } else if (info != null && now in (info.until - 7200)..info.until && !near) {
            near = true
            line("The saved licence expires within two hours. Restore connectivity before restarting.", warn = true)
        }
        diagnostics = diagnostics.copy(offline = true)
        schedule(maxOf(backoff, check.retry).coerceAtMost(1.hours))
        backoff = (backoff * 2).coerceAtMost(1.hours)
    }

    private fun schedule(after: Duration) {
        interval = after
        diagnostics = diagnostics.copy(next = clock.now().plusSeconds(after.inWholeSeconds))
    }

    private fun warnDisk() {
        if (store.readFailed && !readWarning) {
            readWarning = true
            line(store.readProblem, warn = true)
        }
        val problem = store.writeProblem
        if (problem != null && !diskWarning) {
            diskWarning = true
            line(problem, warn = true)
        }
    }

    private fun line(text: String, warn: Boolean = false, error: Boolean = false) = console.line(text, warn, error)

    fun close() = owner.close()
}

private fun ExchangeResult.problem(): LicenseCode = when (val reply = response) {
    is Response.Unreachable -> LicenseCode.from(reply.lk)
    is Response.Untrusted -> LicenseCode.from(reply.lk)
    is Response.Verdict -> error("A verified reply does not need an outage message.")
}
