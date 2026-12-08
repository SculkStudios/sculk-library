package studio.sculk.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.named

/**
 * Registers one run of this project's plugin per server in [servers], named [runPrefix] plus the
 * server's id, on consecutive ports from [firstPort], and [verifyTask], which checks the results the
 * plugin writes to [resultsPath] and that every scenario in [required] reported. Every run holds the
 * [ServerRunLimit], so they start one after another.
 */
fun Project.registerServerSuite(
    verifyTask: String,
    description: String,
    servers: List<ServerMatrix.Server>,
    runPrefix: String,
    firstPort: Int,
    resultsPath: String,
    required: List<String>,
    client: Boolean = false,
    otherPlugins: List<Provider<RegularFile>> = emptyList(),
    peaceful: Boolean = true,
): TaskProvider<Task> {
    val plugin = tasks.named<Jar>("shadowJar").flatMap { it.archiveFile }
    val runs = servers.mapIndexed { index, server ->
        server.label to registerServerRun(
            "$runPrefix${server.id}",
            server,
            plugin,
            port = firstPort + index,
            otherPlugins = otherPlugins,
            client = client,
            peaceful = peaceful,
        )
    }
    return registerResultsVerification(verifyTask, description, runs, resultsPath, required)
}
