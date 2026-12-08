import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.registerVerifiedDownload
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.verifiedJar

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":integration-tests:bot-driver"))
}

// The subject is disabled under a real client and must leave nothing behind, its class loader
// included (M7). PacketEvents is installed so the subject's packet listeners live in another
// plugin's registry, the classic place for a disabled plugin to stay reachable.
val packetEvents = "PacketEvents2140"
registerVerifiedDownload(
    packetEvents,
    "https://github.com/retrooper/packetevents/releases/download/v2.14.0/packetevents-spigot-2.14.0.jar",
    "060087c58ec268eae7dd0eb1f17ac3bea1eaadda1693414141ff64e506091bd7",
)

evaluationDependsOn(":integration-tests:leaks-subject")

val heapDump = "leak-heap.hprof"
val resultsPath = "plugins/SculkLeakWatcher/results.properties"
val subject = project(":integration-tests:leaks-subject").tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
val watcher = tasks.shadowJar.flatMap { it.archiveFile }
val toolchains = extensions.getByType<JavaToolchainService>()

// The oldest and newest Paper anchors, one server per task. Not Folia: it has no reload and cannot
// unload a plugin, a disabled plugin can no longer reach the players' regions to take down what they
// see, and kotlinx's per-thread event loops on region threads are out of its reach (COMPATIBILITY.md).
val matrix = serverMatrix()
val runs = listOf(matrix.paperFloor, matrix.paperCurrent).mapIndexed { index, server ->
    val run = registerServerRun(
        "leaks${server.id}",
        server,
        watcher,
        port = 25881 + index,
        systemProperties = mapOf(
            "sculk.itest.leaks.webPort" to (25981 + index).toString(),
            "sculk.itest.leaks.packPort" to (25991 + index).toString(),
        ),
        otherPlugins = listOf(subject, verifiedJar(packetEvents)),
        client = true,
    )
    run.configure {
        dependsOn("download$packetEvents")
        // Soft references are cleared at every collection, as they would be under memory pressure, so
        // a cache holding a class softly does not pass for a leak within the bounded wait.
        jvmArgs("-XX:SoftRefLRUPolicyMSPerMB=0")
        val dump = runDirectory.file(heapDump)
        doFirst { dump.get().asFile.delete() }
    }
    val directory = run.flatMap { it.runDirectory }
    // A failed run leaves a heap dump; this finds what holds the loader, records it with the results,
    // and deletes the dump, which is the size of the server's heap.
    val analyze = tasks.register<JavaExec>("analyzeLeaks${server.id}") {
        group = "sculk integration"
        description = "Finds the GC root paths to the leaked class loader in the heap dump of leaks${server.id}, if it wrote one."
        dependsOn(run)
        val dump = directory.map { it.file(heapDump).asFile }
        val results = directory.map { it.file(resultsPath).asFile }
        onlyIf { dump.get().isFile }
        classpath(watcher)
        mainClass = "studio.sculk.itest.leaks.HeapPathsKt"
        argumentProviders.add { listOf(dump.get().absolutePath, "studio.sculk.itest.leaks.subject.LeakSubjectPlugin", results.get().absolutePath) }
        maxHeapSize = "4g"
        javaLauncher = toolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
        isIgnoreExitValue = true
        doLast { dump.get().delete() }
    }
    Triple(server.label, run, analyze)
}

registerResultsVerification(
    "verifyLeaks",
    "Disables a plugin that uses most of Sculk under a real client on Paper 1.21.4 and 26.3, and proves nothing of it remains.",
    runs.map { (label, run) -> label to run },
    resultsPath = resultsPath,
    required = listOf(
        "subject-config-watch",
        "subject-translations",
        "subject-chunk-ticket",
        "subject-block-batch",
        "subject-scene",
        "subject-effects",
        "subject-packets",
        "subject-npcs",
        "subject-sqlite-with-migrations",
        "subject-caffeine-cache",
        "subject-web-ktor",
        "subject-resourcepack-host",
        "subject-network-plugin-messaging",
        "subject-async-and-repeating",
        "the-subjects-servers-answer",
        "what-the-player-saw-is-taken-down",
        "input-items-come-back-when-the-plugin-disables",
        "the-subjects-servers-stop",
        "the-subject-is-forgotten-like-on-reload",
        "no-listener-remains",
        "no-command-remains",
        "no-scheduled-task-remains",
        "no-plugin-channel-remains",
        "no-service-remains",
        "no-permission-remains",
        "no-chunk-ticket-remains",
        "no-translation-source-remains",
        "no-thread-of-the-subject-survives",
        "no-framework-thread-survives",
        "classloader-is-collected",
    ),
).configure { dependsOn(runs.map { it.third }) }
