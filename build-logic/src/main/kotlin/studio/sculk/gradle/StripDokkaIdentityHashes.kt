package studio.sculk.gradle

import org.gradle.api.Action
import org.gradle.api.Task
import org.jetbrains.dokka.gradle.tasks.DokkaGenerateTask

/**
 * Removes the identity hash Dokka writes after the name of its own style objects in generated pages, keeping the
 * name. Dokka 2.3.1 turns each style of a node into an HTML class through `toString()`, and `CommentTable`, which
 * marks code inside a KDoc table, keeps `Object`'s `Class@hash`. The hash depends on the JVM run, so without this a
 * page with such a table differs between two builds of one commit, and so does the javadoc jar.
 */
object StripDokkaIdentityHashes : Action<Task> {
    private val HASH = Regex("""(org\.jetbrains\.dokka\.[\w.$]+)@\p{XDigit}+""", RegexOption.IGNORE_CASE)
    private val TEXT = setOf("html", "js", "json")

    override fun execute(task: Task) {
        val output = (task as DokkaGenerateTask).outputDirectory.get().asFile
        output.walkTopDown().filter { it.isFile && it.extension in TEXT }.forEach { file ->
            val page = file.readText()
            val stripped = page.replace(HASH) { it.groupValues[1] }
            if (stripped != page) file.writeText(stripped)
        }
    }
}
