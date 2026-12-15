package studio.sculk.doctor

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.event.ClickEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.DoctorCatalogue
import studio.sculk.diagnostics.DoctorCheck
import studio.sculk.diagnostics.Finding
import studio.sculk.diagnostics.Severity
import studio.sculk.text.Text
import java.time.Instant

/** The findings of one runtime Doctor run, rendered for a player, a log and a file. Immutable. */
@SculkExperimental
public class DoctorReport(
    /** The plugin that ran the Doctor. */
    public val plugin: String,
    /** The server or proxy, as its brand reads. */
    public val server: String,
    /** The Sculk release the Doctor belongs to. */
    public val sculkVersion: String,
    findings: List<Finding>,
    checks: List<DoctorCheck<*>>,
    public val createdAt: Instant,
) {
    /** Every finding, errors first. */
    public val findings: List<Finding> = findings.sortedByDescending { it.severity }

    /** Every check that ran, in id order. */
    public val checks: List<DoctorCheck<*>> = checks.toList()

    public val errors: Int get() = count(Severity.ERROR)
    public val warnings: Int get() = count(Severity.WARNING)
    public val notes: Int get() = count(Severity.INFO)
    public val hasErrors: Boolean get() = errors > 0

    private fun count(severity: Severity) = findings.count { it.severity == severity }

    private fun nameOf(id: String) = checks.firstOrNull { it.id == id }?.name ?: id

    // A plugin's check may have no page; Sculk's always link their section of the guide.
    private fun docsOf(id: String): String? = checks.firstOrNull { it.id == id }?.let(PluginCheckIds::docsOf)
        ?: DoctorCatalogue.docsUrl(id).takeUnless { PluginCheckIds.isPluginId(id) }

    /** One summary line, then a line per finding and its fix; for a console or a support request. */
    public fun toText(): String = buildString {
        append("Sculk Doctor for $plugin on $server: $errors errors, $warnings warnings, $notes notes, ${checks.size} checks run\n")
        findings.forEach { finding ->
            append("  ${finding.severity.name.padEnd(SEVERITY_WIDTH)} ${finding.checkId} ${nameOf(finding.checkId)}: ${finding.message}\n")
            append("          fix: ${finding.fix}${docsOf(finding.checkId)?.let { " ($it)" }.orEmpty()}\n")
        }
        if (findings.isEmpty()) append("  every check passed\n")
    }

    /** A JSON object with the context, the counts, every check that ran and every finding with its subject and kind. */
    public fun toJson(): String = buildString {
        append("{\n")
        append("  \"plugin\": ${json(plugin)},\n")
        append("  \"server\": ${json(server)},\n")
        append("  \"sculk\": ${json(sculkVersion)},\n")
        append("  \"createdAt\": ${json(createdAt.toString())},\n")
        append("  \"errors\": $errors,\n")
        append("  \"warnings\": $warnings,\n")
        append("  \"notes\": $notes,\n")
        append("  \"checks\": [")
        append(checks.joinToString(", ") { "{\"id\": ${json(it.id)}, \"name\": ${json(it.name)}, \"docs\": ${json(docsOf(it.id))}}" })
        append("],\n")
        append("  \"findings\": [")
        if (findings.isNotEmpty()) {
            append(
                findings.joinToString(",\n", "\n", "\n  ") { finding ->
                    "    {\"id\": ${json(finding.checkId)}, \"name\": ${json(nameOf(finding.checkId))}, " +
                        "\"severity\": ${json(finding.severity.name)}, \"message\": ${json(finding.message)}, " +
                        "\"fix\": ${json(finding.fix)}, \"docs\": ${json(docsOf(finding.checkId))}, " +
                        "\"audience\": ${json(finding.audience.name)}, " +
                        "\"subject\": ${json(finding.subject)}, \"kind\": ${json(finding.kind)}}"
                },
            )
        }
        append("]\n}\n")
    }

    /**
     * The report as chat lines, rendered by [text] from fixed templates. Every value, finding text
     * included, enters as an unparsed placeholder, so nothing a server or plugin reports is read as markup.
     */
    public fun render(text: Text): Component {
        val lines = buildList {
            add(text.render(HEADER, "plugin" to plugin, "server" to server))
            add(
                if (findings.isEmpty()) {
                    text.render(PASSED, "checks" to checks.size)
                } else {
                    text.render(SUMMARY, "errors" to errors, "warnings" to warnings, "notes" to notes, "checks" to checks.size)
                },
            )
            findings.forEach { finding ->
                val badge = text.render(BADGES.getValue(finding.severity))
                add(
                    text.render(
                        FINDING,
                        "badge" to badge,
                        "id" to finding.checkId,
                        "name" to nameOf(finding.checkId),
                        "message" to finding.message,
                    ),
                )
                val docs = docsOf(finding.checkId)?.let { url -> text.render(DOCS).clickEvent(ClickEvent.openUrl(url)) }
                add(
                    if (docs == null) {
                        text.render(FIX_ONLY, "fix" to finding.fix)
                    } else {
                        text.render(FIX, "fix" to finding.fix, "docs" to docs)
                    },
                )
            }
        }
        return Component.join(JoinConfiguration.newlines(), lines)
    }

    override fun toString(): String = "DoctorReport($plugin, errors=$errors, warnings=$warnings, notes=$notes)"

    private companion object {
        const val SEVERITY_WIDTH = 7
        const val HEADER = "<primary>Sculk Doctor</primary> <muted>for <plugin> on <server></muted>"
        const val PASSED = "<success>Every check passed.</success> <muted><checks> checks run</muted>"
        const val SUMMARY = "<danger><errors> errors</danger><muted>,</muted> <warning><warnings> warnings</warning>" +
            "<muted>, <notes> notes, <checks> checks run</muted>"
        const val FINDING = "<badge> <value><id></value> <muted><name></muted> <message>"
        const val FIX = "  <muted>fix:</muted> <fix> <docs>"
        const val FIX_ONLY = "  <muted>fix:</muted> <fix>"
        const val DOCS = "<secondary><underlined>docs</underlined></secondary>"
        val BADGES = mapOf(
            Severity.ERROR to "<danger>ERROR</danger>",
            Severity.WARNING to "<warning>WARN</warning>",
            Severity.INFO to "<muted>NOTE</muted>",
        )

        fun json(value: String?): String = if (value == null) "null" else quoted(value)

        fun quoted(value: String): String = buildString {
            append('"')
            value.forEach { char ->
                when {
                    char == '"' -> append("\\\"")
                    char == '\\' -> append("\\\\")
                    char == '\n' -> append("\\n")
                    char == '\r' -> append("\\r")
                    char == '\t' -> append("\\t")
                    char < ' ' -> append("\\u%04x".format(char.code))
                    else -> append(char)
                }
            }
            append('"')
        }
    }
}
