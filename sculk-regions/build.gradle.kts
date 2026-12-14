plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description =
    "Sculk Studio regions: cuboids, spheres, cylinders and polygons on block coordinates, named regions with typed flags in a " +
    "chunk-bucketed index, enter and leave events that can push a player back, and a selection wand."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    // Chunk positions and areas, so a shape's chunks feed chunk tickets and block batches directly.
    api(project(":sculk-world"))
    // Shapes and regions read from and written to configuration sections.
    api(project(":sculk-config"))
    // The selection wand is an item spec; its outline is a sculk-effects emitter.
    api(project(":sculk-items"))
    api(project(":sculk-effects"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
}
