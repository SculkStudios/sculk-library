package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.io.Serializable

/**
 * A check a plugin adds to the build-time Doctor, run over the finished jar after shading and obfuscation. It is
 * serialised with the build's configuration, so it must not capture the build script or the project.
 */
@SculkExperimental
public fun interface JarCheck : Serializable {
    /** One message per problem found in [jar]; empty when the jar passes. */
    public fun check(jar: PluginJar): List<String>
}

/**
 * A [JarCheck] in the Doctor catalogue under the namespaced [id] (`daisyvotes:no-bundled-nuvotifier`): each message
 * it returns becomes a finding of [severity] with [fix]. A check that throws reports one error finding naming the
 * exception instead of stopping the Doctor.
 */
@SculkInternal
public class PluginJarCheck(
    override val id: String,
    private val severity: Severity,
    private val fix: String,
    private val check: JarCheck,
) : DoctorCheck<PluginJar>,
    Serializable {
    override val name: String get() = id.substringAfter(':')
    override val summary: String get() = fix
    override val docsUrl: String get() = ""

    override fun run(facts: PluginJar): List<Finding> = try {
        check.check(facts).map { Finding(id, severity, it, fix) }
    } catch (failure: RuntimeException) {
        listOf(Finding(id, Severity.ERROR, "The check threw $failure.", "Fix the check in sculk { doctor { } }; it must not throw."))
    }
}

/** The built-in jar checks plugins switch on in `sculk { doctor { } }`, and the rules custom check ids follow. */
@SculkInternal
public object JarChecks {
    /** The namespace of the built-in checks; a plugin's own checks use another. */
    public const val NAMESPACE: String = "sculk"

    private val ID = Regex("[a-z0-9][a-z0-9_.-]*:[a-z0-9][a-z0-9_.-]*")

    /** Why [id] cannot name a plugin's own check, or null when it can. */
    public fun idProblem(id: String): String? = when {
        !ID.matches(id) -> "'$id' is not a namespaced check id such as myplugin:no-bundled-votifier (lower case, one ':')."
        id.substringBefore(':') == NAMESPACE -> "'$id' uses the namespace '$NAMESPACE', which Sculk's own checks use."
        else -> null
    }

    /** No entry lies under any of [prefixes], given as packages or paths. */
    public fun forbiddenPackages(prefixes: Collection<String>): PluginJarCheck = builtIn(
        "forbidden-package",
        "Remove the dependency that brings it, or give it compileOnly scope.",
        ForbiddenPackages(prefixes.map(PluginJar::asPath).sorted()),
    )

    /** No class's constant pool holds a string containing any of [values]. */
    public fun forbiddenStrings(values: Collection<String>): PluginJarCheck = builtIn(
        "forbidden-string",
        "Remove the string from the plugin's classes.",
        Strings(values.sorted(), required = false),
    )

    /** Some class's constant pool holds a string containing each of [values]; obfuscation never folds or strips them. */
    public fun requiredStrings(values: Collection<String>): PluginJarCheck = builtIn(
        "required-string",
        "Keep the string as a literal in the plugin's code; a marketplace replaces it in the uploaded jar.",
        Strings(values.sorted(), required = true),
    )

    /** For each pair, entries lie under the relocated package and none under the original one. */
    public fun relocated(relocations: Map<String, String>): PluginJarCheck = builtIn(
        "relocated",
        "Relocate the package while shading; the Sculk plugin relocates Sculk, Kotlin and kotlinx under SHADE.",
        Relocated(relocations.toSortedMap()),
    )

    /** No class is newer than the class-file major version [major] (65 is Java 21). */
    public fun maxClassVersion(major: Int): PluginJarCheck = builtIn(
        "class-version",
        "Compile for an older Java (options.release / jvmTarget), or leave out the library that is newer.",
        MaxClassVersion(major),
    )

    /** The plugin metadata declares the version [expected]. */
    public fun metadataVersion(expected: String): PluginJarCheck = builtIn(
        "metadata-version",
        "Let the Sculk plugin write the metadata from sculk { pluginVersion }, and remove any hand-written copy from resources.",
        MetadataVersion(expected),
    )

    private fun builtIn(name: String, fix: String, check: JarCheck) = PluginJarCheck("$NAMESPACE:$name", Severity.ERROR, fix, check)

    private class ForbiddenPackages(private val prefixes: List<String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> = prefixes.mapNotNull { prefix ->
            jar.entries.filter { it.startsWith(prefix) }.takeIf { it.isNotEmpty() }?.let { found ->
                "The jar carries ${found.size} entries under $prefix, such as ${found.first()}."
            }
        }
    }

    private class Strings(private val values: List<String>, private val required: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val holders = values.associateWith { value -> jar.classNames.filter { name -> jar.strings(name).any { value in it } } }
            return if (required) {
                holders.filterValues { it.isEmpty() }.keys.map { "No class holds the string '$it'." }
            } else {
                holders.filterValues { it.isNotEmpty() }.map { (value, classes) -> "${classes.joinToString()} hold the string '$value'." }
            }
        }
    }

    private class Relocated(private val relocations: Map<String, String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> = relocations.flatMap { (from, to) ->
            buildList {
                if (!jar.hasPackage(to)) add("Nothing lies under $to, where $from should be relocated.")
                if (jar.hasPackage(from)) add("$from is still in the jar unrelocated.")
            }
        }
    }

    private class MaxClassVersion(private val major: Int) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val newer = jar.classNames.filter { (jar.classVersion(it) ?: 0) > major }
            return if (newer.isEmpty()) {
                emptyList()
            } else {
                listOf("${newer.size} classes are newer than class-file version $major, such as ${newer.first()}.")
            }
        }
    }

    private class MetadataVersion(private val expected: String) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val metadata = jar.metadata ?: return listOf("The jar carries no plugin.yml, paper-plugin.yml or velocity-plugin.json.")
            return if (metadata.version == expected) {
                emptyList()
            } else {
                listOf("${metadata.file} declares version ${metadata.version}, but the build is version $expected.")
            }
        }
    }
}
