package studio.sculk.lincheck

import org.jetbrains.lincheck.Lincheck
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
 * order. Fewer [invocations] suit operations that run much unrelated code, such as rendering a reply, at every step.
 */
public fun checkModel(test: KClass<*>, invocations: Int = 1_000): Unit =
    Lincheck.runConcurrentTest(LincheckSettings { modelChecking() }.sized(invocations), test)

/** As [checkModel], on real threads under contention, which also exercises the memory model the checker abstracts away. */
public fun checkStress(test: KClass<*>): Unit = Lincheck.runConcurrentTest(LincheckSettings { stress() }.sized(invocations = 2_000), test)

/** Interleavings of the threads [block] starts that a test of an invariant explores. */
public const val INVOCATIONS: Int = 1_000

/** Runs [block] under the model checker for [INVOCATIONS] interleavings of the threads it starts. */
public fun checkInterleavings(block: () -> Unit): Unit = Lincheck.runConcurrentTest(INVOCATIONS, Runnable(block))

/** Runs [block] and waits for it on this thread, as a caller outside coroutines would; it may resume on another thread. */
public fun <T> blocking(block: suspend () -> T): T {
    val result = CompletableFuture<T>()
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome -> outcome.fold(result::complete, result::completeExceptionally) })
    return result.get()
}
