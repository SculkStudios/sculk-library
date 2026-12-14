package studio.sculk.velocity.runtime

import java.io.IOException
import java.nio.file.Path
import java.util.Properties
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * The Sculk version a dependent plugin was built against, which the Sculk Gradle plugin writes into its jar
 * under packaging `VELOCITY_RUNTIME`, and whether this runtime can serve it.
 */
internal object RuntimeRequirement {
    // Written by sculk-tooling-core (PluginLayout.VELOCITY_RUNTIME_REQUIREMENT); the two must name the same entry.
    const val ENTRY = "META-INF/sculk/velocity-runtime.properties"
    const val KEY = "sculk"

    private val NUMBERS = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?""")

    /** The version [jar] says it was built against; null when it says nothing or cannot be read. */
    fun read(jar: Path): String? = try {
        ZipFile(jar.toFile()).use { zip ->
            val entry = zip.getEntry(ENTRY) ?: return null
            zip.getInputStream(entry).use { input -> Properties().apply { load(input) }.getProperty(KEY)?.trim() }
        }
    } catch (_: ZipException) {
        null
    } catch (_: IOException) {
        null
    }

    /**
     * Why the runtime at [provided] cannot serve [plugin], built against [required]: another major version, or a
     * newer release whose API the runtime lacks. Null when it can, or when either version is not `major.minor[.patch]`.
     */
    fun problem(plugin: String, required: String, provided: String): String? {
        val needed = numeric(required) ?: return null
        val present = numeric(provided) ?: return null
        return when {
            needed[0] != present[0] ->
                "$plugin was built against Sculk $required, but this proxy's sculk plugin is $provided; " +
                    "Sculk is binary compatible only within one major version. Install sculk-velocity-runtime $required."

            compare(needed, present) > 0 ->
                "$plugin needs Sculk $required or newer, but this proxy's sculk plugin is $provided. " +
                    "Update sculk-velocity-runtime to $required or newer."

            else -> null
        }
    }

    private fun numeric(version: String): List<Int>? = NUMBERS.find(version)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: 0 }

    private fun compare(left: List<Int>, right: List<Int>): Int =
        left.zip(right).map { (a, b) -> a.compareTo(b) }.firstOrNull { it != 0 } ?: 0
}
