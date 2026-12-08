import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-presentation"))
    implementation(project(":sculk-inventory"))
    implementation(project(":sculk-scenes"))
    implementation(project(":sculk-chat"))
}

// The macro benchmark (PERFORMANCE.md): a swarm of light clients on Paper 26.3 and Folia 26.3, the
// server's tick time measured first without Sculk and then with HUDs, menus, scenes and chat busy.
// Timed numbers only compare within one run on one machine, so it runs on demand, never in CI.
// -Psculk.macro.viewers, .seconds and .warmup change the load and the window lengths; -Psculk.macro.features
// (a subset of hud,menus,scenes,chat) attributes the cost to one surface.
fun setting(name: String, default: String): String = providers.gradleProperty("sculk.macro.$name").getOrElse(default)

val load = mapOf(
    "sculk.itest.macro.viewers" to setting("viewers", "50"),
    "sculk.itest.macro.seconds" to setting("seconds", "60"),
    "sculk.itest.macro.warmup" to setting("warmup", "15"),
    "sculk.itest.macro.features" to setting("features", "hud,menus,scenes,chat"),
)
val viewers = load.getValue("sculk.itest.macro.viewers").toInt()

val matrix = serverMatrix()
val runs = listOf(matrix.paperCurrent, matrix.folia).mapIndexed { index, server ->
    val run = registerServerRun(
        "macro${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        // Above every other suite's ports, so a macro run never collides with one running beside it.
        port = 26011 + index,
        systemProperties = load,
        client = true,
        serverProperties = mapOf("max-players" to "${viewers + 10}", "view-distance" to "6", "simulation-distance" to "6"),
    )
    run.configure {
        // The swarm joins from one address; Bukkit's per-address join throttle would turn most of it away.
        doFirst { runDirectory.get().asFile.resolve("bukkit.yml").apply { parentFile.mkdirs() }.writeText("settings:\n  connection-throttle: -1\n") }
    }
    server.label to run
}
// One server at a time: two would compete for the same cores and spoil both measurements.
runs.zipWithNext { (_, earlier), (_, later) -> later.configure { mustRunAfter(earlier) } }

registerResultsVerification(
    "runMacro",
    "Runs the macro benchmark on Paper 26.3 and Folia 26.3 and reports tick time without and with Sculk's surfaces busy.",
    runs,
    resultsPath = "plugins/SculkMacro/results.properties",
    required = listOf("viewers-joined", "mspt-baseline", "mspt-sculk", "sculk-cost"),
)
