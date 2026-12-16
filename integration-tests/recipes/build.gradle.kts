import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-recipes"))
}

// Trim recipes and brewing changed between versions, so every Paper anchor runs, with Folia and Canvas.
val matrix = serverMatrix()
registerServerSuite(
    "verifyRecipes",
    "Registers every recipe type on every Paper anchor, Folia and Canvas, crafts and brews with them and removes them.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "recipes",
    firstPort = 25681,
    resultsPath = "plugins/SculkRecipes/results.properties",
    required = listOf(
        "shaped-crafts",
        "every-type-registers",
        "recipes-survive-a-data-pack-reload",
        "a-brewing-recipe-brews-after-a-data-pack-reload",
        "removed-with-scope",
        "exact-brewing-ingredients-must-differ-from-what-a-player-can-make",
        "a-brewing-recipe-brews-in-a-real-stand",
        "a-renamed-vanilla-item-does-not-brew",
        "brewing-recipes-are-removed-with-scope",
    ),
)
