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
    implementation(project(":sculk-packets-api"))
    implementation(project(":sculk-packets-packetevents"))
    implementation(project(":sculk-packets-protocollib"))
    implementation(project(":sculk-presentation-packets"))
    implementation(project(":sculk-scenes-packets"))
    implementation(project(":sculk-effects-packets"))
    implementation(project(":sculk-regions"))
    implementation(project(":integration-tests:bot-driver"))
}

// The packet plugins the operator would install, pinned by SHA-256 like every jar a test server runs.
// ProtocolLib's 26.x support is only a rolling development build: this hash is its 2026-11-26 upload,
// and a newer upload fails the download until the pin moves (ADR-0039).
val packetEvents = "PacketEvents2151"
val protocolLibRelease = "ProtocolLib540"
val protocolLibDev = "ProtocolLibDev778"
// The newest release. Sculk compiles against 2.15.0, the oldest it accepts and the first that supports 26.4.
registerVerifiedDownload(
    packetEvents,
    "https://github.com/retrooper/packetevents/releases/download/v2.15.1/packetevents-spigot-2.15.1.jar",
    "7574f06ce5bbe2fc6c342c220465eeba4bae95b1aa9765d7ae2c636f370ddd53",
)
registerVerifiedDownload(
    protocolLibRelease,
    "https://github.com/dmulloy2/ProtocolLib/releases/download/5.4.0/ProtocolLib.jar",
    "ee2e7ab9b5386f2d103081c4d108e61b1035df2ca692b53d6e2409fb1f5caccf",
)
// A numbered Jenkins build, since the GitHub `dev-build` asset is replaced on every upstream commit.
registerVerifiedDownload(
    protocolLibDev,
    "https://ci.dmulloy2.net/job/ProtocolLib/778/artifact/build/libs/ProtocolLib.jar",
    "6359a69b393c71c3e94181be6bb5c26b4d3332777e6039b90c50c9a68b0e0b45",
)

// Two real clients see what the packets API sends, observes and guards (ADR-0039): over PacketEvents
// on every Paper anchor, Folia and Canvas, and over ProtocolLib, best effort, on the oldest anchor
// with its last release and on the newest with its development build.
val matrix = serverMatrix()
val plugin = tasks.shadowJar.flatMap { it.archiveFile }

fun run(name: String, server: studio.sculk.gradle.ServerMatrix.Server, port: Int, backend: String, jar: String) =
    server.label + " with $backend" to registerServerRun(
        name,
        server,
        plugin,
        port = port,
        systemProperties = mapOf("sculk.itest.packets.backend" to backend),
        otherPlugins = listOf(verifiedJar(jar)),
        client = true,
    ).also { run -> run.configure { dependsOn("download$jar") } }

val packetEventsRuns = (matrix.paper.filterNot { it.isPreRelease } + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    run("packetsPacketEvents${server.id}", server, 26041 + index, "PacketEvents", packetEvents)
} + listOfNotNull(matrix.paperPreview).map { server ->
    run("packetsPacketEvents${server.id}", server, 26049, "PacketEvents", packetEvents)
}
val protocolLibRuns = listOf(
    run("packetsProtocolLib${matrix.paperFloor.id}", matrix.paperFloor, 25861, "ProtocolLib", protocolLibRelease),
    run("packetsProtocolLib${matrix.paperCurrent.id}", matrix.paperCurrent, 25862, "ProtocolLib", protocolLibDev),
)

val required = listOf(
    "the-backend-is-found-by-name",
    "a-sent-block-change-reaches-the-client",
    "a-guard-cancels-an-outbound-packet-for-one-viewer",
    "guards-run-in-priority-order-and-observers-see-the-outcome",
    "a-guard-rewrites-a-real-entitys-metadata-for-one-viewer",
    "an-inbound-command-is-rewritten-or-cancelled",
    "a-failing-guard-is-contained-and-detached",
    "a-client-block-survives-a-server-update",
    "a-virtual-entity-reaches-only-its-viewers",
    "virtual-entity-updates-and-moves-reach-the-client",
    "a-virtual-text-display-shows-its-text",
    "clicking-a-virtual-entity-runs-on-the-players-thread",
    "virtual-entities-and-client-blocks-return-after-a-far-teleport",
    "hiding-and-closing-destroy-on-the-client",
    "per-viewer-scene-text-for-everyone-is-one-entity-with-each-clients-own-text",
    "a-placeholder-change-rewrites-each-clients-scene-text",
    "a-slow-scene-text-placeholder-never-runs-on-a-network-thread",
    "a-positional-waypoint-reaches-its-viewer-in-range-and-leaves-on-close",
    "packet-boards-show-the-sidebar-to-its-player-and-each-viewer-their-own-nametag",
    "a-placeholder-change-redraws-the-packet-boards",
    "a-relational-change-redraws-the-nametag-only-for-the-viewers-it-changed-for",
    "sidebar-sections-stack-on-the-packet-sidebar",
    "packet-sidebar-numbers-show-fixed-text-and-styled-scores",
    "a-fixed-tab-layout-with-skins-and-latency-reaches-only-its-viewer",
    "closing-the-hud-removes-the-packet-boards-from-every-client",
    "a-toast-reaches-its-player-and-leaves-no-advancement",
    "a-per-viewer-tab-name-reaches-only-that-viewer",
    "a-world-change-takes-regions-a-boss-bar-and-a-hud-rule-along",
    "a-respawn-in-another-world-takes-them-along-and-is-one-respawn-crossing",
    "a-respawn-in-the-same-world-is-one-respawn-crossing",
    "a-waypoint-drawn-with-packets-is-sent-again-after-a-respawn",
    "a-region-handler-can-teleport-a-player-who-just-changed-world",
)
val resultsPath = "plugins/SculkPackets/results.properties"

registerResultsVerification(
    "verifyPacketsPacketEvents",
    "Packets over PacketEvents, seen by two real clients on every Paper anchor (2.15.1 on 26.4), Folia and Canvas.",
    packetEventsRuns,
    resultsPath,
    required,
)
registerResultsVerification(
    "verifyPacketsProtocolLib",
    "Packets over ProtocolLib 5.4.0 on Paper 1.21.4 and its development build on Paper 26.3, seen by two real clients.",
    protocolLibRuns,
    resultsPath,
    required,
)
registerResultsVerification(
    "verifyPackets",
    "Packets over PacketEvents on every Paper anchor, Folia and Canvas, and over ProtocolLib on the oldest and newest anchors.",
    packetEventsRuns + protocolLibRuns,
    resultsPath,
    required,
)
