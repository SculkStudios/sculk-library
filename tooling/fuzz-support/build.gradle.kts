// What every fuzz target shares (the sculk.fuzz convention adds it to each fuzzTest source set). Never published.
plugins {
    id("sculk.jvm")
    id("org.jlleitschuh.gradle.ktlint")
}

ktlint {
    version = libs.versions.ktlint.asProvider().get()
}
