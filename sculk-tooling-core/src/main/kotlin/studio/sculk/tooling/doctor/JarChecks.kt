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

    /** Expands kept-name wildcards against the plugin's own [original] jar when supplied. */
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
     * of which there must be at least one.
     */
    public fun keptNames(classes: Collection<String>): PluginJarCheck = builtIn(
        "kept-name",
        "Keep the class from obfuscation with its name and, for an event, its getHandlerList method (sculk { obfuscate { keep() } }).",
        KeptNames(classes.map { it.replace('/', '.') }.sorted()),
    )

    /** No class lies under any of [packages], which obfuscation must have renamed: proof that it ran. */
    public fun renamed(packages: Collection<String>): PluginJarCheck = builtIn(
        "renamed",
        "Obfuscate the jar, and keep only what must keep its name out of these packages.",
        Renamed(packages.map(::dotted).sorted()),
    )

    /** Every class lies under one of [prefixes]: the plugin's own packages and the shaded ones it allows. */
    public fun onlyPackages(prefixes: Collection<String>): PluginJarCheck = builtIn(
        "unexpected-package",
        "Remove the dependency that brings the classes, give it compileOnly scope, or allow its package in onlyPackages.",
        OnlyPackages(prefixes.map(::dotted).sorted()),
    )

    private fun dotted(prefix: String) = prefix.replace('/', '.').trimEnd('.')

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

        // A version as a whole token, so 1.2 is not found inside 1.2.1 or 11.2.
        private fun mentions(text: String, version: String) =
            Regex("""(?<![\w.-])[vV]?${Regex.escape(version)}(?!\w|\.\w)""").containsMatchIn(text)
    }

    internal class KeptNames(private val names: List<String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> = check(jar, null)

        fun check(jar: PluginJar, original: File?): List<String> {
            val originals by lazy { original?.let { PluginJar.read(it).classNames } ?: jar.classNames }
            return names.flatMap { name ->
                val classes = if (name.endsWith(".*")) originals.filter { it.startsWith(name.dropLast(1)) } else listOf(name)
                if (classes.isEmpty()) {
                    listOf("No class lies under ${name.removeSuffix(".*")} under its name.")
                } else {
                    classes.mapNotNull {
                        if (it !in jar.classNames) "$it is not in the jar under its name." else handlerListProblem(jar, it)
                    }
                }
            }
        }

        private fun handlerListProblem(jar: PluginJar, name: String): String? {
            val header = jar.header(name) ?: return null
            if (header.access and Opcodes.ACC_ABSTRACT != 0 || !isEvent(jar, header)) return null
            val kept = header.methods.any { (method, descriptor, access) ->
                method == "getHandlerList" && descriptor == HANDLER_LIST && access and Opcodes.ACC_STATIC != 0
            }
            return if (kept) null else "$name is a Bukkit event without a static getHandlerList(), so no listener can register for it."
        }

        // An event extends a server event class, perhaps through the plugin's own abstract events.
        private fun isEvent(jar: PluginJar, header: ClassHeader): Boolean {
            var parent = header.superName
            repeat(MAX_DEPTH) {
                val current = parent ?: return false
                if (EVENT_PACKAGES.any { current.startsWith(it) }) return true
                parent = jar.header(current)?.superName ?: return false
            }
            return false
        }

        private companion object {
            const val HANDLER_LIST = "()Lorg/bukkit/event/HandlerList;"
            const val MAX_DEPTH = 32
            val EVENT_PACKAGES = listOf("org.bukkit.event.", "io.papermc.paper.event.", "com.destroystokyo.paper.event.")
        }
    }

    private class Renamed(private val packages: List<String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> = packages.mapNotNull { name ->
            val left = jar.classNames.filter { it.startsWith("$name.") }
            if (left.isEmpty()) null else "${left.size} classes are still under $name, such as ${left.first()}."
        }
    }

    private class OnlyPackages(private val prefixes: List<String>) : JarCheck {
        override fun check(jar: PluginJar): List<String> {
            val outside = jar.classNames.filter { name -> prefixes.none { name.startsWith("$it.") } }
            if (outside.isEmpty()) return emptyList()
            val packages = outside.map { it.substringBeforeLast('.', "the default package") }.distinct()
            val shown = packages.take(SHOWN).joinToString() + if (packages.size > SHOWN) " and ${packages.size - SHOWN} more" else ""
            return listOf("${outside.size} classes lie outside the allowed packages, in $shown, such as ${outside.first()}.")
        }

        private companion object {
            const val SHOWN = 5
        }
    }
}
