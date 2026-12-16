package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.RuntimeSnapshot
import studio.sculk.diagnostics.ScopeSnapshot
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.SculkRuntime
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The scope close audit for tests: closes this runtime as a disabling plugin would, which retires its
 * pending tasks, advances [unwindTicks] ticks and waits briefly for cancelled coroutines to unwind. It then
 * fails with everything that outlived the scope: an open scope, a coroutine still running, a task that was
 * still pending and a thread violation the development checker recorded.
 *
 * ```kotlin
 * val runtime = FakeRuntime().also { it.start() }
 * MyFeature(runtime).start()
 * runtime.assertClean()
 * ```
 */
@SculkExperimental
public fun FakeRuntime.assertClean(unwindTicks: Int = DEFAULT_UNWIND_TICKS) {
    close()
    unwind(unwindTicks)
    val live = inspect()
    val problems = buildList {
        live.scopes.all().filterNot(ScopeSnapshot::closed).forEach { add("scope ${it.name} is still open") }
        live.scopes.all().filter { it.coroutines > 0 }.forEach { add("${it.coroutines} coroutines of ${it.name} are still running") }
        strays.forEach { add("a task is still pending: ${it.snapshot()}") }
        live.violations.forEach { add("thread violation: $it") }
    }
    if (problems.isNotEmpty()) throw AssertionError(problems.joinToString("\n", "$name leaked after closing:\n"))
}

/**
 * Remembers what [this] runtime holds now, so a test can check that a feature leaves nothing behind
 * once it ends: a player session, a menu, a minigame round.
 *
 * ```kotlin
 * val audit = runtime.leakAudit()
 * val round = Round.start(runtime)
 * round.close()
 * audit.assertClean()
 * ```
 */
@SculkExperimental
public fun SculkRuntime.leakAudit(): LeakAudit = LeakAudit(this, inspect())

/** What a runtime held when the audit began; see [leakAudit]. */
@SculkExperimental
public class LeakAudit internal constructor(private val runtime: SculkRuntime, public val baseline: RuntimeSnapshot) {
    /**
     * Fails when the runtime holds more than at the baseline: scopes opened since and still open,
     * more coroutines, tasks or event handlers, or new thread violations; each is listed with where
     * it was made when that is known. On a [FakeRuntime] it first ticks [unwindTicks] times so work
     * that was cancelled can finish.
     */
    public fun assertClean(unwindTicks: Int = DEFAULT_UNWIND_TICKS) {
        (runtime as? FakeRuntime)?.unwind(unwindTicks)
        val now = runtime.inspect()
        val before = baseline.scopes.all().filterNot(ScopeSnapshot::closed).mapTo(HashSet(), ScopeSnapshot::name)
        val problems = buildList {
            now.scopes.all().filter { !it.closed && it.name !in before }.forEach { add("scope ${it.name} is still open") }
            val coroutines = now.scopes.all().sumOf(ScopeSnapshot::coroutines) - baseline.scopes.all().sumOf(ScopeSnapshot::coroutines)
            if (coroutines > 0) add("$coroutines more coroutines are running")
            if (now.tasks.size > baseline.tasks.size) now.tasks.forEach { add("pending task: $it") }
            if (now.handlers.size > baseline.handlers.size) now.handlers.forEach { add("event handler: $it") }
            now.violations.drop(baseline.violations.size).forEach { add("thread violation: $it") }
        }
        if (problems.isNotEmpty()) {
            throw AssertionError(
                problems.joinToString("\n", "${runtime.name} holds more than when the audit began:\n"),
            )
        }
    }
}

// A closed runtime has no ticks left to unwind its coroutines on, so they finish on a background thread.
@OptIn(SculkExperimental::class)
private fun FakeRuntime.unwind(ticks: Int) {
    executor.tick(ticks)
    if (!lifecycle.hasReached(LifecyclePhase.STOPPED)) return
    val deadline = TimeSource.Monotonic.markNow() + UNWIND_WAIT
    while (inspect().scopes.all().any { it.coroutines > 0 } && !deadline.hasPassedNow()) Thread.sleep(UNWIND_STEP_MILLIS)
}

private const val DEFAULT_UNWIND_TICKS = 5
private const val UNWIND_STEP_MILLIS = 5L
private val UNWIND_WAIT = 2.seconds
