import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-registry"))
    implementation(project(":sculk-loot"))
    implementation(project(":sculk-advancements"))
    implementation(project(":integration-tests:bot-driver"))
}

// The registry event changed from freeze to compose at 1.21.11 and the writable registries differ by
// anchor, so every Paper anchor runs, with Folia and Canvas; a real client sees advancements, loot
// and death messages.
val matrix = serverMatrix()
val runs = (matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    server.label to registerServerRun("registry${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25671 + index, client = true)
}

registerResultsVerification(
    "verifyRegistry",
    "Adds registry content, tags and advancements at bootstrap on every Paper anchor, Folia and Canvas and checks them with a real client.",
    runs,
    resultsPath = "plugins/SculkRegistry/results.properties",
    required = listOf(
        "composed-enchantment",
        "modified-entry",
        "datapack-tag",
        "entry-set",
        "renamed-keys-resolve-on-every-version",
        "a-custom-enchantment-is-applied-and-read-back",
        "vanilla-namespaces-are-refused",
        "tags-hold-custom-entries",
        "banner-patterns-and-paintings-register",
        "an-instrument-is-on-a-horn-or-unsupported",
        "a-trim-is-applied-or-unsupported",
        "a-jukebox-plays-a-custom-song-or-unsupported",
        "loot-is-injected-once-into-a-generated-chest",
        "an-advancement-is-granted-and-seen-by-the-client",
        "a-revoked-advancement-leaves-nothing-behind",
        "a-custom-damage-type-kills-with-its-death-message",
    ),
)
