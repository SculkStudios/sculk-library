package studio.sculk.itest.harness

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Properties
import kotlin.time.Duration.Companion.milliseconds

class ScenariosTest {
    @TempDir
    lateinit var directory: File

    private fun readBack(file: File): Map<String, String> {
        val properties = Properties().apply { file.reader().use(::load) }
        return properties.stringPropertyNames().associateWith(properties::getProperty)
    }

    @Test
    fun `a detail with newlines, backslashes, separators and any script reads back unchanged`() {
        val results = Scenarios()
        val detail = "FAIL: line one\nline two\\path C:\\x = y : z # not a comment ! \t tab \r é 名 \u0001"
        results["a key with = and : and spaces"] = detail
        results["leading"] = " starts with a space"
        val file = File(directory, "plugins/Suite/results.properties")
        results.write(file)

        assertEquals(mapOf("a key with = and : and spaces" to detail, "leading" to " starts with a space"), readBack(file))
        assertEquals(2, file.readLines().size)
        assertTrue(file.readText().all { it.code < 0x80 })
    }

    @Test
    fun `verdicts record pass, failure, skip and a thrown failure`() {
        val results = Scenarios()
        results.verdict("passes") { true to "ignored" }
        results.verdict("fails") { false to "because" }
        results.verdict("skips") { throw SkipScenario("not here") }
        results.verdict("throws") { error("boom") }

        assertEquals(
            mapOf("fails" to "FAIL: because", "passes" to "PASS", "skips" to "SKIP: not here", "throws" to "FAIL: IllegalStateException: boom"),
            results.toMap(),
        )
    }

    @Test
    fun `a passing verdict keeps its detail when asked to`() {
        val results = Scenarios(passDetail = true)
        results.verdict("passes") { true to "3 seen" }
        assertEquals("PASS (3 seen)", results["passes"])
    }

    @Test
    fun `a scenario records its cause chain and a timeout as a failure`() = runBlocking {
        val results = Scenarios()
        results.scenario("chained") { throw IllegalStateException("outer", IllegalArgumentException("inner")) }
        results.scenario("slow", timeout = 20.milliseconds) {
            delay(1_000)
            "PASS"
        }
        results.suspendingVerdict("slow-verdict", timeout = 20.milliseconds) {
            delay(1_000)
            true to ""
        }
        results.scenario("checked") { passIf(1 + 1 == 3) { "arithmetic" } }

        assertEquals("FAIL: IllegalStateException: outer <- IllegalArgumentException: inner", results["chained"])
        assertTrue(results.getValue("slow").startsWith("FAIL: TimeoutCancellationException"), results["slow"])
        assertEquals("FAIL: timed out after 20ms", results["slow-verdict"])
        assertEquals("FAIL: arithmetic", results["checked"])
    }

    @Test
    fun `an inner timeout retains its own duration and parent cancellation records no verdict`() = runBlocking {
        val results = Scenarios()
        results.suspendingVerdict("inner", 150_000.milliseconds) {
            withTimeout(20.milliseconds) { awaitCancellation() }
        }
        val failure = results.getValue("inner")
        assertTrue("TimeoutCancellationException" in failure && "20" in failure, failure)

        val parent = launch(start = CoroutineStart.UNDISPATCHED) {
            results.suspendingVerdict("cancelled", 150_000.milliseconds) { awaitCancellation() }
        }
        parent.cancelAndJoin()
        assertNull(results["cancelled"])
    }

    @Test
    fun `polling returns the first value and gives up after its timeout`() {
        var reads = 0
        assertEquals("ready", awaitValue(1_000.milliseconds, 1.milliseconds) { if (++reads == 3) "ready" else null })
        assertNull(awaitValue(20.milliseconds, 5.milliseconds) { null })
        val failure = assertThrows(IllegalStateException::class.java) {
            awaitTrue(20.milliseconds, 5.milliseconds, { "the door never opened" }) { false }
        }
        assertEquals("the door never opened within 20ms", failure.message)
    }
}
