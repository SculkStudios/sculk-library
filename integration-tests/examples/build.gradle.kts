import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":integration-tests:bot-driver"))
}

val examples = listOf("economy", "hud", "shop", "staff").map { name ->
    project(":examples:$name").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
}

// The examples run together on every server the matrix pins, Canvas included, with a real client.
registerServerSuite(
    "verifyExamples",
    "Runs the example plugins on every server in the matrix and checks them the way an operator would.",
    serverMatrix().all,
    runPrefix = "examples",
    firstPort = 25661,
    resultsPath = "plugins/SculkExampleCheck/results.properties",
    client = true,
    otherPlugins = examples,
    required = listOf(
        "economy-enabled",
        "reset-asks-for-confirmation",
        "hud-shows-on-join",
        "hud-turns-off-and-on",
        "shop-sells-for-emeralds",
        "trader-offers-its-trades",
        "staff-freezes-and-notes",
        "staff-removes-with-a-reason",
    ),
)
