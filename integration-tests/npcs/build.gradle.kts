import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.registerVerifiedDownload
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.verifiedJar

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-npcs"))
    implementation(project(":sculk-npcs-packets"))
    implementation(project(":sculk-packets-api"))
    implementation(project(":sculk-packets-packetevents"))
    implementation(project(":sculk-packets-protocollib"))
    implementation(project(":integration-tests:bot-driver"))
}

// Mannequins exist from 1.21.9: the newer anchors, Folia and Canvas show NPCs to a real client and
// take its clicks, 1.21.4 proves the UnsupportedCapability failure (ADR-0033).
val matrix = serverMatrix()
val plugin = tasks.shadowJar.flatMap { it.archiveFile }
val runs = (matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    server.label to registerServerRun("npcs${server.id}", server, plugin, port = 25751 + index, client = true)
}

registerResultsVerification(
    "verifyNpcs",
    "Shows NPCs to a real client on every Paper anchor, Folia and Canvas, or proves the failure where mannequins do not exist.",
    runs,
    resultsPath = "plugins/SculkNpcs/results.properties",
    required = listOf(
        "capability-matches-the-server",
        "spawns-with-skin-and-name",
        "clicks-run-on-the-players-thread",
        "looks-at-the-nearest-player",
        "despawns-when-its-scope-closes",
    ),
)

// With PacketEvents installed, sculk-npcs-packets draws player NPCs on every version and names
// mannequins per viewer (ADR-0047), seen by two real clients on the oldest and newest Paper, the
// pre-release anchor, Folia and Canvas.
val packetEvents = "PacketEvents2150"
registerVerifiedDownload(
    packetEvents,
    "https://github.com/retrooper/packetevents/releases/download/v2.15.0/packetevents-spigot-2.15.0.jar",
    "dbb8c7220f8ba5ef693e1d3c2296d42845d6a6d707a39ad5ab8599cceee92295",
)
val packetServers = listOfNotNull(matrix.paperFloor, matrix.paperCurrent, matrix.folia, matrix.canvas, matrix.paperPreview)
val packetRuns = packetServers.mapIndexed { index, server ->
    "${server.label} with PacketEvents" to registerServerRun(
        "npcsPackets${server.id}",
        server,
        plugin,
        port = 25801 + index,
        systemProperties = mapOf("sculk.itest.npcs.packets" to "PacketEvents"),
        otherPlugins = listOf(verifiedJar(packetEvents)),
        client = true,
    ).also { run -> run.configure { dependsOn("download$packetEvents") } }
}

val packetChecks = listOf(
    "packet-npcs-are-found",
    "a-packet-npc-shows-its-skin-name-pose-and-equipment",
    "a-packet-npc-stays-out-of-the-tab-list",
    "packet-npc-clicks-run-on-the-players-thread",
    "a-packet-npc-looks-at-the-player",
    "click-actions-run-in-order-and-spend-items-once",
    "a-packet-npc-leaves-and-returns-with-range",
    "each-viewer-sees-their-own-name-on-a-packet-npc",
    "each-viewer-sees-their-own-name-on-a-mannequin",
    "packet-npcs-despawn-when-their-scope-closes",
)

// ProtocolLib is best effort (ADR-0039): its last release on the oldest anchor, where mannequins are missing.
val protocolLib = "ProtocolLib540"
registerVerifiedDownload(
    protocolLib,
    "https://github.com/dmulloy2/ProtocolLib/releases/download/5.4.0/ProtocolLib.jar",
    "ee2e7ab9b5386f2d103081c4d108e61b1035df2ca692b53d6e2409fb1f5caccf",
)
val protocolLibRun = "${matrix.paperFloor.label} with ProtocolLib" to registerServerRun(
    "npcsProtocolLib${matrix.paperFloor.id}",
    matrix.paperFloor,
    plugin,
    port = 25810,
    systemProperties = mapOf("sculk.itest.npcs.packets" to "ProtocolLib"),
    otherPlugins = listOf(verifiedJar(protocolLib)),
    client = true,
).also { run -> run.configure { dependsOn("download$protocolLib") } }

registerResultsVerification(
    "verifyNpcsProtocolLib",
    "Packet NPCs and per-viewer names over ProtocolLib 5.4.0 on Paper 1.21.4, seen by two real clients.",
    listOf(protocolLibRun),
    resultsPath = "plugins/SculkNpcs/results.properties",
    required = packetChecks,
)

registerResultsVerification(
    "verifyNpcsPackets",
    "Packet NPCs and per-viewer names over PacketEvents, seen by two real clients on Paper 1.21.4, 26.3 and 26.4, Folia and Canvas.",
    packetRuns,
    resultsPath = "plugins/SculkNpcs/results.properties",
    required = packetChecks,
)
