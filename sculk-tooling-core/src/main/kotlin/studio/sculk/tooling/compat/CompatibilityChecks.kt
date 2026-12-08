package studio.sculk.tooling.compat

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.doctor.DoctorCheck
import studio.sculk.tooling.doctor.Finding
import studio.sculk.tooling.doctor.Severity

/** The Doctor checks over a [CompatibilityReport]: SD007 fails a build; SD008 warns. */
@SculkInternal
public object CompatibilityChecks {
    /** SD007: the declared `api-version` is older than the oldest anchor that has everything the plugin uses. */
    public val API_VERSION_TOO_LOW: DoctorCheck<CompatibilityReport> = check(
        "SD007",
        "api-version-below-usage",
        "A plugin that uses API newer than its api-version loads on older servers and fails there with NoSuchMethodError.",
    ) { report ->
        report.entries.filter { it.risk == Risk.TOO_NEW }.map { entry ->
            Finding(
                "SD007",
                Severity.ERROR,
                "api-version is ${report.apiVersion}, but ${entry.reference.display()} (used by ${entry.usedBy.joinToString()}) " +
                    "is missing before ${entry.requiredAnchor}.",
                "Set sculk { apiVersion = \"${report.requiredAnchor}\" }, or guard the call and list it in " +
                    "sculk { compatibility { ignore(\"${entry.reference.display()}\") } }.",
            )
        }
    }

    /** SD008: a symbol Paper removed, one only checked on the anchors around the api-version, or an experimental one. */
    public val API_AT_RISK: DoctorCheck<CompatibilityReport> = check(
        "SD008",
        "paper-api-at-risk",
        "Removed or experimental Paper API breaks without a compile error on the servers where it changed.",
    ) { report ->
        report.entries.filter { it.risk != Risk.TOO_NEW }.map { entry ->
            val symbol = entry.reference.display()
            val (message, fix) = when (entry.risk) {
                Risk.REMOVED -> "$symbol is missing on ${report.anchors.last()}." to
                    "Replace it; servers on ${report.anchors.last()} cannot run it."

                Risk.UNVERIFIED ->
                    "$symbol is missing on the anchor below api-version ${report.apiVersion}; " +
                        "whether ${report.apiVersion} has it was not checked." to
                        "Check it on a ${report.apiVersion} server, or raise apiVersion to ${report.claimed.firstOrNull()}."

                else ->
                    "$symbol is experimental on a claimed anchor." to
                        "Expect it to change between Paper versions; isolate it behind one class."
            }
            Finding("SD008", Severity.WARNING, "$message Used by ${entry.usedBy.joinToString()}.", fix)
        }
    }

    /** Both checks, in id order. */
    public fun catalogue(): List<DoctorCheck<CompatibilityReport>> = listOf(API_VERSION_TOO_LOW, API_AT_RISK)

    /** Every finding for [report]. */
    public fun run(report: CompatibilityReport): List<Finding> = catalogue().flatMap { it.run(report) }

    private fun check(id: String, name: String, summary: String, body: (CompatibilityReport) -> List<Finding>) =
        object : DoctorCheck<CompatibilityReport> {
            override val id = id
            override val name = name
            override val summary = summary

            override fun run(facts: CompatibilityReport) = body(facts)
        }
}
