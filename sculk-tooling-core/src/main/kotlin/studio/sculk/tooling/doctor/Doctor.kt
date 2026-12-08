package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.JsonText

// The finding model is shared with the runtime Doctor (sculk-doctor) through sculk-core, so build and
// server reports use one set of ids and severities (ADR-0052); these names keep the tooling API unchanged.
// A type alias takes no annotation: each carries the marker of the sculk-core type it names.

/** How bad a finding is. Only [Severity.ERROR] fails a build. */
public typealias Severity = studio.sculk.diagnostics.Severity

/** One problem a check found, with the one-line change that fixes it. */
public typealias Finding = studio.sculk.diagnostics.Finding

/** One entry of the Doctor catalogue; build tools run the checks over [BuildFacts]. */
public typealias DoctorCheck<F> = studio.sculk.diagnostics.DoctorCheck<F>

/** The findings of one run, rendered for a console and for CI. */
@SculkInternal
public class DoctorReport(public val findings: List<Finding>, private val catalogue: List<DoctorCheck<*>>) {
    public val hasErrors: Boolean get() = findings.any { it.severity == Severity.ERROR }

    private fun count(severity: Severity) = findings.count { it.severity == severity }

    private fun nameOf(id: String) = catalogue.firstOrNull { it.id == id }?.name ?: id

    /** One line per finding and its fix, under a summary line. */
    public fun toText(): String = buildString {
        append("Sculk Doctor: ${count(Severity.ERROR)} errors, ${count(Severity.WARNING)} warnings, ${catalogue.size} checks run\n")
        findings.sortedByDescending { it.severity }.forEach { finding ->
            append("  ${finding.severity.name.padEnd(7)} ${finding.checkId} ${nameOf(finding.checkId)}: ${finding.message}\n")
            append("          fix: ${finding.fix}\n")
        }
        if (findings.isEmpty()) append("  every check passed\n")
    }

    /** A JSON object with the counts, every check run and every finding. */
    public fun toJson(): String = buildString {
        append("{\n")
        append("  \"errors\": ${count(Severity.ERROR)},\n")
        append("  \"warnings\": ${count(Severity.WARNING)},\n")
        append("  \"checks\": [")
        append(catalogue.joinToString(", ") { "{\"id\": ${JsonText.string(it.id)}, \"name\": ${JsonText.string(it.name)}}" })
        append("],\n")
        append("  \"findings\": [")
        append(
            findings.joinToString(",", "\n", "\n  ") { finding ->
                "    {\"id\": ${JsonText.string(finding.checkId)}, \"name\": ${JsonText.string(nameOf(finding.checkId))}, " +
                    "\"severity\": ${JsonText.string(finding.severity.name)}, \"message\": ${JsonText.string(finding.message)}, " +
                    "\"fix\": ${JsonText.string(finding.fix)}}"
            }.takeIf { findings.isNotEmpty() }.orEmpty(),
        )
        append("]\n}\n")
    }
}
