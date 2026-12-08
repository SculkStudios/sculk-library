package studio.sculk.gradle

import org.cyclonedx.gradle.BaseCyclonedxTask
import org.gradle.api.Action
import org.gradle.api.Task

/**
 * Removes the generation time the CycloneDX library writes into every SBOM's metadata. The field is
 * optional in the specification and is the only part that differs between two builds of one commit,
 * and the plugin has no switch for it (3.6.1), so without this the published SBOM is not reproducible.
 */
object StripSbomTimestamp : Action<Task> {
    private val JSON = Regex("""\n\s*"timestamp" : "[^"]*",""")
    private val XML = Regex("""\n\s*<timestamp>[^<]*</timestamp>""")

    override fun execute(task: Task) {
        val sbom = task as BaseCyclonedxTask
        listOf(sbom.jsonOutput to JSON, sbom.xmlOutput to XML).forEach { (output, pattern) ->
            val file = output.orNull?.asFile?.takeIf { it.isFile } ?: return@forEach
            file.writeText(file.readText().replaceFirst(pattern, ""))
        }
    }
}
