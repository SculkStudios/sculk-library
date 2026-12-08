plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description =
    "Sculk Studio entities: spawn specs applied before the entity enters the world, handles that follow it across chunk loads, " +
    "teleports that continue on the entity's new thread, pathfinding and goals, on Paper, Folia and Canvas."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-items"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
