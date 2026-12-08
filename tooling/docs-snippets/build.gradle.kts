import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

// Compiles the Kotlin examples of every docs page whose frontmatter says `compiled: true`, against the
// Paper-side modules, so a page that claims its examples compile cannot drift from the API. Never published.

plugins {
    id("sculk.jvm")
    kotlin("plugin.serialization")
}

whenAllProjectsEvaluated {
    dependencies {
        PublishedModules.paperSide(rootProject).forEach { "implementation"(project(it.path)) }
    }
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-testkit"))
    implementation(project(":sculk-data-sqlite"))
    implementation(libs.serialization.core)
    implementation(platform(libs.junit.bom))
    implementation(libs.junit.jupiter)
}

/**
 * Writes one source file per example; a Java example must be a whole class titled "Name.java". A fence opts out with `nocompile` in its meta, for code that is wrong on
 * purpose. A block that holds statements rather than declarations is wrapped in a suspending function. Blocks
 * sharing `group=<name>` are the files of one project built up step by step: each step compiles with the
 * newest version, up to that step, of every file the group names with `title="..."`.
 */
@CacheableTask
abstract class ExtractDocSnippets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pages: DirectoryProperty

    /** Markdown files outside the docs site whose every Kotlin block compiles, such as the README. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val alwaysCompiled: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    private class Block(
        val page: String,
        val line: Int,
        val code: List<String>,
        val group: String?,
        val title: String?,
        val section: String,
        val java: Boolean,
    )

    @TaskAction
    fun extract() {
        val out = output.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val root = pages.get().asFile
        val blocks = root.walkTopDown().filter { it.isFile && it.extension == "mdx" }.sortedBy { it.path }
            .filter { frontmatter(it.readText()).lines().any { line -> line.trim() == "compiled: true" } }
            .flatMap { file -> blocksOf(file.relativeTo(root).invariantSeparatorsPath.removeSuffix(".mdx"), file.readText()) }
            .toList() + alwaysCompiled.files.sortedBy { it.name }.flatMap { file -> blocksOf(file.nameWithoutExtension, file.readText()) }
        var written = 0
        blocks.filter { it.group == null }.groupBy { it.page }.forEach { (page, onPage) ->
            onPage.forEachIndexed { index, block ->
                val pkg = "docs.${identifier(page)}.b$index"
                val name = if (block.java) {
                    block.title?.substringAfterLast('/')?.takeIf { it.endsWith(".java") }
                        ?: throw GradleException("${block.page}.mdx:${block.line}: a Java example is a whole class; title it \"Name.java\" or mark it nocompile.")
                } else {
                    "Block$index.kt"
                }
                write(out, pkg, name, block)
                written++
            }
        }
        blocks.filter { it.group != null }.groupBy { it.group }.forEach { (group, steps) ->
            val files = linkedMapOf<String, Block>()
            steps.forEachIndexed { step, block ->
                files[block.title ?: throw GradleException("${block.page}.mdx:${block.line}: a block in group=$group needs title=\"File.kt\".")] = block
                // A step is the files under one heading: it compiles once its last file is shown.
                if (step == steps.lastIndex || steps[step + 1].section != block.section) {
                    val pkg = "docs.${identifier(group ?: "")}.s$step"
                    files.forEach { (title, file) -> write(out, pkg, title.substringAfterLast('/'), file) }
                    written++
                }
            }
        }
        logger.lifecycle("Docs snippets: extracted $written examples from ${blocks.map { it.page }.distinct().size} compiled pages.")
    }

    private fun frontmatter(text: String): String = Regex("^---\\r?\\n([\\s\\S]*?)\\r?\\n---").find(text)?.groupValues?.get(1).orEmpty()

    private fun blocksOf(page: String, text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").lines()
        val found = mutableListOf<Block>()
        var section = ""
        var i = 0
        while (i < lines.size) {
            if (lines[i].startsWith("## ")) section = lines[i]
            val open = Regex("^(\\s*)(`{3,})(kotlin|java)\\b(.*)$").find(lines[i])
            if (open == null) {
                i++
                continue
            }
            val (indent, fence, lang, meta) = open.destructured
            val start = i
            val body = mutableListOf<String>()
            i++
            while (i < lines.size && lines[i].trim() != fence) {
                body += lines[i].removePrefix(indent)
                i++
            }
            i++
            // Build scripts are shown for their content; they compile against Gradle, not Sculk.
            if (Regex("\\bnocompile\\b").containsMatchIn(meta) || Regex("title=\"[^\"]*\\.kts\"").containsMatchIn(meta)) continue
            val group = Regex("\\bgroup=([\\w-]+)").find(meta)?.groupValues?.get(1)
            val title = Regex("\\btitle=\"([^\"]+)\"").find(meta)?.groupValues?.get(1)
            found += Block(page, start + 1, body, group, title, section, java = lang == "java")
        }
        return found
    }

    private val declaration = Regex(
        "^(@|class |interface |object |fun |val |var |enum |data |sealed |abstract |open |private |internal |public |suspend |inline |const |typealias |annotation |value |fun interface |//|/\\*|\\*)",
    )

    private fun write(out: File, pkg: String, name: String, block: Block) {
        val dir = out.resolve(pkg.replace('.', '/'))
        dir.mkdirs()
        if (block.java) {
            val code = block.code.filterNot { it.startsWith("package ") }.joinToString("\n")
            dir.resolve(name).writeText("// ${block.page}.mdx:${block.line}\npackage $pkg;\n\n$code\n")
            return
        }
        val imports = block.code.filter { it.startsWith("import ") || it.startsWith("@file:") }
        val body = block.code.filterNot { it.startsWith("import ") || it.startsWith("@file:") || it.startsWith("package ") }
        val topLevel = body.filter { it.isNotBlank() && !it.first().isWhitespace() && it.first() != '}' && it.first() != ')' }
        val isFile = topLevel.all { declaration.containsMatchIn(it) }
        val source = buildString {
            append("// ${block.page}.mdx:${block.line}\n")
            imports.filter { it.startsWith("@file:") }.forEach { append(it).append('\n') }
            append("package $pkg\n\n")
            imports.filter { it.startsWith("import ") }.forEach { append(it).append('\n') }
            // The names a page states it assumes, such as sculk and player: src/main/kotlin/docs/given/Given.kt.
            // A star import loses to every explicit import and member, so a block that declares them keeps its own.
            append("import docs.given.*\n")
            append('\n')
            if (isFile) {
                body.forEach { append(it).append('\n') }
            } else {
                append("private suspend fun snippet() {\n")
                body.forEach { append("    ").append(it).append('\n') }
                append("}\n")
            }
        }
        dir.resolve(name).writeText(source)
    }

    private fun identifier(text: String): String = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
}

val extractDocSnippets = tasks.register<ExtractDocSnippets>("extractDocSnippets") {
    description = "Writes the Kotlin and Java examples of the compiled docs pages as sources."
    pages = rootProject.layout.projectDirectory.dir("docs/src/content/docs")
    alwaysCompiled.from(rootProject.layout.projectDirectory.file("README.md"))
    output = layout.buildDirectory.dir("generated/docs-snippets")
}

// Java examples land beside the Kotlin ones; javac takes only the .java files of the directory.
sourceSets.main {
    java.srcDir(extractDocSnippets)
}

kotlin {
    sourceSets.main {
        kotlin.srcDir(extractDocSnippets)
    }
    compilerOptions {
        // A snippet shows one call; a value it declares and never reads is not a mistake on a docs page.
        freeCompilerArgs.add("-Xwarning-level=UNUSED_VARIABLE:disabled")
    }
}
