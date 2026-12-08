package studio.sculk.itest.doctor

import kotlinx.coroutines.withTimeout
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.command.paper.commands
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.Doctor
import studio.sculk.doctor.paper.doctor
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withGlobal
import studio.sculk.paper.SculkPaperPlugin
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/**
 * Runs the runtime Doctor on a real server at a pinned anchor: the startup run, the JSON dump and
 * `/sculk doctor` through Paper's Brigadier tree. The plugin shades sculk-luckperms without LuckPerms
 * installed, so the one expected finding is SD107. Writes `results.properties` and stops the server.
 */
class DoctorPlugin : SculkPaperPlugin() {
    private val results = ConcurrentHashMap<String, String>()

    override suspend fun start() {
        val doctor = sculk.doctor()
        sculk.commands().register(doctor.command())
        sculk.scope.launch {
            delayTicks(20)
            scenario("startup-run-wrote-the-dump") {
                var waited = 0
                while (doctor.latest == null || !File(dataFolder, Doctor.JSON_FILE).isFile) {
                    withGlobal { delayTicks(5) }
                    waited += 5
                    check(waited < 400) { "no startup report after $waited ticks" }
                }
                val json = File(dataFolder, Doctor.JSON_FILE).readText()
                expect("\"plugin\": \"SculkDoctor\"" in json && "\"checks\": [{\"id\": \"SD101\"" in json) { json }
            }
            val report = checkNotNull(doctor.latest)
            val summary = report.findings.joinToString(" | ") { "${it.severity} ${it.checkId} ${it.message}" }
            scenario("environment-checks-pass") {
                val unexpected = report.findings.filter { it.checkId != "SD107" }
                expect(unexpected.isEmpty() && !report.hasErrors) { "unexpected findings on ${report.server}: $summary" } +
                    " (${report.server}, ${report.checks.size} checks)"
            }
            scenario("missing-integration-is-reported") {
                val found = report.findings.filter { it.checkId == "SD107" }
                expect(found.size == 1 && found[0].severity == Severity.WARNING && "LuckPerms is not installed" in found[0].message) { summary }
            }
            scenario("modules-are-found-at-one-version") {
                val json = File(dataFolder, Doctor.JSON_FILE).readText()
                expect("SD105" !in report.findings.map { it.checkId } && "\"id\": \"SD105\"" in json) { summary }
            }
            scenario("command-shows-the-report") {
                val feedback = CopyOnWriteArrayList<Component>()
                withGlobal {
                    val sender = server.createCommandSender { feedback += it }
                    sender.addAttachment(this@DoctorPlugin, Doctor.PERMISSION, true)
                    server.dispatchCommand(sender, "sculk doctor")
                }
                var waited = 0
                while (feedback.isEmpty() && waited < 200) {
                    withGlobal { delayTicks(5) }
                    waited += 5
                }
                val shown = feedback.joinToString("\n") { PlainTextComponentSerializer.plainText().serialize(it) }
                expect(shown.startsWith("Sculk Doctor for SculkDoctor on ") && "WARN SD107 integrations" in shown && "fix: Install LuckPerms" in shown) {
                    "shown: '$shown'"
                }
            }
            scenario("command-needs-the-permission") {
                val feedback = CopyOnWriteArrayList<Component>()
                withGlobal {
                    val sender = server.createCommandSender { feedback += it }
                    sender.addAttachment(this@DoctorPlugin, Doctor.PERMISSION, false)
                    try {
                        server.dispatchCommand(sender, "sculk doctor")
                    } catch (_: org.bukkit.command.CommandException) {
                        false
                    }
                }
                withGlobal { delayTicks(40) }
                val shown = feedback.joinToString("\n") { PlainTextComponentSerializer.plainText().serialize(it) }
                expect("Sculk Doctor" !in shown) { "a sender without ${Doctor.PERMISSION} saw: '$shown'" }
            }
            write()
            withGlobal { server.shutdown() }
        }
    }

    private suspend fun scenario(name: String, block: suspend () -> String) {
        results[name] = try {
            withTimeout(60.seconds) { block() }
        } catch (failure: Throwable) {
            "FAIL: " + generateSequence(failure) { it.cause }.joinToString(" <- ") { "${it::class.simpleName}: ${it.message}" }
        }
    }

    private fun expect(condition: Boolean, detail: () -> String): String = if (condition) "PASS" else "FAIL: ${detail()}"

    private fun write() {
        val file = File(dataFolder, "results.properties").also { it.parentFile.mkdirs() }
        val escaped = results.toSortedMap().entries.joinToString("\n", postfix = "\n") { (key, value) ->
            "$key=${value.replace("\\", "\\\\").replace("\n", "\\n")}"
        }
        file.writeText(escaped)
    }
}
