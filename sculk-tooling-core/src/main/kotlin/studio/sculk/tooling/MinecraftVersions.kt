package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal

/** Reads `api-version` values and Paper API artifact versions, and maps them to the Java a server needs. */
@SculkInternal
public object MinecraftVersions {
    /** The oldest Paper Sculk supports (COMPATIBILITY.md). */
    public const val SCULK_FLOOR: String = "1.21.4"

    // 1.13 to 1.21.x, with a patch only honoured from 1.20.5; 26.1 onward use year.drop numbers.
    private val API_VERSION = Regex("""^(1\.(1[3-9]|2\d)(\.\d+)?|[2-9]\d\.\d+(\.\d+)?)$""")

    /** Whether [value] is a well-formed `api-version`. */
    public fun isApiVersion(value: String): Boolean = API_VERSION.matches(value)

    /**
     * The Minecraft version a Paper API artifact version targets: `1.21.4-R0.1-SNAPSHOT` and its timestamped
     * snapshots are `1.21.4`, `26.3.build.273-stable` is `26.3`. Null when the version follows neither scheme.
     */
    public fun minecraftOfPaperApi(artifactVersion: String): String? {
        val head = artifactVersion.substringBefore('-').substringBefore(".build")
        return head.takeIf { isApiVersion(it) }
    }

    /**
     * Compares dotted versions numerically: `1.21.11` is newer than `1.21.4`, and `26.1` than both. A
     * pre-release suffix is ignored, so the `26.4-rc-2` anchor counts as `26.4`.
     */
    public fun compare(left: String, right: String): Int {
        val a = left.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val b = right.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(index) { 0 } - b.getOrElse(index) { 0 }
            if (difference != 0) return difference
        }
        return 0
    }

    /**
     * The oldest Java a server running this plugin can have: Paper 26.x and Velocity 4 need Java 25,
     * Paper 1.21.x runs on Java 21.
     */
    public fun minimumJava(flavour: PluginFlavour, apiVersion: String?): Int = when {
        flavour == PluginFlavour.VELOCITY -> JAVA_25
        apiVersion != null && isApiVersion(apiVersion) && compare(apiVersion, "26") >= 0 -> JAVA_25
        else -> JAVA_21
    }

    private const val JAVA_21 = 21
    private const val JAVA_25 = 25
}
