import org.cyclonedx.gradle.CyclonedxAggregateTask
import org.cyclonedx.gradle.CyclonedxDirectTask
import org.cyclonedx.model.ExternalReference
import studio.sculk.gradle.CentralBundleCheck
import studio.sculk.gradle.CheckReleaseReproducible
import studio.sculk.gradle.StripSbomTimestamp
import studio.sculk.gradle.WriteReleaseChecksums
import studio.sculk.gradle.whenAllProjectsEvaluated

// The release as one unit, applied to the root: every project that applies sculk.publish-base goes into one
// Central Portal deployment and one aggregate SBOM, so a failure part-way can never leave half a release on
// Central (docs/research/n-m7-hardening-and-release.md §1.2).
plugins {
    id("org.cyclonedx.bom")
    id("com.gradleup.nmcp.aggregation")
}

val publishedPlugin = "sculk.publish-base"

// A rehearsal may stage a few modules; a release stages them all.
val stagedModules = providers.gradleProperty("sculk.release.modules").map { list -> list.split(',').map(String::trim).toSet() }

nmcpAggregation {
    centralPortal {
        username = providers.gradleProperty("mavenCentralUsername")
        password = providers.gradleProperty("mavenCentralPassword")
        // Nothing becomes public until the deployment is checked and released by hand in the Portal.
        publishingType = "USER_MANAGED"
        publicationName = "sculk-studio ${project.version}"
    }
    // Only names of unpublished projects repeat (:examples and :integration-tests:examples), and those are
    // not in the aggregation; published modules are all named sculk-*.
    allowDuplicateProjectNames = true
}

val bundleComponents = objects.mapProperty<String, Boolean>()

whenAllProjectsEvaluated {
    val published = subprojects.filter { it.pluginManager.hasPlugin(publishedPlugin) }
    val staged = published.filter { module -> stagedModules.orNull?.contains(module.name) ?: true }
    staged.forEach { module ->
        dependencies.add("nmcpAggregation", dependencies.project(mapOf("path" to module.path)))
        module.extensions.getByType<PublishingExtension>().publications.withType<MavenPublication>().forEach { publication ->
            bundleComponents.put(publication.artifactId, publication.name == "maven")
        }
    }
    // An SBOM describes what a consumer receives, so only published modules have one. The plugin makes the
    // aggregate depend on every project's direct task; narrowed here so test projects are never resolved.
    (allprojects - published.toSet()).forEach { other ->
        other.tasks.named<CyclonedxDirectTask>("cyclonedxDirectBom") {
            enabled = false
            skipConfigs = listOf(".*")
        }
    }
    tasks.named("cyclonedxBom") {
        setDependsOn(published.map { it.tasks.named("cyclonedxDirectBom") })
    }
}

tasks.named<CyclonedxAggregateTask>("cyclonedxBom") {
    doLast(StripSbomTimestamp)
    componentName = "sculk-studio"
    includeBomSerialNumber = false
    includeBuildSystem = false
    externalReferences = listOf(
        ExternalReference().apply {
            type = ExternalReference.Type.VCS
            url = "https://github.com/SculkStudios/sculk-library"
        },
    )
}

val centralBundle = tasks.named<Zip>("nmcpZipAggregation").flatMap { it.archiveFile }
val isSnapshot = project.version.toString().endsWith("-SNAPSHOT")

val verifyCentralBundle = tasks.register<CentralBundleCheck>("verifyCentralBundle") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Checks the Central Portal bundle: components, POM metadata, sources, javadoc, SBOMs, checksums and signatures."
    bundle = centralBundle
    components = bundleComponents
    requireSignatures = !isSnapshot || providers.gradleProperty("signingInMemoryKey").isPresent
    report = layout.buildDirectory.file("reports/central-bundle.txt")
}

// Nothing reaches the Portal that the check above has not passed.
tasks.named { it == "nmcpPublishAggregationToCentralPortal" }.configureEach {
    dependsOn(verifyCentralBundle)
}

val writeReleaseChecksums = tasks.register<WriteReleaseChecksums>("writeReleaseChecksums") {
    group = PublishingPlugin.PUBLISH_TASK_GROUP
    description = "Writes the SHA-256 of every file in the Central bundle except signatures."
    bundle = centralBundle
    checksums = layout.buildDirectory.file("release/checksums.txt")
}

tasks.register<CheckReleaseReproducible>("checkReleaseReproducible") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Compares this build's release checksums with -Psculk.release.reference from a build in another directory."
    checksums = writeReleaseChecksums.flatMap { it.checksums }
    reference = layout.file(providers.gradleProperty("sculk.release.reference").map { file(it) })
}
