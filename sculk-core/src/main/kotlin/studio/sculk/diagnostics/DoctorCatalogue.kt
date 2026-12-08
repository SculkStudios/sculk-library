package studio.sculk.diagnostics

import studio.sculk.annotation.SculkExperimental

/**
 * How bad a Doctor finding is. Only [ERROR] fails a build or is logged at startup as a problem.
 *
 * Shared by the build-time Doctor (`sculk-tooling-core`) and the runtime one (`sculk-doctor`), so a
 * report reads the same wherever it was produced.
 */
@SculkExperimental
public enum class Severity { INFO, WARNING, ERROR }

/** One problem a Doctor check found, with the one-line change that fixes it. */
@SculkExperimental
public data class Finding(val checkId: String, val severity: Severity, val message: String, val fix: String)

/**
 * One entry of the Doctor catalogue, run over facts of type [F]: build facts for the Gradle and Maven
 * plugins, facts read from a live server for `/sculk doctor`. Ids are unique across both (see [DoctorCatalogue]).
 */
@SculkExperimental
public interface DoctorCheck<in F> {
    /** A stable id such as `SD001`, quoted in reports and in the documentation. */
    public val id: String

    /** A short kebab-case name. */
    public val name: String

    /** What the check protects against, in one sentence. */
    public val summary: String

    /** The documentation page section that explains this check and its fixes. */
    public val docsUrl: String get() = DoctorCatalogue.docsUrl(id)

    /** The findings for [facts]; empty when the check passes. Never throws for facts it cannot judge. */
    public fun run(facts: F): List<Finding>
}

/** The id scheme every Doctor check follows. */
@SculkExperimental
public object DoctorCatalogue {
    /** The guide every check links to; each id is an anchor on it. */
    public const val DOCS: String = "https://docs.sculk.studio/guides/doctor/"

    private val ID = Regex("SD[0-9]{3}")

    /**
     * Whether [id] is a well-formed check id. `SD0xx` are build-time checks, `SD1xx` runtime checks;
     * a new check takes the next free id in its range and an id is never reused.
     */
    public fun isValidId(id: String): Boolean = ID.matches(id)

    /** Whether [id] belongs to a runtime check, which only a live server can run. */
    public fun isRuntimeId(id: String): Boolean = isValidId(id) && id[2] == '1'

    /** The documentation anchor for [id]. */
    public fun docsUrl(id: String): String = DOCS + "#" + id.lowercase()
}
