package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.JsonText

/** How bad a finding is. Only [ERROR] fails a build. */
@SculkInternal
public enum class Severity { INFO, WARNING, ERROR }

/** One problem a check found, with the one-line change that fixes it. */
@SculkInternal
public data class Finding(val checkId: String, val severity: Severity, val message: String, val fix: String)

/**
 * One entry of the Doctor catalogue. Build tools run the checks over [BuildFacts]; an in-server doctor will
 * run checks over facts it reads from a live server through the same type, so ids stay unique across both.
 */
@SculkInternal
public interface DoctorCheck<in F> {
    /** A stable id such as `SD001`, quoted in reports and documentation. */
    public val id: String

    /** A short kebab-case name. */
    public val name: String

    /** What the check protects against, in one sentence. */
    public val summary: String

    /** The findings for [facts]; empty when the check passes. */
    public fun run(facts: F): List<Finding>
}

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
