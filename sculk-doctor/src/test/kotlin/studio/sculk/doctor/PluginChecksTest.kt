package studio.sculk.doctor

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.command.CommandDispatcher
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.testing.FakeFactSource
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeRuntime
import java.nio.file.Files
import java.nio.file.Path

class PluginChecksTest {
    @TempDir
    lateinit var folder: Path

    private val runtime = FakeRuntime().also { it.start() }
    private val doctor by lazy { Doctor(runtime, FakeFactSource(), folder, DoctorOptions(runAtStartup = false)) }

    private data class ReceiverFacts(val port: Int, val bound: Boolean, val server: String)

    private val receiverPort = doctorCheck<ReceiverFacts>(
        "daisyvotes:receiver-port",
        "receiver-port",
        "The vote receiver must listen on its port.",
        docsUrl = "https://docs.example.com/daisyvotes/doctor#receiver-port",
    ) { facts ->
        if (facts.bound) {
            emptyList()
        } else {
            listOf(
                Finding(
                    "daisyvotes:receiver-port",
                    Severity.ERROR,
                    "Port ${facts.port} is taken on ${facts.server}.",
                    "Choose a free port in receiver.port.",
                ),
            )
        }
    }

    private val secretSet = doctorCheck<ReceiverFacts>("daisyvotes:token", "token", "A token must be set.") { emptyList() }

    @Test
    fun `a plugin's checks run with its own facts beside Sculk's in the report, the dump and the command`() {
        var reads = 0
        doctor.register(listOf(receiverPort, secretSet)) { sculk ->
            reads++
            ReceiverFacts(8192, bound = false, server = sculk.server.brand)
        }
        val report = runtime.executor.run { doctor.run() }
        assertEquals(1, reads)
        assertEquals(12, report.checks.size)
        val finding = report.findings.single()
        assertEquals("daisyvotes:receiver-port", finding.checkId)
        assertTrue(finding.message.startsWith("Port 8192 is taken on Paper 26.3"), finding.message)

        val json = Files.readString(doctor.writeJson(report).getOrThrow())
        assertTrue("\"id\": \"daisyvotes:token\", \"name\": \"token\", \"docs\": null" in json, json)
        assertTrue("\"docs\": \"https://docs.example.com/daisyvotes/doctor#receiver-port\"" in json, json)
        assertTrue("(https://docs.example.com/daisyvotes/doctor#receiver-port)" in report.toText(), report.toText())

        val console = FakeCommandSource.console()
        runtime.executor.run { CommandDispatcher().apply { register(doctor.command()) }.execute(console, "sculk doctor") }
        val shown = console.plainMessages.single()
        assertTrue("ERROR daisyvotes:receiver-port receiver-port Port 8192" in shown, shown)
    }

    @Test
    fun `closing the handle or the owning scope removes the checks`() {
        val handle = doctor.register(listOf(receiverPort)) { ReceiverFacts(1, bound = true, server = "s") }
        assertEquals(11, runtime.executor.run { doctor.run() }.checks.size)
        handle.close()
        assertEquals(10, runtime.executor.run { doctor.run() }.checks.size)

        val addon = runtime.scope.child("addon")
        doctor.register(listOf(receiverPort), addon) { ReceiverFacts(1, bound = true, server = "s") }
        assertEquals(11, runtime.executor.run { doctor.run() }.checks.size)
        addon.close()
        assertEquals(10, runtime.executor.run { doctor.run() }.checks.size)
    }

    @Test
    fun `a check that throws, or facts that cannot be read, become error findings and the rest still run`() {
        val broken = doctorCheck<ReceiverFacts>("daisyvotes:broken", "broken", "Always throws.") { error("boom") }
        doctor.register(listOf(broken, receiverPort)) { ReceiverFacts(1, bound = false, server = "s") }
        doctor.register(listOf(secretSet)) { throw java.io.IOException("cannot read token file") }
        val report = runtime.executor.run { doctor.run() }
        val byId = report.findings.associateBy { it.checkId }
        assertEquals(setOf("daisyvotes:broken", "daisyvotes:receiver-port", "daisyvotes:token"), byId.keys)
        assertTrue(byId.getValue("daisyvotes:broken").message.startsWith("The check itself failed"))
        assertTrue("cannot read token file" in byId.getValue("daisyvotes:token").message)
        assertEquals("Report this to the plugin's author with the server log.", byId.getValue("daisyvotes:token").fix)
        assertTrue(report.findings.all { it.severity == Severity.ERROR })
    }

    @Test
    fun `a check without a docs page shows no docs link`() {
        val missing = doctorCheck<Unit>("myplugin:missing", "missing", "Always reports.") {
            listOf(Finding("myplugin:missing", Severity.WARNING, "Something is missing.", "Add it."))
        }
        doctor.register(listOf(missing)) { }
        val report = runtime.executor.run { doctor.run() }
        val shown = PlainTextComponentSerializer.plainText().serialize(report.render(studio.sculk.text.Text.DEFAULT))
        assertTrue(shown.trimEnd().endsWith("fix: Add it."), shown)
        assertFalse("docs.sculk.studio/guides/doctor/#myplugin" in report.toJson(), report.toJson())
    }

    @Test
    fun `ids must be namespaced, outside Sculk's namespace, and not taken`() {
        listOf("SD107", "receiver-port", "sculk:thing", "DaisyVotes:port", "a:", ":b", "a b:c").forEach { id ->
            assertThrows(IllegalArgumentException::class.java, { doctorCheck<Unit>(id, "n", "s") { emptyList() } }, id)
        }
        doctor.register(listOf(receiverPort)) { ReceiverFacts(1, bound = true, server = "s") }
        assertThrows(IllegalArgumentException::class.java) {
            doctor.register(listOf(receiverPort)) { ReceiverFacts(1, bound = true, server = "s") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            doctor.register(listOf(RuntimeChecks.javaRuntime)) { it }
        }
    }
}
