package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.RuntimeSnapshot
import studio.sculk.diagnostics.ScopeSnapshot
import studio.sculk.runtime.SculkRuntime

/**
 * The scope close audit for tests: closes this runtime as a disabling plugin would, ticks a few times so
 * cancelled coroutines unwind, then fails with everything still alive: an open scope, a running
 * coroutine, a pending task and a thread violation the development checker recorded.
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
    executor.tick(unwindTicks)
    val live = inspect()
    val problems = buildList {
        live.scopes.all().filterNot(ScopeSnapshot::closed).forEach { add("scope ${it.name} is still open") }
        live.scopes.all().filter { it.coroutines > 0 }.forEach { add("${it.coroutines} coroutines of ${it.name} are still running") }
        live.tasks.forEach { add("a task is still pending: $it") }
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
        (runtime as? FakeRuntime)?.executor?.tick(unwindTicks)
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

private const val DEFAULT_UNWIND_TICKS = 5
