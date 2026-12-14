import studio.sculk.gradle.CheckServerMatrix
import studio.sculk.gradle.ServerMatrix
import studio.sculk.gradle.UpdateServerMatrix
import studio.sculk.gradle.registerVerifiedDownload
import studio.sculk.gradle.serverMatrix

// The server pins in gradle/servers.json: checked on every build, moved by updateServerMatrix.

plugins {
    base
}

val checkServerMatrix = tasks.register<CheckServerMatrix>("checkServerMatrix") {
    group = "verification"
    description = "Checks that the version catalog and COMPATIBILITY.md agree with gradle/servers.json."
    servers = layout.projectDirectory.file(ServerMatrix.FILE)
    catalog = layout.projectDirectory.file("gradle/libs.versions.toml")
    compatibility = layout.projectDirectory.file("COMPATIBILITY.md")
    report = layout.buildDirectory.file("reports/server-matrix.txt")
}

tasks.check { dependsOn(checkServerMatrix) }

tasks.register<UpdateServerMatrix>("updateServerMatrix") {
    group = "sculk compatibility"
    description = "Moves gradle/servers.json and the version catalog to the newest server builds (--report-only changes nothing)."
    servers = layout.projectDirectory.file(ServerMatrix.FILE)
    catalog = layout.projectDirectory.file("gradle/libs.versions.toml")
    scratch = layout.buildDirectory.file("tmp/updateServerMatrix/canvas.jar")
}

// Every pinned jar Fill does not serve, fetched once into the shared jar cache that CI saves for all suites.
val pinnedJarDownloads = serverMatrix().let { matrix ->
    val canvas = matrix.canvas
    val via = matrix.plugin("ViaVersion")
    listOfNotNull(canvas.jarUrl?.let { registerVerifiedDownload("${canvas.id}b${canvas.build}", it, canvas.sha256) }) +
        (matrix.plugins + via).map { registerVerifiedDownload("${it.name}${it.version.filter(Char::isLetterOrDigit)}", it.url, it.sha256) }
}

tasks.register("downloadPinnedJars") {
    group = "sculk integration"
    description = "Downloads every pinned Canvas, ViaVersion and plugin jar into the shared jar cache in the Gradle home."
    dependsOn(pinnedJarDownloads)
}
