plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for WorldEdit and FastAsyncWorldEdit: selections, schematics and large edits run where the engine allows, " +
    "on the owning region on Folia (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

// WorldEdit 7.4 publishes its API for Java 25 only. This module's bytecode stays at 21 like every
// other class, and runs only beside an installed engine: WorldEdit on Java 25, FastAsyncWorldEdit on 21.
configurations.named("compileClasspath") {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}

dependencies {
    api(project(":sculk-paper"))
    // Selections, copies and fills are sculk-regions cuboids.
    api(project(":sculk-regions"))
    compileOnly(libs.paper.api.floor)
    // GPL-3.0; the WorldEdit or FastAsyncWorldEdit plugin provides these classes at runtime. Only the
    // API calls both engines share are used. Never shaded (LICENSING.md).
    compileOnly(libs.worldedit.core) { isTransitive = false }
    compileOnly(libs.worldedit.bukkit) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
