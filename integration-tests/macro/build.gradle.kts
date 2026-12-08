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
    implementation(project(":sculk-npcs"))
    implementation(project(":sculk-events"))
}

// The macro benchmark (PERFORMANCE.md): a swarm of light clients on Paper 26.3 and Folia 26.3, the
// server's tick time measured first without Sculk and then with HUDs, menus, scenes and chat busy.
// Timed numbers only compare within one run on one machine, so it runs on demand, never in CI.
// -Psculk.macro.viewers, .seconds and .warmup change the load and the window lengths; -Psculk.macro.features
// (a subset of hud,hudrules,menus,tickmenus,scenes,chat,npcs,events) attributes the cost to one surface;
// -Psculk.macro.development=true turns development checks on; -Psculk.macro.jfr=<dir> records each window with JFR.
fun setting(name: String, default: String): String = providers.gradleProperty("sculk.macro.$name").getOrElse(default)

val load = mapOf(
    "sculk.itest.macro.viewers" to setting("viewers", "50"),
    "sculk.itest.macro.seconds" to setting("seconds", "60"),
    "sculk.itest.macro.warmup" to setting("warmup", "15"),
    "sculk.itest.macro.features" to setting("features", "hud,hudrules,menus,tickmenus,scenes,chat,npcs,events"),
    // Production by default, as servers run; development checks record call sites and cost more.
    "sculk.development" to setting("development", "false"),
    // A directory for one JFR recording per window, with JFR's profile settings.
    "sculk.itest.macro.jfr" to setting("jfr", ""),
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
    // A deeper JFR stack than its default 64 frames, so a sample deep inside MiniMessage still shows its Sculk caller.
    if (load.getValue("sculk.itest.macro.jfr").isNotBlank()) run.configure { jvmArgs("-XX:FlightRecorderOptions:stackdepth=512") }
    // The shared test-server configuration turns the join throttle off, which the swarm needs.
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
