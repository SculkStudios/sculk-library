import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-registry"))
    implementation(project(":sculk-loot"))
    implementation(project(":sculk-advancements"))
    implementation(project(":sculk-entity"))
    implementation(project(":sculk-world"))
    implementation(project(":integration-tests:bot-driver"))
}

// The registry event changed from freeze to compose at 1.21.11 and the writable registries differ by
// anchor, so every Paper anchor runs, with Folia and Canvas; a real client sees advancements, loot
// and death messages.
val matrix = serverMatrix()
registerServerSuite(
    "verifyRegistry",
    "Adds registry content, tags and advancements at bootstrap on every Paper anchor, Folia and Canvas and checks them with a real client.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "registry",
    firstPort = 25671,
    resultsPath = "plugins/SculkRegistry/results.properties",
    client = true,
    required = listOf(
        "composed-enchantment",
        "modified-entry",
        "datapack-tag",
        "entry-set",
        "renamed-keys-resolve-on-every-version",
        "names-parse-leniently",
        "every-legacy-name-resolves",
        "a-custom-enchantment-is-applied-and-read-back",
        "vanilla-namespaces-are-refused",
        "tags-hold-custom-entries",
        "banner-patterns-and-paintings-register",
        "an-instrument-is-on-a-horn-or-unsupported",
        "a-trim-is-applied-or-unsupported",
        "a-jukebox-plays-a-custom-song-or-unsupported",
        "a-custom-mob-variant-is-worn-or-unsupported",
        "custom-sound-variants-are-used-or-unsupported",
        "a-custom-clock-and-timeline-run-or-unsupported",
        "loot-is-injected-once-into-a-generated-chest",
        "an-advancement-is-granted-and-seen-by-the-client",
        "a-revoked-advancement-leaves-nothing-behind",
        "a-custom-damage-type-kills-with-its-death-message",
    ),
)
