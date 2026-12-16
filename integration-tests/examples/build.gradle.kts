import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

val guides = configurations.create("guides") { isCanBeConsumed = false }

kotlin {
    sourceSets.main { kotlin.srcDir(guides) }
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    guides(project(path = ":tooling:docs-snippets", configuration = "shop"))
    implementation(project(":integration-tests:bot-driver"))
    implementation(project(":sculk-items"))
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-vault"))
    implementation(project(":sculk-votifier"))
}

evaluationDependsOn(":integration-tests:tutorial")

val examples = (listOf("economy", "hud", "lobby", "shop", "staff").map { ":examples:$it" } + ":integration-tests:tutorial").map { path ->
    project(path).tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
}

// The examples run together on every server the matrix pins, Canvas included, with a real client.
registerServerSuite(
    "verifyExamples",
    "Runs the example plugins and the docs' own code on every server in the matrix and checks them the way an operator would.",
    serverMatrix().all,
    runPrefix = "examples",
    firstPort = 25661,
    resultsPath = "plugins/SculkExampleCheck/results.properties",
    client = true,
    otherPlugins = examples,
    required = listOf(
        "tutorial-saves-a-warp",
        "tutorial-lists-warps-in-a-menu",
        "tutorial-reloads-its-config",
        "tutorial-sidebar-counts-warps",
        "lobby-answers-a-player",
        "guide-sale-with-a-full-inventory-drops-the-item",
        "guide-sale-tells-a-player-who-cannot-pay",
        "guide-points-sale-with-a-full-inventory-drops-the-item",
        "guide-points-sale-tells-a-player-who-cannot-pay",
        "guide-points-refuse-zero-and-less",
        "guide-vote-reward-with-a-full-inventory-drops-the-item",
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
