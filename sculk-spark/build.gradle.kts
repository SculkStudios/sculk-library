plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio for spark: TPS, tick durations and CPU usage, through spark-api only (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-core"))
    // MIT, unlike the GPL-3.0 plugin; never spark-common or a platform module (LICENSING.md). Published
    // only as a snapshot, pinned by timestamp (ADR-0040). spark, bundled with Paper or installed as a
    // plugin, provides these classes at runtime.
    compileOnly(libs.spark.api) { isTransitive = false }
    testImplementation(project(":sculk-testkit"))
}
