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

/** Who can act on a finding's fix. */
@SculkExperimental
public enum class FindingAudience { SERVER_OWNER, DEVELOPER }

/**
 * One problem a Doctor check found, with the one-line change that fixes it. [message] and [fix] are English for
 * people; code that sorts or folds findings reads [kind] and [subject] instead, which keep their values when the
 * wording changes.
 */
@SculkExperimental
public data class Finding(
    val checkId: String,
    val severity: Severity,
    val message: String,
    val fix: String,
    /**
     * What the finding is about, such as the integration module `sculk-vault`, a plugin or a jar file; null when it
     * is about the server or the plugin as a whole. Each check's documentation says what its subjects are.
     */
    val subject: String? = null,
    /**
     * What was found, as a stable kebab-case name within the check, such as `integration-absent` for SD107; null for
     * a check that reports one kind only. A view can fold or hide findings by it without reading [message].
     */
    val kind: String? = null,
    /** Who can make this change. Plugin checks default to the server owner. */
    val audience: FindingAudience,
) {
    /** A finding for the server owner, or the developer for a built-in build check. */
    public constructor(
        checkId: String,
        severity: Severity,
        message: String,
        fix: String,
        subject: String? = null,
        kind: String? = null,
    ) : this(
        checkId,
        severity,
        message,
        fix,
        subject,
        kind,
        if (checkId.startsWith("SD0") || checkId.startsWith("sculk:")) FindingAudience.DEVELOPER else FindingAudience.SERVER_OWNER,
    )

    // Preserve both copy and copy$default for plugins compiled before findings had an audience.
    public fun copy(
        checkId: String = this.checkId,
        severity: Severity = this.severity,
        message: String = this.message,
        fix: String = this.fix,
        subject: String? = this.subject,
        kind: String? = this.kind,
    ): Finding = Finding(checkId, severity, message, fix, subject, kind, audience)

    /** A finding with neither subject nor kind, as before they existed. */
    public constructor(checkId: String, severity: Severity, message: String, fix: String) :
        this(checkId, severity, message, fix, null, null)
}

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
