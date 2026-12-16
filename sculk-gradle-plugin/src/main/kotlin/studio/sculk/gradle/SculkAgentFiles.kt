package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import studio.sculk.annotation.SculkExperimental
import studio.sculk.tooling.init.AgentFiles
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Every subproject updates the same root files, so only the first task for this build writes them. */
internal abstract class AgentFileWriter : BuildService<BuildServiceParameters.None> {
    private var version: String? = null

    @Synchronized
    fun claim(requested: String): Boolean {
        val current = version
        if (current != null && current != requested) {
            throw GradleException("Conflicting Sculk versions for the root AGENTS.md: $current and $requested.")
        }
        version = requested
        return current == null
    }
}

/**
 * Brings the instructions for coding assistants up to date with the Sculk version the build uses: rewrites the
 * Sculk block of `AGENTS.md` and leaves the rest of the file alone, and writes `CLAUDE.md` and the Cursor rule
 * only where they are missing, since a project may have its own.
 */
@SculkExperimental
@UntrackedTask(because = "It edits files the project owns, outside the build directory.")
public abstract class SculkAgentFiles : DefaultTask() {
    /** The directory holding `AGENTS.md`: the root of the build. */
    @get:Internal
    public abstract val projectDirectory: DirectoryProperty

    /** The Sculk version the block names. */
    @get:Input
    public abstract val sculkVersion: Property<String>

    /** Writes the files. */
    @TaskAction
    public fun write() {
        val root = projectDirectory.get().asFile
        val agents = root.resolve("AGENTS.md")
        val refreshed = AgentFiles.refresh(agents.takeIf { it.isFile }?.readText(), sculkVersion.get())
            ?: throw GradleException(
                "${agents.absolutePath} has one of the markers ${AgentFiles.BEGIN} and ${AgentFiles.END} but not both in order; " +
                    "fix or remove the marker, then run sculkAgentFiles again.",
            )
        val temporary = Files.createTempFile(root.toPath(), ".sculk-agents-", ".tmp")
        try {
            Files.writeString(temporary, refreshed)
            Files.move(temporary, agents.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        val created = buildList {
            listOf("CLAUDE.md" to AgentFiles.claude(), AgentFiles.CURSOR_RULE to AgentFiles.cursorRule()).forEach { (path, text) ->
                val file = root.resolve(path)
                if (!file.exists()) {
                    file.parentFile.mkdirs()
                    file.writeText(text)
                    add(path)
                }
            }
        }
        val claude = root.resolve("CLAUDE.md")
        if ("CLAUDE.md" !in created && !claude.readText().contains("@AGENTS.md")) {
            logger.warn("CLAUDE.md does not import AGENTS.md; add a line '@AGENTS.md' so Claude Code reads the Sculk rules.")
        }
        val also = if (created.isEmpty()) "" else "; created ${created.joinToString()}"
        logger.lifecycle("Updated the Sculk block in ${agents.absolutePath} for Sculk ${sculkVersion.get()}$also.")
    }
}
