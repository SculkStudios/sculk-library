package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import java.security.MessageDigest
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Fails when [bundle] is not a deployment the Central Portal would accept: every component in [components]
 * present and nothing else, a POM with the metadata Central requires, a jar, sources and javadoc for jar
 * packaging, the SBOM where the component carries one, `.md5` and `.sha1` files that match, and, when
 * [requireSignatures] is set, an ASCII-armoured `.asc` beside every file.
 *
 * Central checks the signatures themselves against the key servers; this checks only that they are there.
 */
@CacheableTask
abstract class CentralBundleCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    /** Every artifact id the bundle must contain, mapped to whether it must carry a `cyclonedx` SBOM. */
    @get:Input
    abstract val components: MapProperty<String, Boolean>

    @get:Input
    abstract val requireSignatures: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val entries = ZipFile(bundle.get().asFile).use { zip ->
            zip.entries().asSequence().filterNot { it.isDirectory }.associate { it.name to zip.getInputStream(it).readBytes() }
        }
        val problems = mutableListOf<String>()
        val byDirectory = entries.keys.groupBy { it.substringBeforeLast('/') }
        val found = byDirectory.mapNotNull { (directory, names) ->
            checkComponent(directory, names.map { it.substringAfterLast('/') }.toSet(), entries, problems)
        }.toSet()
        val expected = components.get()
        (expected.keys - found).sorted().forEach { problems += "missing component $it" }
        (found - expected.keys).sorted().forEach { problems += "unexpected component $it" }
        if (problems.isNotEmpty()) {
            throw GradleException("The Central bundle would be rejected:\n" + problems.joinToString("\n") { "  $it" })
        }
        val signed = entries.keys.count { it.endsWith(".asc") }
        report.get().asFile.writeText(
            "ok: ${found.size} components, ${entries.size} files, $signed signatures" +
                (if (requireSignatures.get()) "\n" else ", signatures not required for this unsigned build\n"),
        )
    }

    private fun checkComponent(directory: String, names: Set<String>, entries: Map<String, ByteArray>, problems: MutableList<String>): String? {
        val poms = names.filter { it.endsWith(".pom") }
        if (poms.size != 1) {
            problems += "$directory: expected one POM, found ${poms.size}"
            return null
        }
        val stem = poms.single().removeSuffix(".pom")
        val pom = parse(entries.getValue("$directory/${poms.single()}"))
        val artifactId = pom.path("artifactId")
        val group = pom.path("groupId") ?: pom.path("parent/groupId")
        val version = pom.path("version") ?: pom.path("parent/version")
        val path = "${group?.replace('.', '/')}/$artifactId/$version"
        if (path != directory) problems += "$directory: POM coordinates point at $path"
        REQUIRED_POM_FIELDS.filter { pom.path(it).isNullOrBlank() }.forEach { problems += "$directory: POM has no $it" }

        val required = mutableListOf("$stem.pom")
        if ((pom.path("packaging") ?: "jar") in JAR_PACKAGINGS) required += listOf("$stem.jar", "$stem-sources.jar", "$stem-javadoc.jar")
        if (components.get()[artifactId] == true) required += "$stem-cyclonedx.json"
        required.filterNot { it in names }.forEach { problems += "$directory: missing $it" }

        names.filter { name -> DIGEST_EXTENSIONS.none { name.endsWith(".$it") } && !name.endsWith(".asc") }.forEach { name ->
            val bytes = entries.getValue("$directory/$name")
            CHECKSUMS.forEach { (extension, algorithm) ->
                val recorded = entries["$directory/$name.$extension"]?.decodeToString()?.trim()
                when {
                    recorded == null -> problems += "$directory: missing $name.$extension"
                    recorded != bytes.hex(algorithm) -> problems += "$directory: $name.$extension does not match"
                }
            }
            if (requireSignatures.get()) {
                val signature = entries["$directory/$name.asc"]?.decodeToString()
                if (signature?.startsWith(ARMOURED_SIGNATURE) != true) problems += "$directory: missing or malformed $name.asc"
            }
        }
        return artifactId
    }

    private fun parse(bytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(bytes.inputStream()).documentElement
    }

    private fun Element.path(path: String): String? {
        var current: Element = this
        for (segment in path.split('/')) {
            val next = (0 until current.childNodes.length).map { current.childNodes.item(it) }
                .filterIsInstance<Element>().firstOrNull { it.tagName == segment } ?: return null
            current = next
        }
        return current.textContent.trim()
    }

    private companion object {
        const val ARMOURED_SIGNATURE = "-----BEGIN PGP SIGNATURE-----"
        val JAR_PACKAGINGS = setOf("jar", "maven-plugin")
        val CHECKSUMS = mapOf("md5" to "MD5", "sha1" to "SHA-1")
        val DIGEST_EXTENSIONS = listOf("md5", "sha1", "sha256", "sha512")

        // https://central.sonatype.org/publish/requirements/
        val REQUIRED_POM_FIELDS = listOf(
            "name",
            "description",
            "url",
            "licenses/license/name",
            "developers/developer/name",
            "scm/url",
            "scm/connection",
        )
    }
}

internal fun ByteArray.hex(algorithm: String): String = MessageDigest.getInstance(algorithm).digest(this).joinToString("") { "%02x".format(it) }
