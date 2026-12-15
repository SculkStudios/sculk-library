package studio.sculk.command

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Text
import kotlin.time.Duration.Companion.seconds

class SuggestionsTest {
    private val steve = FakeCommandSource("Steve")

    private fun suggestions(partial: String, source: CommandSource = steve) = Suggestions.of(source, partial, "home $partial", Text.DEFAULT)

    @Test
    fun `a provider that suspends answers with tooltips, filtered by what the sender typed`() = runTest {
        val homes = CompletableDeferred(mapOf("base" to "world", "barn" to "world_nether", "mine" to "world"))
        val dispatcher = CommandDispatcher().apply {
            register(
                command("home") {
                    word("name").suggests {
                        homes.await().forEach { (name, world) -> add(name, "<muted>in <world>", "world" to world) }
                    }.also { executes {} }
                },
            )
        }
        val offered = dispatcher.suggestions(steve, "home b")
        assertEquals(listOf("barn", "base"), offered.map { it.text })
        assertEquals(Text.DEFAULT.render("<muted>in <world>", "world" to "world_nether"), offered.first().tooltip)
    }

    @Test
    fun `values that do not start with the typed text are dropped, ignoring case, and a repeat keeps its first tooltip`() {
        val suggestions = suggestions("st")
        suggestions.add("Steve", Component.text("first"))
        suggestions.add("Alex")
        suggestions.add("Steve", Component.text("second"))
        suggestions.addAll(listOf("stone", "dirt"))
        assertEquals(listOf(Suggestion("Steve", Component.text("first")), Suggestion("stone")), suggestions.offered)
    }

    @Test
    fun `fixed values are a provider of their own`() = runTest {
        val dispatcher = CommandDispatcher().apply {
            register(command("warp") { word("name").suggests("spawn", "shop", "arena").also { executes {} } })
        }
        assertEquals(listOf("shop", "spawn"), dispatcher.suggest(steve, "warp s"))
    }

    @Test
    fun `a sender's newer request cancels the one still running, which answers with nothing`() {
        val scope = TestRunnerScope()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher)
        var cancelled = false
        val slow = SuggestionProvider {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val first = runner.run(slow, suggestions("b"))
        scope.scheduler.runCurrent()
        val second = runner.run(SuggestionProvider { it.add("base") }, suggestions("ba"))
        scope.scheduler.runCurrent()
        assertTrue(cancelled)
        assertEquals(emptyList<Suggestion>(), first.join())
        assertEquals(listOf(Suggestion("base")), second.join())
        assertEquals(0, runner.pending)
    }

    @Test
    fun `the arguments one input may continue with are completed together, until the sender types on`() {
        val scope = TestRunnerScope()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher)
        val gate = CompletableDeferred<Unit>()
        val players = SuggestionProvider {
            gate.await()
            it.add("Alex")
        }
        val items = SuggestionProvider {
            gate.await()
            it.add("apple")
        }
        val first = listOf(players, items).map { runner.run(it, suggestions("a")) }
        scope.scheduler.runCurrent()
        assertEquals(1, runner.pending)
        gate.complete(Unit)
        scope.scheduler.runCurrent()
        assertEquals(listOf("Alex", "apple"), first.flatMap { it.join() }.map { it.text })

        val waiting = SuggestionProvider { awaitCancellation() }
        val dropped = listOf(waiting, SuggestionProvider { awaitCancellation() }).map { runner.run(it, suggestions("a")) }
        scope.scheduler.runCurrent()
        runner.run(items, suggestions("ap"))
        scope.scheduler.runCurrent()
        assertTrue(dropped.all { it.isDone })
        assertEquals(0, runner.pending)
    }

    @Test
    fun `requests from different senders run side by side`() {
        val scope = TestRunnerScope()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher)
        val gate = CompletableDeferred<Unit>()
        val waiting = SuggestionProvider {
            gate.await()
            it.add("base")
        }
        val steves = runner.run(waiting, suggestions("b"))
        val alexs = runner.run(waiting, suggestions("b", FakeCommandSource("Alex")))
        scope.scheduler.runCurrent()
        gate.complete(Unit)
        scope.scheduler.runCurrent()
        assertEquals(listOf(Suggestion("base")), steves.join())
        assertEquals(listOf(Suggestion("base")), alexs.join())
    }

    @Test
    fun `a provider that outlives the timeout answers with what it offered so far`() {
        val scope = TestRunnerScope()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher, timeout = 2.seconds)
        val answer = runner.run(
            SuggestionProvider {
                it.add("base")
                delay(10.seconds)
                it.add("barn")
            },
            suggestions("b"),
        )
        scope.scheduler.advanceTimeBy(3.seconds)
        scope.scheduler.runCurrent()
        assertEquals(listOf(Suggestion("base")), answer.join())
    }

    @Test
    fun `a provider that throws answers with nothing and reports the error`() {
        val scope = TestRunnerScope()
        val failures = mutableListOf<Throwable>()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher, onFailure = failures::add)
        val answer = runner.run(SuggestionProvider { error("database down") }, suggestions("b"))
        scope.scheduler.runCurrent()
        assertEquals(emptyList<Suggestion>(), answer.join())
        assertEquals(listOf("database down"), failures.map { it.message })
        assertFalse(answer.isCompletedExceptionally)
    }

    /** A supervised scope on virtual time, as a plugin scope is supervised, so a failed request fails alone. */
    private class TestRunnerScope {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(scheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
    }

    @Test
    fun `an answer the platform stops waiting for leaves nothing behind once its provider is done`() {
        val scope = TestRunnerScope()
        val runner = SuggestionRunner(scope.scope, scope.dispatcher)
        val gate = CompletableDeferred<Unit>()
        runner.run(SuggestionProvider { gate.await() }, suggestions("b")).cancel(true)
        gate.complete(Unit)
        scope.scheduler.runCurrent()
        assertEquals(0, runner.pending)
    }
}
