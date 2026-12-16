// The plugin of the docs page "Your first plugin" as a reader finishes it, built from the page's own code blocks, so
// `:integration-tests:examples:verifyExamples` runs what the page shows. Never published.
plugins {
    id("sculk.test-plugin")
    kotlin("plugin.serialization")
}

val tutorial = configurations.create("tutorial") { isCanBeConsumed = false }

kotlin {
    sourceSets.main { kotlin.srcDir(tutorial) }
    compilerOptions {
        // The page's own build script calls optInExperimental().
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    tutorial(project(path = ":tooling:docs-snippets", configuration = "first-plugin"))
    compileOnly(libs.paper.api.floor)
    implementation(libs.serialization.core)
    // The modules the page's sculkInit command names, with the commands every generated project has.
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-commands-paper"))
    implementation(project(":sculk-config"))
    implementation(project(":sculk-inventory"))
    implementation(project(":sculk-items"))
    implementation(project(":sculk-presentation"))
    implementation(project(":sculk-placeholders"))
    implementation(project(":sculk-world"))
    implementation(project(":sculk-data-sqlite"))
}
