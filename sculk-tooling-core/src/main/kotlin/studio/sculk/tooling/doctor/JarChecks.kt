package studio.sculk.tooling.doctor

import org.objectweb.asm.Opcodes
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.io.File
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

    override fun run(facts: PluginJar): List<Finding> = run(facts, null)

    /** Uses the plugin's [original] jar to expand kept-name wildcards and identify required class files. */
    public fun run(facts: PluginJar, original: File?): List<Finding> = try {
        val messages = if (check is JarChecks.KeptNames) check.check(facts, original) else check.check(facts)
        messages.map { Finding(id, severity, it, fix) }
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
    @JvmOverloads
    public fun forbiddenPackages(prefixes: Collection<String>, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "forbidden-package",
        "Remove the dependency that brings it, or give it compileOnly scope.",
        ForbiddenPackages(prefixes.map(PluginJar::asPath).sorted(), includeVersioned),
    )

    /** No class's constant pool holds a string containing any of [values]. */
    @JvmOverloads
    public fun forbiddenStrings(
        values: Collection<String>,
        includeVersioned: Boolean = false,
        includeResources: Boolean = false,
    ): PluginJarCheck = builtIn(
        "forbidden-string",
        if (includeResources) "Remove the string from the plugin jar." else "Remove the string from the plugin's classes.",
        Strings(values.sorted(), required = false, includeVersioned, includeResources),
    )

    /** Some class's constant pool holds a string containing each of [values]; obfuscation never folds or strips them. */
    @JvmOverloads
    public fun requiredStrings(
        values: Collection<String>,
        includeVersioned: Boolean = false,
        includeResources: Boolean = false,
    ): PluginJarCheck = builtIn(
        "required-string",
        "Keep the string as a literal in the plugin's code; a marketplace replaces it in the uploaded jar.",
        Strings(values.sorted(), required = true, includeVersioned, includeResources),
    )

    /** For each pair, entries lie under the relocated package and none under the original one. */
    @JvmOverloads
    public fun relocated(relocations: Map<String, String>, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "relocated",
        "Relocate the package while shading; the Sculk plugin relocates Sculk, Kotlin and kotlinx under SHADE.",
        Relocated(relocations.toSortedMap(), includeVersioned),
    )

    /** No class is newer than the class-file major version [major] (65 is Java 21). */
    @JvmOverloads
    public fun maxClassVersion(major: Int, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "class-version",
        "Compile for an older Java (options.release / jvmTarget), or leave out the library that is newer.",
        MaxClassVersion(major, includeVersioned),
    )

    /** Every plugin metadata file in the jar declares the version [expected]. */
    public fun metadataVersion(expected: String): PluginJarCheck = builtIn(
        "metadata-version",
        "Let the Sculk plugin write the metadata from sculk { pluginVersion }, and remove any hand-written copy from resources.",
        MetadataVersion(expected),
    )

    /** No plugin metadata file declares or names any of [previous], the versions released before this build. */
    public fun metadataVersionNot(previous: Collection<String>): PluginJarCheck = builtIn(
        "stale-metadata-version",
        "Let the Sculk plugin write the metadata from sculk { pluginVersion }, and remove the old version from resources.",
        MetadataVersionNot(previous.sorted()),
    )

    /**
     * Each of [classes] is in the jar under its own binary name, and each Bukkit event among them that is not abstract
     * keeps its static `getHandlerList()`. A name ending in `.*` stands for every class in that package and below,
     * of which there must be at least one. With [includeVersioned], every selected class file in the original
     * jar must survive at its own path, including the base class and each override.
     */
    @JvmOverloads
    public fun keptNames(classes: Collection<String>, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "kept-name",
        "Keep the class from obfuscation with its name and, for an event, its getHandlerList method (sculk { obfuscate { keep() } }).",
        KeptNames(classes.map { it.replace('/', '.') }.sorted(), includeVersioned),
    )

    /** No class lies under any of [packages], which obfuscation must have renamed: proof that it ran. */
    @JvmOverloads
    public fun renamed(packages: Collection<String>, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "renamed",
        "Obfuscate the jar, and keep only what must keep its name out of these packages.",
        Renamed(packages.map(::dotted).sorted(), includeVersioned),
    )

    /** Every class lies under one of [prefixes]: the plugin's own packages and the shaded ones it allows. */
    @JvmOverloads
    public fun onlyPackages(prefixes: Collection<String>, includeVersioned: Boolean = false): PluginJarCheck = builtIn(
        "unexpected-package",
        "Remove the dependency that brings the classes, give it compileOnly scope, or allow its package in onlyPackages.",
        OnlyPackages(prefixes.map(::dotted).sorted(), includeVersioned),
    )

    private fun dotted(prefix: String) = prefix.replace('/', '.').trimEnd('.')

    private fun builtIn(name: String, fix: String, check: JarCheck) = PluginJarCheck("$NAMESPACE:$name", Severity.ERROR, fix, check)

    private class ForbiddenPackages(private val prefixes: List<String>, private val includeVersioned: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> = prefixes.mapNotNull { prefix ->
            val found = jar.entries.filter { it.startsWith(prefix) || (includeVersioned && jar.logicalPath(it).startsWith(prefix)) }
            if (found.isEmpty()) {
                null
            } else {
                "The jar carries ${found.size} entries under $prefix, such as ${found.first()}."
            }
        }
    }

    private class Strings(
        private val values: List<String>,
        private val required: Boolean,
        private val includeVersioned: Boolean,
        private val includeResources: Boolean,
    ) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val holders = values.associateWith { mutableListOf<String>() }
            for (file in jar.classes(includeVersioned, descriptors = includeVersioned)) {
                val strings = file.strings()
                holders.forEach { (value, found) -> if (strings.any { value in it }) found += file.toString() }
            }
            if (includeResources) {
                for (entry in jar.entries) {
                    if (entry.endsWith(".class")) continue
                    val text = jar.text(entry).orEmpty()
                    holders.forEach { (value, found) -> if (value in text) found += entry }
                }
            }
            val what = if (includeResources) "entry" else "class"
            return if (required) {
                holders.filterValues { it.isEmpty() }.keys.map { "No $what holds the string '$it'." }
            } else {
                holders.filterValues { it.isNotEmpty() }.map { (value, classes) -> "${classes.joinToString()} hold the string '$value'." }
            }
        }
    }

    private class Relocated(private val relocations: Map<String, String>, private val includeVersioned: Boolean) : JarCheck {
        private fun contains(jar: PluginJar, name: String): Boolean {
            val path = PluginJar.asPath(name)
            return jar.hasPackage(name) || (includeVersioned && jar.entries.any { jar.logicalPath(it).startsWith(path) })
        }

        override fun check(jar: PluginJar): List<String> = relocations.flatMap { (from, to) ->
            buildList {
                if (!contains(jar, to)) add("Nothing lies under $to, where $from should be relocated.")
                if (contains(jar, from)) add("$from is still in the jar unrelocated.")
            }
        }
    }

    private class MaxClassVersion(private val major: Int, private val includeVersioned: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val newer = jar.classes(includeVersioned, descriptors = includeVersioned)
                .filter { (it.majorVersion() ?: 0) > major }.toList()
            return if (newer.isEmpty()) {
                emptyList()
            } else {
                listOf("${newer.size} classes are newer than class-file version $major, such as ${newer.first()}.")
            }
        }
    }

    private class MetadataVersion(private val expected: String) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            if (jar.metadataFiles.isEmpty()) return listOf("The jar carries no plugin.yml, paper-plugin.yml or velocity-plugin.json.")
            // Every file, since a jar for Paper and Spigot carries paper-plugin.yml and plugin.yml and either may go stale.
            return jar.metadataFiles.filter { it.version != expected }
                .map { "${it.file} declares version ${it.version}, but the build is version $expected." }
        }
    }

    private class MetadataVersionNot(private val previous: List<String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            if (jar.metadataFiles.isEmpty()) return listOf("The jar carries no plugin.yml, paper-plugin.yml or velocity-plugin.json.")
            return jar.metadataFiles.flatMap { metadata ->
                val text = jar.text(metadata.file).orEmpty()
                previous.filter { version -> metadata.version == version || mentions(text, version) }
                    .map { version -> "${metadata.file} still names $version, a version released before this build." }
            }
        }

        // Allow the release prefix and qualifier, but never find 1.2 inside 1.2.1 or 11.2.
        private fun mentions(text: String, version: String) =
            Regex("""(?<![\w.-])[vV]?${Regex.escape(version)}(?!\w|\.\w)""").containsMatchIn(text)
    }

    internal class KeptNames(private val names: List<String>, private val includeVersioned: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> = check(jar, null)

        fun check(jar: PluginJar, original: File?): List<String> {
            val files = jar.classes(includeVersioned).groupBy { it.name }
            val originals by lazy {
                original?.let { file -> PluginJar.read(file).classes(includeVersioned).groupBy({ it.name }, { it.path }).toSortedMap() }
            }
            return names.flatMap { name ->
                val classes = if (name.endsWith(".*")) {
                    (originals?.keys ?: files.keys).filter { it.startsWith(name.dropLast(1)) }
                } else {
                    listOf(name)
                }
                if (classes.isEmpty()) {
                    listOf("No class lies under ${name.removeSuffix(".*")} under its name.")
                } else {
                    classes.flatMap { kept ->
                        val expected = if (includeVersioned) originals?.get(kept).orEmpty() else emptyList()
                        val actual = files[kept].orEmpty()
                        if (expected.isEmpty() && actual.isEmpty()) {
                            listOf("$kept is not in the jar under its name.")
                        } else {
                            val missing = expected.filterNot { it in jar.entries }
                            missing.map { "Missing kept class file $it." } + actual.mapNotNull { handlerListProblem(jar, it) }
                        }
                    }
                }
            }
        }

        private fun handlerListProblem(jar: PluginJar, file: JarClass): String? {
            val header = file.header() ?: return null
            if (header.access and Opcodes.ACC_ABSTRACT != 0 || !isEvent(jar, header, file.release)) return null
            val kept = header.methods.any { (method, descriptor, access) ->
                method == "getHandlerList" && descriptor == HANDLER_LIST && access and Opcodes.ACC_STATIC != 0
            }
            return if (kept) null else "$file is a Bukkit event without a static getHandlerList(), so no listener can register for it."
        }

        // An event extends a server event class, perhaps through the plugin's own abstract events.
        private fun isEvent(jar: PluginJar, header: ClassHeader, release: Int): Boolean {
            var parent = header.superName
            repeat(MAX_DEPTH) {
                val current = parent ?: return false
                if (EVENT_PACKAGES.any { current.startsWith(it) }) return true
                parent = jar.header(current, release)?.superName ?: return false
            }
            return false
        }

        private companion object {
            const val HANDLER_LIST = "()Lorg/bukkit/event/HandlerList;"
            const val MAX_DEPTH = 32
            val EVENT_PACKAGES = listOf("org.bukkit.event.", "io.papermc.paper.event.", "com.destroystokyo.paper.event.")
        }
    }

    private class Renamed(private val packages: List<String>, private val includeVersioned: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> = packages.mapNotNull { name ->
            val left = jar.classes(includeVersioned).filter { it.name.startsWith("$name.") }.toList()
            if (left.isEmpty()) null else "${left.size} classes are still under $name, such as ${left.first()}."
        }
    }

    private class OnlyPackages(private val prefixes: List<String>, private val includeVersioned: Boolean) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val outside = jar.classes(includeVersioned).filter { file -> prefixes.none { file.name.startsWith("$it.") } }.toList()
            if (outside.isEmpty()) return emptyList()
            val packages = outside.map { it.name.substringBeforeLast('.', "the default package") }.distinct()
            val shown = packages.take(SHOWN).joinToString() + if (packages.size > SHOWN) " and ${packages.size - SHOWN} more" else ""
            return listOf("${outside.size} classes lie outside the allowed packages, in $shown, such as ${outside.first()}.")
        }

        private companion object {
            const val SHOWN = 5
        }
    }
}
