package studio.sculk.tooling.compat

import studio.sculk.annotation.SculkInternal

/** Per anchor, in [PaperApiIndex.anchors] order, whether a class or member exists and whether it is experimental. */
@SculkInternal
public class AnchorBits(public val present: List<Boolean>, public val experimental: List<Boolean>) {
    override fun equals(other: Any?): Boolean = other is AnchorBits && other.present == present && other.experimental == experimental

    override fun hashCode(): Int = present.hashCode() * 31 + experimental.hashCode()

    override fun toString(): String = "AnchorBits(${bits(present)}, ${bits(experimental)})"

    private fun bits(values: List<Boolean>) = values.joinToString("") { if (it) "1" else "0" }
}

/**
 * What differs in the Paper API across the anchors Sculk pins (`gradle/servers.json`), as `scanPaperApi` in
 * `tooling/compatibility` writes it: every public class not on every anchor or experimental on one, and every
 * public member whose presence differs from its class's or that is experimental on one. A class or member
 * absent from the index is on every anchor its class is on, and never experimental.
 *
 * Names are JVM internal names (`org/bukkit/Bukkit`); a method is keyed by name and descriptor, a field by name.
 */
@SculkInternal
public class PaperApiIndex private constructor(
    /** The anchors, oldest first, such as `1.21.4` and `26.3`. */
    public val anchors: List<String>,
    private val classes: Map<String, AnchorBits>,
    private val members: Map<String, AnchorBits>,
) {
    /** The row for the class [internalName], or null when it is on every anchor and never experimental. */
    public fun classRow(internalName: String): AnchorBits? = classes[internalName]

    /** The row for the method [name] with [descriptor] declared in [owner], or null when it matches its class. */
    public fun methodRow(owner: String, name: String, descriptor: String): AnchorBits? = members["$owner#$name$descriptor"]

    /** The row for the field [name] declared in [owner], or null when it matches its class. */
    public fun fieldRow(owner: String, name: String): AnchorBits? = members["$owner#$name"]

    /** Whether the index names [internalName] or any of its members. */
    public fun knows(internalName: String): Boolean = internalName in classes || internalName in owners

    private val owners: Set<String> by lazy { members.keys.mapTo(HashSet()) { it.substringBefore('#') } }

    override fun toString(): String = "PaperApiIndex(${anchors.joinToString()}, ${classes.size} classes, ${members.size} members)"

    @SculkInternal
    public companion object {
        private const val RESOURCE = "/studio/sculk/tooling/compat/paper-api-index.tsv"

        /** The index this Sculk release was built with; throws [IllegalStateException] if the jar lacks it. */
        public fun bundled(): PaperApiIndex {
            val stream = PaperApiIndex::class.java.getResourceAsStream(RESOURCE)
                ?: error("$RESOURCE is missing from sculk-tooling-core.")
            return parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }

        /** Parses the index text; a malformed line throws [IllegalArgumentException] naming it. */
        public fun parse(text: String): PaperApiIndex {
            var anchors: List<String>? = null
            val classes = HashMap<String, AnchorBits>()
            val members = HashMap<String, AnchorBits>()
            text.lineSequence().forEachIndexed { number, line ->
                if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
                val cells = line.split('\t')
                fun bits(cell: String): List<Boolean> {
                    val size = anchors?.size ?: throw IllegalArgumentException("Line ${number + 1}: a row before the anchors line.")
                    require(cell.length == size && cell.all { it == '0' || it == '1' }) { "Line ${number + 1}: '$cell' is not $size bits." }
                    return cell.map { it == '1' }
                }
                when (cells[0]) {
                    "anchors" -> anchors = cells.drop(1)

                    "C" -> {
                        require(cells.size == 4) { "Line ${number + 1}: a class row has 4 cells." }
                        classes[cells[1]] = AnchorBits(bits(cells[2]), bits(cells[3]))
                    }

                    "M", "F" -> {
                        require(cells.size == 6) { "Line ${number + 1}: a member row has 6 cells." }
                        val key = if (cells[0] == "M") "${cells[1]}#${cells[2]}${cells[3]}" else "${cells[1]}#${cells[2]}"
                        members[key] = AnchorBits(bits(cells[4]), bits(cells[5]))
                    }

                    else -> throw IllegalArgumentException("Line ${number + 1}: unknown row '${cells[0]}'.")
                }
            }
            return PaperApiIndex(anchors ?: throw IllegalArgumentException("The index has no anchors line."), classes, members)
        }
    }
}
