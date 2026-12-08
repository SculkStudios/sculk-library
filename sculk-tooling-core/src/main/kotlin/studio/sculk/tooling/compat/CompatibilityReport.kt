package studio.sculk.tooling.compat

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.JsonText
import studio.sculk.tooling.MinecraftVersions

/** How a referenced Paper API symbol fares on one anchor. */
@SculkInternal
public enum class AnchorStatus { PRESENT, EXPERIMENTAL, MISSING }

/** Why a reference is in the report. */
@SculkInternal
public enum class Risk {
    /** Missing on an anchor the plugin claims and present on a newer one: the `api-version` is too low. */
    TOO_NEW,

    /** Missing on the newest anchor: Paper removed it, and the plugin fails there. */
    REMOVED,

    /** Missing on the anchor below a non-anchor `api-version` and present on the next: whether that version has it is unknown. */
    UNVERIFIED,

    /** Experimental on an anchor the plugin claims: it may change or go without a deprecation cycle. */
    EXPERIMENTAL,
}

/** One Paper API symbol the plugin reaches that is not plainly available on every anchor it claims. */
@SculkInternal
public data class CompatibilityEntry(
    val reference: ApiReference,
    val risk: Risk,
    /** Status per anchor, in [CompatibilityReport.anchors] order. */
    val statuses: List<AnchorStatus>,
    /** For [Risk.TOO_NEW], the oldest anchor from which the plugin could claim support. */
    val requiredAnchor: String?,
    /** The plugin's classes that make the reference, dotted. */
    val usedBy: Set<String>,
)

/** The compatibility of one plugin's compiled code with every pinned Paper anchor. */
@SculkInternal
public class CompatibilityReport(
    /** The plugin's `api-version`. */
    public val apiVersion: String,
    /** Every anchor of the index, oldest first. */
    public val anchors: List<String>,
    /** The anchors the plugin claims: from [apiVersion] to the newest. */
    public val claimed: List<String>,
    /** How many distinct Paper API symbols the plugin reaches. */
    public val referencesChecked: Int,
    public val entries: List<CompatibilityEntry>,
) {
    /** The oldest anchor every [Risk.TOO_NEW] reference needs, or null when there is none. */
    public val requiredAnchor: String? get() =
        entries.mapNotNull { it.requiredAnchor }.maxWithOrNull { a, b -> MinecraftVersions.compare(a, b) }

    /** A report for people: one block per risk, one line per symbol with its per-anchor status and users. */
    public fun toText(): String = buildString {
        append("Sculk compatibility: api-version $apiVersion, $referencesChecked Paper API symbols checked against ")
        append(anchors.joinToString(", ")).append('\n')
        append("  claims: ").append(claimed.joinToString(", ")).append('\n')
        requiredAnchor?.let { append("  api-version must be at least $it for what the plugin uses\n") }
        if (entries.isEmpty()) append("  every symbol is present and stable on every claimed anchor\n")
        Risk.entries.forEach { risk ->
            val group = entries.filter { it.risk == risk }
            if (group.isEmpty()) return@forEach
            append("  ${risk.name} (${group.size})\n")
            group.forEach { entry ->
                append("    ${entry.reference.display()}\n")
                append("      ")
                append(anchors.zip(entry.statuses).joinToString("  ") { (anchor, status) -> "$anchor ${symbol(status)}" })
                append('\n')
                append("      used by ${entry.usedBy.joinToString()}\n")
            }
        }
    }

    /** The same report as JSON, for CI. */
    public fun toJson(): String = buildString {
        append("{\n")
        append("  \"apiVersion\": ${JsonText.string(apiVersion)},\n")
        append("  \"anchors\": [${anchors.joinToString(", ") { JsonText.string(it) }}],\n")
        append("  \"claimed\": [${claimed.joinToString(", ") { JsonText.string(it) }}],\n")
        append("  \"requiredApiVersion\": ${requiredAnchor?.let { JsonText.string(it) } ?: "null"},\n")
        append("  \"referencesChecked\": $referencesChecked,\n")
        append("  \"entries\": [")
        append(
            entries.joinToString(",", "\n", "\n  ") { entry ->
                "    {\"symbol\": ${JsonText.string(
                    entry.reference.display(),
                )}, \"kind\": ${JsonText.string(entry.reference.kind.name)}, " +
                    "\"risk\": ${JsonText.string(entry.risk.name)}, " +
                    "\"requiredApiVersion\": ${entry.requiredAnchor?.let { JsonText.string(it) } ?: "null"}, " +
                    "\"anchors\": {${anchors.zip(entry.statuses).joinToString(", ") { (a, s) ->
                        "${JsonText.string(a)}: ${JsonText.string(s.name)}"
                    }}}, " +
                    "\"usedBy\": [${entry.usedBy.joinToString(", ") { JsonText.string(it) }}]}"
            }.takeIf { entries.isNotEmpty() }.orEmpty(),
        )
        append("]\n}\n")
    }

    private fun symbol(status: AnchorStatus) = when (status) {
        AnchorStatus.PRESENT -> "ok"
        AnchorStatus.EXPERIMENTAL -> "experimental"
        AnchorStatus.MISSING -> "MISSING"
    }

    override fun toString(): String = "CompatibilityReport($apiVersion, ${entries.size} entries)"
}

/**
 * Checks a plugin's references against a [PaperApiIndex]. A member is resolved the way the JVM resolves it,
 * through the owner's supertypes as the compile-time API jar declares them; a supertype that changed between
 * anchors is not modelled. Only symbols in the Paper API jar or the index are checked: Adventure, Brigadier
 * and the JDK are not.
 */
@SculkInternal
public object CompatibilityAnalysis {
    /**
     * The report for [references] (as [ReferenceScanner] returns them) against [index], with the compile-time
     * API from [api]. [ignored] holds class names (`org.bukkit.Foo`), package prefixes ending in `.`
     * (`io.papermc.paper.datacomponent.`) or `Class#member` entries the author has guarded.
     */
    public fun analyse(
        references: Map<ApiReference, Set<String>>,
        api: (String) -> ApiClass?,
        index: PaperApiIndex,
        apiVersion: String,
        ignored: Collection<String> = emptyList(),
    ): CompatibilityReport {
        val anchors = index.anchors
        val claimedFrom = anchors.indexOfFirst { MinecraftVersions.compare(it, apiVersion) >= 0 }.let { if (it < 0) anchors.size else it }
        val uncertainBelow = claimedFrom - 1
        val apiIsAnchor = anchors.any { MinecraftVersions.compare(it, apiVersion) == 0 }
        val paper = references.filterKeys { reference -> api(reference.owner) != null || index.knows(reference.owner) }
            .filterKeys { !isIgnored(it, ignored) }
        val entries = paper.mapNotNull { (reference, usedBy) ->
            val statuses = anchors.indices.map { status(reference, it, api, index) }
            val missing = { i: Int -> statuses[i] == AnchorStatus.MISSING }
            val claimedRange = claimedFrom until anchors.size
            val lastMissingWithLaterPresence = claimedRange.filter { i ->
                missing(i) && (i + 1 until anchors.size).any { !missing(it) }
            }.maxOrNull()
            val risk = when {
                lastMissingWithLaterPresence != null -> Risk.TOO_NEW

                anchors.isNotEmpty() && claimedRange.contains(anchors.lastIndex) && missing(anchors.lastIndex) -> Risk.REMOVED

                !apiIsAnchor && uncertainBelow >= 0 && claimedFrom < anchors.size && missing(uncertainBelow) && !missing(claimedFrom) ->
                    Risk.UNVERIFIED

                claimedRange.any { statuses[it] == AnchorStatus.EXPERIMENTAL } -> Risk.EXPERIMENTAL

                else -> null
            } ?: return@mapNotNull null
            val required = lastMissingWithLaterPresence?.let { anchors[it + 1] }.takeIf { risk == Risk.TOO_NEW }
            CompatibilityEntry(reference, risk, statuses, required, usedBy.toSortedSet())
        }.sortedWith(compareBy({ it.risk.ordinal }, { it.reference.display() }))
        return CompatibilityReport(apiVersion, anchors, anchors.drop(claimedFrom), paper.size, entries)
    }

    private fun isIgnored(reference: ApiReference, ignored: Collection<String>): Boolean {
        val dotted = reference.owner.replace('/', '.')
        return ignored.any { rule ->
            when {
                '#' in rule -> rule == "$dotted#${reference.name}" && reference.kind != ReferenceKind.CLASS
                rule.endsWith(".") -> dotted.startsWith(rule)
                else -> dotted == rule || dotted.startsWith("$rule$")
            }
        }
    }

    private fun classStatus(name: String, anchor: Int, index: PaperApiIndex): AnchorStatus {
        val row = index.classRow(name)
        return when {
            row == null -> AnchorStatus.PRESENT
            !row.present[anchor] -> AnchorStatus.MISSING
            row.experimental[anchor] -> AnchorStatus.EXPERIMENTAL
            else -> AnchorStatus.PRESENT
        }
    }

    private fun status(reference: ApiReference, anchor: Int, api: (String) -> ApiClass?, index: PaperApiIndex): AnchorStatus {
        val owner = classStatus(reference.owner, anchor, index)
        if (reference.kind == ReferenceKind.CLASS || owner == AnchorStatus.MISSING) return owner
        // Walk the owner and its supertypes as the JVM would; the first declaration present on the anchor wins.
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(reference.owner))
        var declaredAnywhere = false
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            if (!seen.add(type)) continue
            val info = api(type)
            val row = when (reference.kind) {
                ReferenceKind.METHOD -> index.methodRow(type, reference.name, reference.descriptor)
                else -> index.fieldRow(type, reference.name)
            }
            val declaredInJar = when (reference.kind) {
                ReferenceKind.METHOD -> info?.methods?.contains(reference.name + reference.descriptor) == true
                else -> info?.fields?.contains(reference.name) == true
            }
            if (row != null || declaredInJar) {
                declaredAnywhere = true
                val classHere = classStatus(type, anchor, index)
                val present = if (row != null) row.present[anchor] else classHere != AnchorStatus.MISSING
                if (present) {
                    val experimental = row?.experimental?.get(anchor) == true || classHere == AnchorStatus.EXPERIMENTAL
                    return if (experimental || owner == AnchorStatus.EXPERIMENTAL) AnchorStatus.EXPERIMENTAL else AnchorStatus.PRESENT
                }
            }
            info?.supertypes?.let(queue::addAll)
        }
        // Declared outside the API jars (java.lang.Object, Adventure): not this index's to judge.
        return if (declaredAnywhere) AnchorStatus.MISSING else owner
    }
}
