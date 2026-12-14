package studio.sculk.lincheck

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.LincheckSettings
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.reflect.KClass

// Small scenarios find the races these structures can have (two or three operations interleaved on one key) and keep a
// structure's check to seconds; Lincheck's defaults (five operations per thread plus fifteen around them) take minutes.
private fun LincheckSettings.sized(invocations: Int): LincheckSettings = apply {
    scenarioGeneration {
        randomScenarios = 20
        invocationsPerScenario = invocations
        threads = 2
        operationsPerThread = 3
        operationsBefore = 2
        operationsAfter = 2
    }
}

/**
 * Checks that [test]'s operations, run concurrently under every interleaving the model checker explores, match some sequential
 * order. Fewer [invocations] suit operations that run much unrelated code, such as rendering a reply, at every step. A hang
 * fails the check only when it recurs, as [checkInterleavings] describes.
 */
public fun checkModel(test: KClass<*>, invocations: Int = 1_000): Unit =
    failingOnlyRecurringHangs { Lincheck.runConcurrentTest(LincheckSettings { modelChecking() }.sized(invocations), test) }

/** As [checkModel], on real threads under contention, which also exercises the memory model the checker abstracts away. */
public fun checkStress(test: KClass<*>): Unit = Lincheck.runConcurrentTest(LincheckSettings { stress() }.sized(invocations = 2_000), test)

/** Interleavings of the threads [block] starts that a test of an invariant explores. */
public const val INVOCATIONS: Int = 1_000

/**
 * Runs [block] under the model checker for [INVOCATIONS] interleavings of the threads it starts. A deadlock or livelock the
 * checker finds fails at once, with the interleaving that leads to it; an invocation that only outlived Lincheck's wall-clock
 * deadline fails only if it does so again when the same interleavings are explored a second time.
 */
public fun checkInterleavings(block: () -> Unit): Unit =
    failingOnlyRecurringHangs { Lincheck.runConcurrentTest(INVOCATIONS, Runnable(block)) }

/** Runs [block] and waits for it on this thread, as a caller outside coroutines would; it may resume on another thread. */
public fun <T> blocking(block: suspend () -> T): T {
    val result = CompletableFuture<T>()
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome -> outcome.fold(result::complete, result::completeExceptionally) })
    return result.get()
}

// The model checker seeds every choice it makes, so a second run explores the same interleavings: a hang one of them causes
// recurs, while a runner that stalled past the 30-second invocation deadline does not stall at the same point again.
private fun failingOnlyRecurringHangs(check: () -> Unit) {
    try {
        check()
    } catch (first: LincheckAssertionError) {
        if (!first.isDeadlineHang()) throw first
        System.err.println("An invocation outlived the wall-clock deadline with no hang the checker found; exploring again.")
        try {
            check()
        } catch (again: LincheckAssertionError) {
            again.addSuppressed(first)
            throw again
        }
    }
}

// Lincheck 4 reports a deadline hang without the interleaving it renders for a hang its scheduler detects. Should these
// titles change, a deadline hang is no longer explored again and fails at once, as it did before.
private fun LincheckAssertionError.isDeadlineHang(): Boolean {
    val report = message.orEmpty()
    return "= The execution has hung, see the thread dump =" in report ||
        ("= Concurrent test has hung =" in report && "The following interleaving leads to the error:" !in report)
}
