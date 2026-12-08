package studio.sculk.itest.velocity

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.permission.Tristate
import kotlinx.coroutines.future.await
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.diagnostics.Severity
import studio.sculk.doctor.Doctor
import studio.sculk.execution.delayTicks
import studio.sculk.itest.harness.passIf
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** A command source that keeps what it is sent and holds the Doctor's permission only when told to. */
private class RecordingSource(private val permitted: Boolean) : CommandSource {
    val received = CopyOnWriteArrayList<Component>()

    val plain: String get() = received.joinToString("\n") { PlainTextComponentSerializer.plainText().serialize(it) }

    override fun getPermissionValue(permission: String): Tristate =
        if (permission == Doctor.PERMISSION) Tristate.fromBoolean(permitted) else Tristate.UNDEFINED

    override fun sendMessage(message: Component) {
        received += message
    }
}

/**
 * The runtime Doctor on a real proxy: the startup run and its dump, the checks of a correct proxy, the
 * deliberately missing LuckPerms behind the shaded sculk-luckperms, and `/sculk doctor` through Velocity's
 * Brigadier dispatcher with and without the permission.
 */
internal class DoctorScenarios(private val plugin: VelocityThreadingPlugin, private val doctor: Doctor) {
    suspend fun run() {
        val dump = plugin.dataDirectoryPath.resolve(Doctor.JSON_FILE)
        plugin.scenario("doctor-startup-run-wrote-the-dump") {
            var waited = 0
            while ((doctor.latest == null || !Files.isRegularFile(dump)) && waited++ < 200) delayTicks(1)
            val json = Files.readString(dump)
            passIf("\"checks\": [{\"id\": \"SD101\"" in json) { json }
        }
        val report = doctor.latest ?: return
        val summary = report.findings.joinToString(" | ") { "${it.severity} ${it.checkId} ${it.message}" }
        plugin.scenario("doctor-environment-checks-pass") {
            val environment = setOf("SD101", "SD102", "SD103", "SD105")
            passIf(report.findings.none { it.checkId in environment } && !report.hasErrors) {
                "unexpected findings on ${report.server}: $summary"
            }
        }
        plugin.scenario("doctor-missing-integration-is-reported") {
            val found = report.findings.filter { it.checkId == "SD107" }
            passIf(found.size == 1 && found[0].severity == Severity.WARNING && "LuckPerms is not installed" in found[0].message) {
                summary
            }
        }
        plugin.scenario("doctor-command-shows-the-report") {
            val source = RecordingSource(permitted = true)
            plugin.proxyServer.commandManager.executeAsync(source, "sculk doctor").await()
            var waited = 0
            while (source.received.isEmpty() && waited++ < 200) delayTicks(1)
            val shown = source.plain
            passIf(shown.startsWith("Sculk Doctor for ") && "WARN SD107 integrations" in shown && "fix: Install LuckPerms" in shown) {
                "shown: '$shown'"
            }
        }
        plugin.scenario("doctor-command-needs-the-permission") {
            val source = RecordingSource(permitted = false)
            plugin.proxyServer.commandManager.executeAsync(source, "sculk doctor").await()
            delayTicks(10)
            passIf("Sculk Doctor" !in source.plain) { "a source without ${Doctor.PERMISSION} saw: '${source.plain}'" }
        }
    }
}
