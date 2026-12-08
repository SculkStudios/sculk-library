import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":integration-tests:bot-driver"))
}

// Proves the test client (ADR-0029) joins every server, ViaVersion included, and that its clicks
// reach the server as a player's would.
val matrix = serverMatrix()
registerServerSuite(
    "verifyClient",
    "Joins every Paper anchor, Folia and Canvas with the test client and clicks an inventory.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "client",
    firstPort = 25691,
    resultsPath = "plugins/SculkClient/results.properties",
    client = true,
    required = listOf("client-joins", "window-shows-the-item", "click-reaches-the-server"),
)
