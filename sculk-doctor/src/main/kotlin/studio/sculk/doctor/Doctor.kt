package studio.sculk.doctor

import kotlinx.coroutines.withContext
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CommandBuilder
import studio.sculk.command.CommandSpec
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.io.AtomicFiles
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.SculkRuntime
import studio.sculk.text.Text
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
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
     * Collects the facts and runs every check, Sculk's then those the plugin [register]ed. Suspends while the facts are read on
     * [ExecutionContext.Async] and resumes in the caller's context. A check that throws is reported as
     * an error finding of its own id, so one broken check never hides the others.
     */
    public suspend fun run(): DoctorReport {
        val facts = withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { source.collect(options) }
        val added = registered.toList()
        val findings = checks.flatMap { check -> runCheck(check, facts) } + added.flatMap { it.run(facts) }
        val ran = checks + added.flatMap { it.checks }
        return DoctorReport(facts.plugin.name, facts.server.brand, anchors.sculkVersion, findings, ran, runtime.clock.now())
            .also { latest = it }
    }

    // Registrations in the order they were made; a run takes a snapshot, so registering never blocks one.
    private val registered = CopyOnWriteArrayList<Registration<*>>()

    /**
     * Adds the plugin's own [checks] to every run, the command and `doctor.json`, beside Sculk's, until
     * the handle or [scope] closes. Each run first reads their facts with [facts] on
     * [ExecutionContext.Async], given the facts Sculk collected, then runs each check over them. A check
     * that throws, or facts that cannot be read, become an error finding of each check concerned.
     *
     * Every id is namespaced, `myplugin:receiver-port` (lower-case letters, digits, `_`, `.`, `-` on
     * both sides of the `:`, and a namespace other than `sculk`), so it can never be one of Sculk's
     * `SDxxx` ids. An id that breaks the rule or is already registered throws [IllegalArgumentException].
     * A check's [DoctorCheck.docsUrl] is the plugin's own page: leave it empty, as [doctorCheck] does by
     * default, and the report shows no docs link for it.
     */
    public fun <F> register(
        checks: List<DoctorCheck<F>>,
        scope: SculkScope = runtime.scope,
        facts: suspend (RuntimeFacts) -> F,
    ): SculkHandle {
        val group = Registration(checks.toList(), facts)
        synchronized(registered) {
            val taken = this.checks.map { it.id } + registered.flatMap { added -> added.checks.map { it.id } }
            group.checks.forEach { check ->
                PluginCheckIds.requireValid(check.id)
                require(check.id !in taken && group.checks.count { it.id == check.id } == 1) {
                    "Doctor check ${check.id} is already registered."
                }
            }
            registered += group
        }
        return scope.resources.ownedHandle { registered.remove(group) }
    }

    private inner class Registration<F>(val checks: List<DoctorCheck<F>>, private val facts: suspend (RuntimeFacts) -> F) {
        suspend fun run(runtimeFacts: RuntimeFacts): List<Finding> {
            val own = try {
                withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { facts(runtimeFacts) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                val ids = checks.joinToString { it.id }
                runtime.log.warn("Doctor facts for $ids could not be read.", failure)
                return checks.map {
                    Finding(it.id, Severity.ERROR, "Its facts could not be read: $failure", fixFor(it.id), kind = FACTS_FAILED)
                }
            }
            return checks.flatMap { check -> runCheck(check, own) }
        }
    }

    private fun <F> runCheck(check: DoctorCheck<F>, facts: F): List<Finding> = try {
        check.run(facts)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: RuntimeException) {
        runtime.log.warn("Doctor check ${check.id} failed.", failure)
        listOf(Finding(check.id, Severity.ERROR, "The check itself failed: $failure", fixFor(check.id), kind = CHECK_FAILED))
    }

    private fun fixFor(id: String): String {
        val owner = if (PluginCheckIds.isPluginId(id)) "the plugin's author" else "Sculk"
        return "Report this to $owner with the server log."
    }

    /**
     * Writes [report] to `doctor.json` in the data folder, replacing the previous one in one step through
     * [AtomicFiles.replace], so a reader never sees half a report. What looks like a credential in a
     * finding, such as a webhook URL, a password in a URL or a token, is masked first. Blocking; call it
     * off a tick thread.
     */
    public fun writeJson(report: DoctorReport): SculkResult<Path> {
        val redacted = DoctorReport(
            report.plugin,
            report.server,
            report.sculkVersion,
            report.findings.map(Redactor.default::finding),
            report.checks,
            report.createdAt,
        )
        return AtomicFiles.replace(dataFolder.resolve(JSON_FILE), redacted.toJson())
    }

    /**
     * Runs the Doctor and writes a support bundle: a zip in `support/` of the data folder holding the report as
     * `doctor.txt` and `doctor.json`, what the runtime has alive as `live.txt`, each of [files] under `files/` and
     * each of [extras], a name and its text, at the top, everything masked by [redact] first: YAML files by key and
     * by value ([Redactor.yaml]), the rest by value. `bundle.txt` lists what is inside and why anything asked for is
     * not. A file over [MAX_FILE_BYTES] keeps only its end, where a log's latest lines are; a file that cannot be read
     * is listed, never a failure. The zip appears in one step and only its owner can read it ([AtomicFiles.replace]).
     *
     * Suspends while it reads and writes on [ExecutionContext.Async]. Returns the zip, or
     * [SculkFailure.OperationFailed] when it cannot be written. Throws [IllegalArgumentException] for an extra whose
     * name is blank, leaves its folder, or is one of the bundle's own entries.
     */
    public suspend fun supportBundle(
        files: List<Path> = emptyList(),
        extras: Map<String, String> = emptyMap(),
        redact: Redactor = Redactor.default,
    ): SculkResult<Path> {
        extras.keys.forEach { name ->
            require(name.isNotBlank() && !name.startsWith("/") && '\\' !in name && name.split('/').none { it == ".." }) {
                "An extra's name must be a relative path inside the bundle, was '$name'."
            }
            require(name !in BUNDLE_ENTRIES && !name.startsWith("files/")) { "'$name' is one of the bundle's own entries." }
        }
        val report = run()
        val live = runtime.inspect().describe()
        return withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) {
            SupportBundle(report, dataFolder, redact).write(files, extras, live)
        }
    }

    /**
     * `/<name> doctor`: runs the Doctor, writes `doctor.json` and shows the report to the sender, also
     * when the file cannot be written, which the log then says. Only senders with [permission] see or run it;
     * on Paper an unregistered node is granted to operators only. Register it with the platform's command
     * registrar while the plugin enables. A plugin that should not be diagnosed until a later step of its
     * start, such as a licence check, registers `command().gated(gate)`: until the gate opens it runs no
     * check and writes nothing.
     */
    public fun command(name: String = DEFAULT_COMMAND, vararg aliases: String, permission: String = PERMISSION): CommandSpec =
        commandSpec(name, *aliases) { addBranch(this, permission) }

    /**
     * Adds the `doctor` branch to [builder], a command the plugin already has, giving `/myplugin doctor`
     * and `/myplugin doctor live`, which lists what the runtime has alive ([SculkRuntime.inspect]). The
     * branch waits behind any gate the finished command is held by ([studio.sculk.command.CommandSpec.gated]).
     */
    public fun addBranch(builder: CommandBuilder, permission: String = PERMISSION) {
        val doctor = this
        builder.literal("doctor") {
            this.permission = permission
            description = "Checks this plugin's server for problems Sculk knows about."
            executes {
                val report = doctor.run()
                doctor.save(report)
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
        runtime.lifecycle.whenReached(LifecyclePhase.READY) {
            runtime.scope.launch {
                val report = run()
                save(report)
                log(report)
            }
        }
    }

    /** Writes `doctor.json` off the calling thread; a write that failed is one warning in the log, never a lost report. */
    private suspend fun save(report: DoctorReport) {
        val written = withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { writeJson(report) }
        if (written is SculkFailure) runtime.log.warn("Sculk Doctor: ${written.describe()}")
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

        /** The [Finding.kind] of a check that threw instead of reporting. */
        public const val CHECK_FAILED: String = "check-failed"

        /** The [Finding.kind] of a plugin check whose facts could not be read. */
        public const val FACTS_FAILED: String = "facts-failed"

        /** The largest part of one file a [supportBundle] holds; a larger file keeps its end. */
        public const val MAX_FILE_BYTES: Int = 4 * 1024 * 1024

        internal val BUNDLE_ENTRIES = setOf("bundle.txt", "doctor.txt", "doctor.json", "live.txt")
    }
}
