package studio.sculk.doctor

import studio.sculk.annotation.SculkExperimental
import java.util.Properties

/**
 * What this Sculk release was tested against: the server builds and plugin versions `gradle/servers.json`
 * pinned when it was built (COMPATIBILITY.md), and the names of every published module.
 */
@SculkExperimental
public data class TestedAnchors(
    val sculkVersion: String,
    /** Every Paper anchor, oldest first. */
    val paper: List<Anchor>,
    val folia: Anchor,
    val canvas: Anchor,
    val velocity: Anchor,
    /** Plugin name to the version the integration suites ran. */
    val plugins: Map<String, String>,
    /** Every published Sculk module. */
    val modules: List<String>,
) {
    /** One pinned server: its version, build and the Java it ran on. */
    @SculkExperimental
    public data class Anchor(val version: String, val build: Int, val java: Int)

    /**
     * The tested version of [plugin], matched without case. A pin for a variant (`MiniPlaceholders-Java21`)
     * counts for its plugin, and the oldest pin wins, since every pinned build passed. Null when [plugin] is not pinned.
     */
    public fun testedVersionOf(plugin: String): String? = plugins.entries
        .filter { (name, _) -> name.equals(plugin, ignoreCase = true) || name.startsWith("$plugin-", ignoreCase = true) }
        .map { it.value }
        .minWithOrNull(Versions::compare)

    @SculkExperimental
    public companion object {
        private const val RESOURCE = "/studio/sculk/doctor/tested.properties"

        /** The oldest Minecraft version Sculk supports (COMPATIBILITY.md). */
        public const val FLOOR: String = "1.21.4"

        /** The anchors built into this module. */
        public fun bundled(): TestedAnchors = BUNDLED

        private val BUNDLED: TestedAnchors by lazy {
            val properties = Properties()
            val stream = checkNotNull(TestedAnchors::class.java.getResourceAsStream(RESOURCE)) { "$RESOURCE is missing from sculk-doctor." }
            stream.use(properties::load)
            fun value(key: String) = checkNotNull(properties.getProperty(key)) { "$RESOURCE has no $key." }
            fun anchor(text: String): Anchor =
                text.split(':').let { (version, build, java) -> Anchor(version, build.toInt(), java.toInt()) }
            TestedAnchors(
                sculkVersion = value("sculk.version"),
                paper = value("paper").split(',').map(::anchor),
                folia = anchor(value("folia")),
                canvas = anchor(value("canvas")),
                velocity = anchor(value("velocity")),
                plugins = value("plugins").split(',').filter(String::isNotBlank).associate {
                    it.substringBefore('=') to
                        it.substringAfter('=')
                },
                modules = value("modules").split(',').filter(String::isNotBlank),
            )
        }
    }
}

/** Compares the dotted numeric prefixes of free-form plugin and proxy versions. */
internal object Versions {
    private val NUMBERS = Regex("""^\D*(\d+(?:\.\d+)*)""")

    /** The leading `1.2.3` of [version], or null when it starts with no number. */
    fun numeric(version: String): List<Int>? =
        NUMBERS.find(version)?.groupValues?.get(1)?.split('.')?.map { it.toIntOrNull() ?: Int.MAX_VALUE }

    /**
     * Whether [version] has a higher major number than [tested]. An integration is tested from its
     * pinned version up to the next major, where upstreams make their breaking changes.
     */
    fun newerMajor(version: String, tested: String): Boolean {
        val found = numeric(version)?.firstOrNull() ?: return false
        val pinned = numeric(tested)?.firstOrNull() ?: return false
        return found > pinned
    }

    /** The tested range starting at [tested], as a server owner reads it: `5.5.93 up to 6`. */
    fun testedRange(tested: String): String = numeric(tested)?.firstOrNull()?.let { "$tested up to ${it + 1}" } ?: tested

    /** Orders [left] and [right] by their numeric prefixes; versions without one compare equal. */
    fun compare(left: String, right: String): Int {
        val a = numeric(left) ?: return 0
        val b = numeric(right) ?: return 0
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(index) { 0 }.compareTo(b.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        return 0
    }
}
