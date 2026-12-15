package studio.sculk.itest.doctor

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.command.CommandGate
import studio.sculk.command.paper.commands
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.Doctor
import studio.sculk.doctor.paper.doctor
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withGlobal
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.passIf
import studio.sculk.itest.harness.scenario
import studio.sculk.paper.SculkPaperPlugin
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs the runtime Doctor on a real server at a pinned anchor: the startup run, the JSON dump and
 * `/sculk doctor` through Paper's Brigadier tree. The plugin shades sculk-luckperms without LuckPerms
 * installed, so the one expected finding is SD107. Writes `results.properties` and stops the server.
 */
class DoctorPlugin : SculkPaperPlugin() {
    private val results = Scenarios()
    private val ready = CommandGate()

    override suspend fun start() {
        val doctor = sculk.doctor()
        // Declared while the plugin enables and held until the scenarios below open it, as a licence-gated plugin does.
        sculk.commands().register(doctor.command().gated(ready))
        sculk.scope.launch {
            delayTicks(20)
            results.scenario("startup-run-wrote-the-dump") {
                var waited = 0
                while (doctor.latest == null || !File(dataFolder, Doctor.JSON_FILE).isFile) {
                    withGlobal { delayTicks(5) }
                    waited += 5
                    check(waited < 400) { "no startup report after $waited ticks" }
                }
                val json = File(dataFolder, Doctor.JSON_FILE).readText()
                passIf("\"plugin\": \"SculkDoctor\"" in json && "\"checks\": [{\"id\": \"SD101\"" in json) { json }
            }
            val report = checkNotNull(doctor.latest)
            val summary = report.findings.joinToString(" | ") { "${it.severity} ${it.checkId} ${it.message}" }
            results.scenario("environment-checks-pass") {
                val unexpected = report.findings.filter { it.checkId != "SD107" }
                passIf(unexpected.isEmpty() && !report.hasErrors) { "unexpected findings on ${report.server}: $summary" } +
                    " (${report.server}, ${report.checks.size} checks)"
            }
            results.scenario("missing-integration-is-reported") {
                val found = report.findings.filter { it.checkId == "SD107" }
                passIf(found.size == 1 && found[0].severity == Severity.WARNING && "LuckPerms is not installed" in found[0].message) { summary }
            }
            results.scenario("modules-are-found-at-one-version") {
                val json = File(dataFolder, Doctor.JSON_FILE).readText()
                passIf("SD105" !in report.findings.map { it.checkId } && "\"id\": \"SD105\"" in json) { summary }
            }
            results.scenario("command-waits-for-its-gate") {
                val before = doctor.latest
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
                passIf(doctor.latest === before && "still starting" in shown && "Sculk Doctor" !in shown) { "shown: '$shown'" }
            }
            ready.open()
            results.scenario("command-shows-the-report") {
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
                passIf(shown.startsWith("Sculk Doctor for SculkDoctor on ") && "WARN SD107 integrations" in shown && "fix: Install LuckPerms" in shown) {
                    "shown: '$shown'"
                }
            }
            results.scenario("command-needs-the-permission") {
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
                passIf("Sculk Doctor" !in shown) { "a sender without ${Doctor.PERMISSION} saw: '$shown'" }
            }
            results.write(File(dataFolder, "results.properties"))
            withGlobal { server.shutdown() }
        }
    }
}
