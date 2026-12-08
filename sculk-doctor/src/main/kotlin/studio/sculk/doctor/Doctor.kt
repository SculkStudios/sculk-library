package studio.sculk.doctor

import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandBuilder
import studio.sculk.command.CommandSpec
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.execution.ExecutionContext
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.SculkRuntime
import studio.sculk.text.Text
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException
import studio.sculk.command.command as commandSpec

/**
 * The runtime Doctor for one plugin: collects [RuntimeFacts] through [source], runs [checks] over them,
 * and reports through `/sculk doctor`, the log and `doctor.json` in [dataFolder]. Platform modules create
 * it (`PaperRuntime.doctor()`, `VelocityRuntime.doctor()`); the constructor is for tests and other platforms.
 *
 * Thread-safe. Facts are always collected on [ExecutionContext.Async], since they read jars and logs.
 */
@SculkExperimental
public class Doctor(
    private val runtime: SculkRuntime,
    private val source: FactSource,
    private val dataFolder: Path,
    public val options: DoctorOptions = DoctorOptions(),
    public val anchors: TestedAnchors = TestedAnchors.bundled(),
    public val checks: List<DoctorCheck<RuntimeFacts>> = RuntimeChecks.catalogue(anchors),
    private val text: Text = Text.DEFAULT,
) {
    /** The report of the latest run, or null before the first one finishes. */
    @Volatile
    public var latest: DoctorReport? = null
        private set

    /**
     * Collects the facts and runs every check. Suspends while the facts are read on
     * [ExecutionContext.Async] and resumes in the caller's context. A check that throws is reported as
     * an error finding of its own id, so one broken check never hides the others.
     */
    public suspend fun run(): DoctorReport {
        val facts = withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { source.collect(options) }
        val findings = checks.flatMap { check -> runCheck(check, facts) }
        return DoctorReport(facts.plugin.name, facts.server.brand, anchors.sculkVersion, findings, checks, runtime.clock.now())
            .also { latest = it }
    }

    private fun runCheck(check: DoctorCheck<RuntimeFacts>, facts: RuntimeFacts): List<Finding> = try {
        check.run(facts)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: RuntimeException) {
        runtime.log.warn("Doctor check ${check.id} failed.", failure)
        listOf(Finding(check.id, Severity.ERROR, "The check itself failed: $failure", "Report this to Sculk with the server log."))
    }

    /** Writes [report] to `doctor.json` in the data folder, replacing the previous one. Blocking; call it off a tick thread. */
    public fun writeJson(report: DoctorReport): SculkResult<Path> = try {
        Files.createDirectories(dataFolder)
        val target = dataFolder.resolve(JSON_FILE)
        val partial = dataFolder.resolve("$JSON_FILE.tmp")
        Files.writeString(partial, report.toJson())
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
        SculkResult.success(target)
    } catch (failure: IOException) {
        SculkFailure.OperationFailed("Writing $JSON_FILE", failure, "Check that the server can write to $dataFolder.")
    }

    /**
     * `/<name> doctor`: runs the Doctor, writes `doctor.json` and shows the report to the sender. Only
     * senders with [permission] see or run it; on Paper an unregistered node is granted to operators only.
     * Register it with the platform's command registrar while the plugin enables.
     */
    public fun command(name: String = DEFAULT_COMMAND, vararg aliases: String, permission: String = PERMISSION): CommandSpec =
        commandSpec(name, *aliases) { addBranch(this, permission) }

    /**
     * Adds the `doctor` branch to [builder], a command the plugin already has, giving `/myplugin doctor`
     * and `/myplugin doctor live`, which lists what the runtime has alive ([SculkRuntime.inspect]).
     */
    public fun addBranch(builder: CommandBuilder, permission: String = PERMISSION) {
        val doctor = this
        builder.literal("doctor") {
            this.permission = permission
            description = "Checks this plugin's server for problems Sculk knows about."
            executes {
                val report = doctor.run()
                withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { doctor.writeJson(report) }
                reply(report.render(doctor.text))
            }
            literal("live") {
                description = "Lists this plugin's open scopes, pending tasks and event handlers."
                executes { runtime.inspect().describe().forEach { line -> reply("<line>", "line" to line) } }
            }
        }
    }

    /**
     * Runs once when the runtime reaches READY, after every plugin has enabled: writes `doctor.json`,
     * logs every finding when any is an error and a one-line summary otherwise. Does nothing when
     * [DoctorOptions.runAtStartup] is off.
     */
    public fun scheduleStartupRun() {
        if (!options.runAtStartup) return
        val launch = {
            runtime.scope.launch {
                val report = run()
                withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) {
                    writeJson(report)
                }.let { written -> if (written is SculkFailure) runtime.log.warn("Sculk Doctor: ${written.describe()}") }
                log(report)
            }
            Unit
        }
        if (runtime.lifecycle.hasReached(LifecyclePhase.READY)) launch() else runtime.lifecycle.on(LifecyclePhase.READY, launch)
    }

    private fun log(report: DoctorReport) {
        when {
            report.hasErrors -> runtime.log.error(report.toText().trimEnd())

            report.findings.isEmpty() -> runtime.log.info("Sculk Doctor: every check passed (${report.checks.size} checks).")

            else -> runtime.log.info(
                "Sculk Doctor: ${report.warnings} warnings, ${report.notes} notes; run /$DEFAULT_COMMAND doctor or read $JSON_FILE.",
            )
        }
    }

    @SculkExperimental
    public companion object {
        /** The permission `/sculk doctor` requires unless the plugin names another. */
        public const val PERMISSION: String = "sculk.doctor"

        /** The root command [command] registers unless the plugin names another. */
        public const val DEFAULT_COMMAND: String = "sculk"

        /** The report file in the plugin's data folder. */
        public const val JSON_FILE: String = "doctor.json"
    }
}
