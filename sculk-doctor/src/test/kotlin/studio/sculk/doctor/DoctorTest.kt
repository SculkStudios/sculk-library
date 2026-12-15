package studio.sculk.doctor

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.command.CommandDispatcher
import studio.sculk.command.CommandGate
import studio.sculk.command.CommandResult
import studio.sculk.command.command
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.testing.FakeFactSource
import studio.sculk.getOrThrow
import studio.sculk.testkit.CommandTester
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import java.nio.file.Files
import java.nio.file.Path

class DoctorTest {
    @TempDir
    lateinit var folder: Path

    private val runtime = FakeRuntime().also { it.start() }
    private val missingLuckPerms = FakeFactSource.healthyPaper().let {
        it.copy(modules = it.modules + ModuleCopy("sculk-luckperms", "6.0.0"))
    }

    private fun doctor(
        source: FakeFactSource = FakeFactSource(missingLuckPerms),
        options: DoctorOptions = DoctorOptions(runAtStartup = false),
    ) = Doctor(runtime, source, folder, options)

    private fun plain(component: net.kyori.adventure.text.Component) = PlainTextComponentSerializer.plainText().serialize(component)

    @Test
    fun `a run collects the facts once and reports every check`() {
        val source = FakeFactSource(missingLuckPerms)
        val report = runtime.executor.run { doctor(source).run() }
        assertEquals(1, source.collections)
        assertEquals(10, report.checks.size)
        assertEquals(listOf("SD107"), report.findings.map { it.checkId })
        assertEquals(1, report.warnings)
        assertFalse(report.hasErrors)
    }

    @Test
    fun `the facts are collected with the doctor's options`() {
        val source = FakeFactSource(missingLuckPerms)
        val options = DoctorOptions(requiredIntegrations = setOf("sculk-luckperms"), runAtStartup = false)
        val report = runtime.executor.run { doctor(source, options).run() }
        assertTrue(report.hasErrors)
    }

    @Test
    fun `a check that throws becomes an error finding of its own id and the others still run`() {
        val broken = object : DoctorCheck<RuntimeFacts> {
            override val id = "SD199"
            override val name = "broken"
            override val summary = "Always throws."
            override fun run(facts: RuntimeFacts): List<Finding> = throw IllegalStateException("boom")
        }
        val doctor = Doctor(runtime, FakeFactSource(missingLuckPerms), folder, checks = listOf(broken) + RuntimeChecks.catalogue())
        val report = runtime.executor.run { doctor.run() }
        assertEquals(listOf("SD199", "SD107"), report.findings.map { it.checkId })
        assertEquals(Severity.ERROR, report.findings.first().severity)
    }

    @Test
    fun `the JSON dump names every check and finding with its docs anchor`() {
        val doctor = doctor()
        val report = runtime.executor.run { doctor.run() }
        val path = doctor.writeJson(report).getOrThrow()
        assertEquals(folder.resolve("doctor.json"), path)
        val json = Files.readString(path)
        assertTrue("\"warnings\": 1" in json, json)
        assertTrue("\"id\": \"SD107\", \"name\": \"integrations\", \"severity\": \"WARNING\"" in json, json)
        assertTrue("https://docs.sculk.studio/guides/doctor/#sd107" in json, json)
        assertFalse(Files.exists(folder.resolve("doctor.json.tmp")))
    }

    @Test
    fun `the JSON dump carries each finding's subject and kind, so a view never reads the wording`() {
        val doctor = doctor()
        val report = runtime.executor.run { doctor.run() }
        val json = Files.readString(doctor.writeJson(report).getOrThrow())
        assertTrue("\"audience\": \"SERVER_OWNER\"" in json, json)
        assertTrue("\"subject\": \"sculk-luckperms\", \"kind\": \"integration-absent\"" in json, json)
    }

    @Test
    fun `a check that throws is a finding of the check-failed kind`() {
        val broken = object : DoctorCheck<RuntimeFacts> {
            override val id = "SD199"
            override val name = "broken"
            override val summary = "Always throws."
            override fun run(facts: RuntimeFacts): List<Finding> = throw IllegalStateException("boom")
        }
        val doctor = Doctor(runtime, FakeFactSource(missingLuckPerms), folder, checks = listOf(broken))
        assertEquals(Doctor.CHECK_FAILED, runtime.executor.run { doctor.run() }.findings.single().kind)
    }

    @Test
    fun `the JSON dump masks webhook URLs, passwords in URLs and tokens the findings quote`() {
        val leaky = object : DoctorCheck<RuntimeFacts> {
            override val id = "SD198"
            override val name = "leaky"
            override val summary = "Quotes a log line."
            override fun run(facts: RuntimeFacts): List<Finding> = listOf(
                Finding(
                    "SD198",
                    Severity.WARNING,
                    "posting to https://discord.com/api/webhooks/123/abcDEF failed; db mysql://admin:hunter2@db:3306/votes",
                    "Check token=s3cr3t and try again.",
                ),
            )
        }
        val doctor = Doctor(runtime, FakeFactSource(missingLuckPerms), folder, checks = listOf(leaky))
        val report = runtime.executor.run { doctor.run() }

        val json = Files.readString(doctor.writeJson(report).getOrThrow())

        listOf("abcDEF", "hunter2", "s3cr3t").forEach { secret -> assertFalse(secret in json, json) }
        assertTrue("posting to <redacted> failed; db mysql://<redacted>@db:3306/votes" in json, json)
        assertTrue("Check token=<redacted> and try again." in json, json)
    }

    @Test
    fun `JSON strings escape quotes, backslashes and control characters`() {
        val report = DoctorReport(
            "P",
            "S",
            "6",
            listOf(Finding("SD109", Severity.WARNING, "a \"quoted\" C:\\path\nnext\u0001", "f")),
            RuntimeChecks.catalogue(),
            java.time.Instant.EPOCH,
        )
        assertTrue("a \\\"quoted\\\" C:\\\\path\\nnext\\u0001" in report.toJson(), report.toJson())
    }

    @Test
    fun `sculk doctor shows the report to a permitted sender and writes the dump`() {
        val doctor = doctor()
        val dispatcher = CommandDispatcher().apply { register(doctor.command()) }
        val console = FakeCommandSource.console()
        val result = runtime.executor.run { dispatcher.execute(console, "sculk doctor") }
        assertEquals(CommandResult.Success, result)
        val shown = console.plainMessages.single()
        val build = TestedAnchors.bundled().paper.first { it.version == "26.3" }.build
        assertTrue(shown.startsWith("Sculk Doctor for TestPlugin on Paper 26.3 build $build"), shown)
        assertTrue("WARN SD107 integrations sculk-luckperms is present, but LuckPerms is not installed." in shown, shown)
        assertTrue("fix: Install LuckPerms" in shown, shown)
        assertTrue(Files.exists(folder.resolve("doctor.json")))
    }

    @Test
    fun `sculk doctor still shows the findings when the dump cannot be written, and the log says so once`() {
        val notAFolder = Files.writeString(folder.resolve("plugins"), "a file where the data folder should be")
        val doctor = Doctor(runtime, FakeFactSource(missingLuckPerms), notAFolder, DoctorOptions(runAtStartup = false))
        val console = FakeCommandSource.console()
        runtime.executor.run { CommandTester(doctor.command()).run(console, "sculk doctor") }.succeeds()
        assertTrue("SD107" in console.plainMessages.single(), "${console.plainMessages}")
        val warnings = runtime.logged.entries.filter { it.level == RecordingLog.Level.WARN }.map { it.message }
        assertEquals(1, warnings.size, "$warnings")
        assertTrue(warnings.single().startsWith("Sculk Doctor: ") && Doctor.JSON_FILE in warnings.single(), warnings.single())
    }

    @Test
    fun `a sender without the permission cannot run it`() {
        val doctor = doctor()
        val dispatcher = CommandDispatcher().apply { register(doctor.command()) }
        val steve = FakeCommandSource("Steve")
        val result = runtime.executor.run { dispatcher.execute(steve, "sculk doctor") }
        assertTrue(result != CommandResult.Success, "$result")
        assertTrue(steve.plainMessages.none { "Sculk Doctor" in it })
        steve.grant(Doctor.PERMISSION)
        assertEquals(CommandResult.Success, runtime.executor.run { dispatcher.execute(steve, "sculk doctor") })
    }

    @Test
    fun `reported values are never parsed as markup`() {
        val facts = missingLuckPerms.copy(plugin = missingLuckPerms.plugin.copy(name = "<red>Evil</red>"))
        val report = runtime.executor.run { doctor(FakeFactSource(facts)).run() }
        val shown = plain(report.render(studio.sculk.text.Text.DEFAULT))
        assertTrue("for <red>Evil</red> on" in shown, shown)
    }

    @Test
    fun `the doctor branch can live under the plugin's own command`() {
        val doctor = doctor()
        val dispatcher = CommandDispatcher().apply {
            register(studio.sculk.command.command("myplugin") { doctor.addBranch(this) })
        }
        val console = FakeCommandSource.console()
        assertEquals(CommandResult.Success, runtime.executor.run { dispatcher.execute(console, "myplugin doctor") })
        assertTrue(console.plainMessages.single().startsWith("Sculk Doctor"))
    }

    @Test
    fun `a doctor command declared behind a gate runs no check and writes no dump until the gate opens`() {
        val source = FakeFactSource(missingLuckPerms)
        val doctor = doctor(source)
        val licensed = CommandGate()
        val dispatcher = CommandDispatcher().apply { register(doctor.command().gated(licensed)) }
        val console = FakeCommandSource.console()

        val closed = runtime.executor.run { dispatcher.execute(console, "sculk doctor") }
        assertTrue(closed is CommandResult.Failed, "$closed")
        assertEquals(0, source.collections)
        assertFalse(Files.exists(folder.resolve(Doctor.JSON_FILE)))
        assertNull(doctor.latest)

        licensed.open()
        assertEquals(CommandResult.Success, runtime.executor.run { dispatcher.execute(console, "sculk doctor") })
        assertEquals(1, source.collections)
        assertTrue(Files.exists(folder.resolve(Doctor.JSON_FILE)))
        assertTrue(console.plainMessages.last().startsWith("Sculk Doctor for TestPlugin"))
    }

    @Test
    fun `the doctor branch under the plugin's own gated command waits for that gate and answers its reply`() {
        val doctor = doctor()
        val gate = CommandGate { "<warning>MyPlugin is checking its licence." }
        val tester = CommandTester(command("myplugin") { doctor.addBranch(this) }.gated(gate))
        val console = FakeCommandSource.console()

        runtime.executor.run { tester.run(console, "myplugin doctor") }.fails("MyPlugin is checking its licence.")
        runtime.executor.run { tester.run(console, "myplugin doctor live") }.fails("MyPlugin is checking its licence.")
        gate.open()
        runtime.executor.run { tester.run(console, "myplugin doctor") }.succeeds()
        assertTrue(Files.exists(folder.resolve(Doctor.JSON_FILE)))
    }

    @Test
    fun `the startup run logs every finding as an error when one is an error and writes the dump`() {
        val starting = FakeRuntime()
        val options = DoctorOptions(requiredIntegrations = setOf("sculk-luckperms"))
        val doctor = Doctor(starting, FakeFactSource(missingLuckPerms), folder, options)
        doctor.scheduleStartupRun()
        starting.start()
        starting.executor.tickUntil { Files.exists(folder.resolve("doctor.json")) && starting.logged.errors.isNotEmpty() }
        val logged = starting.logged.errors.single().message
        assertTrue(logged.startsWith("Sculk Doctor for TestPlugin"), logged)
        assertTrue("ERROR   SD107 integrations" in logged, logged)
        assertNotNull(doctor.latest)
    }

    @Test
    fun `the startup run logs one line when nothing is an error`() {
        val doctor = doctor(options = DoctorOptions())
        doctor.scheduleStartupRun()
        runtime.executor.tickUntil { doctor.latest != null && runtime.logged.entries.any { "Sculk Doctor" in it.message } }
        assertTrue(runtime.logged.errors.isEmpty())
        assertTrue(runtime.logged.entries.any { it.message.startsWith("Sculk Doctor: 1 warnings") })
    }
}
