import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
    kotlin("plugin.serialization")
}

dependencies {
    implementation(project(":sculk-config-admin"))
    implementation(project(":integration-tests:bot-driver"))
}

// The editor is a dialog from 1.21.7 and a menu before; a real client uses both.
val matrix = serverMatrix()
registerServerSuite(
    "verifyConfigAdmin",
    "Edits a configuration in game with a real client on every Paper anchor, Folia and Canvas.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "configAdmin",
    firstPort = 25731,
    resultsPath = "plugins/SculkConfigAdmin/results.properties",
    client = true,
    required = listOf(
        "editor-saves-changes",
        "invalid-changes-are-refused",
        "list-entries-are-edited",
        "an-empty-list-or-map-opens-the-menu",
        "a-dialog-alone-refuses-an-empty-list",
        "a-setting-is-no-section-to-open",
        "a-broken-item-for-an-absent-path-is-passed-over",
    ),
)
