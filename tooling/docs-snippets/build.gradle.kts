import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

// Compiles the Kotlin examples of every docs page whose frontmatter says `compiled: true`, against the
// published libraries, so a page that claims its examples compile cannot drift from the API. Never published.

plugins {
    id("sculk.jvm")
    kotlin("plugin.serialization")
    // The annotated examples of the codegen guide call what sculk-codegen-ksp writes.
    id("com.google.devtools.ksp")
}

// Canvas's API, and what plugin APIs pull in transitively, are other copies of Bukkit that would shadow Paper's.
val bukkitCopies = setOf("io.papermc.paper", "org.spigotmc", "org.bukkit", "io.canvasmc.canvas")

whenAllProjectsEvaluated {
    val modules = PublishedModules.libraries(rootProject).filter { it.name != "sculk-codegen-ksp" }
    dependencies {
        modules.forEach { "implementation"(project(it.path)) }
        // The plugin and library APIs a module compiles against without shipping, so an example may name their types.
        modules.flatMap { it.configurations.getByName("compileOnly").dependencies }.filterIsInstance<ExternalModuleDependency>()
            .filter { it.group !in bukkitCopies }.distinctBy { "${it.group}:${it.name}" }
            .forEach { dependency ->
                "compileOnly"(dependency.copy().apply { bukkitCopies.forEach { exclude(group = it) } })
            }
    }
}

// Velocity 4 and WorldEdit publish Java 25 libraries; the snippets are compiled, never run, and stay at 21.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}

// Canvas's API declares itself a Paper API, so Gradle will not resolve both; its own classes are taken out of the jar.
val canvasApi = configurations.create("canvasApi") {
    isTransitive = false
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
val canvasClasses = tasks.register<Sync>("canvasClasses") {
    from({ canvasApi.map { zipTree(it) } })
    include("io/canvasmc/**")
    into(layout.buildDirectory.dir("canvas-classes"))
}

dependencies {
    compileOnly(libs.paper.api.floor)
    canvasApi(libs.canvas.api)
    compileOnly(files(canvasClasses))
    ksp(project(":sculk-codegen-ksp"))
    implementation(libs.serialization.core)
    implementation(platform(libs.junit.bom))
    implementation(libs.junit.jupiter)
}

/**
 * Writes one source file per example; a Java example must be a whole class titled "Name.java". A fence opts out with
 * `nocompile` in its meta, for code that is wrong on purpose, or with `foreign`, for code written against another
 * library that a migration page compares.
 *
 * A Kotlin block of a page sees the page's prelude, `src/main/kotlin/docs/pages/<page>/`: its imports and `@file:`
 * annotations are copied into the block, and its declarations, in package `docs.pages.<page>`, are star-imported, so a
 * page states what its examples assume once and each example shows only its point. A block of statements, or of plain
 * `val`s, is the body of a suspending function in a `SculkPaperPlugin` subclass, as if written in the plugin; a block of
 * `override` members is that subclass's body. A prelude's `typealias SnippetHost`, or `host=<Class>` on a fence, names
 * another plugin class with a no-argument constructor, as Velocity examples need. Blocks sharing `group=<name>` are the files of one project built up step by step: each
 * step compiles with the newest version, up to that step, of every file the group names with `title="..."`. A group whose
 * titles are paths under `src/main/kotlin` is also written to [projects] exactly as a reader ends up with it, so a server
 * test can run it.
 */
@CacheableTask
abstract class ExtractDocSnippets : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pages: DirectoryProperty

    /** The page preludes, one package per page; [preludeSources] tracks their files. */
    @get:Internal
    abstract val preludes: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val preludeSources: ConfigurableFileCollection

    /** Markdown files outside the docs site whose every Kotlin block compiles, such as the README. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val alwaysCompiled: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:OutputDirectory
    abstract val projects: DirectoryProperty

    private class Block(
        val page: String,
        val line: Int,
        val code: List<String>,
        val group: String?,
        val title: String?,
        val section: String,
        val java: Boolean,
        val host: String?,
    )

    @TaskAction
    fun extract() {
        val out = output.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val finished = projects.get().asFile
        finished.deleteRecursively()
        finished.mkdirs()
        val root = pages.get().asFile
        val blocks = root.walkTopDown().filter { it.isFile && it.extension == "mdx" }.sortedBy { it.path }
            .filter { frontmatter(it.readText()).lines().any { line -> line.trim() == "compiled: true" } }
            .flatMap { file -> blocksOf(file.relativeTo(root).invariantSeparatorsPath.removeSuffix(".mdx"), file.readText()) }
            .toList() + alwaysCompiled.files.sortedBy { it.name }.flatMap { file -> blocksOf(file.nameWithoutExtension, file.readText()) }
        // Every page has its context package, so the star import resolves on a page that needs no context. The package
        // needs a class file: an incremental compile that recompiles only changed blocks finds the unchanged packages
        // among the classes of the last compile, and a file with nothing but a package line leaves none.
        blocks.map { it.page }.distinct().forEach { page ->
            val pkg = pageContext(page)
            out.resolve(pkg.replace('.', '/')).apply { mkdirs() }.resolve("Page.kt")
                .writeText("package $pkg\n\nprivate const val PAGE = \"$page\"\n")
        }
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
            files.filterKeys { it.startsWith("src/main/kotlin/") }.forEach { (title, file) ->
                finished.resolve("$group/$title").apply { parentFile.mkdirs() }.writeText(file.code.joinToString("\n", postfix = "\n"))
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
            if (Regex("\\b(nocompile|foreign)\\b").containsMatchIn(meta) || Regex("title=\"[^\"]*\\.kts\"").containsMatchIn(meta)) continue
            val group = Regex("\\bgroup=([\\w-]+)").find(meta)?.groupValues?.get(1)
            val title = Regex("\\btitle=\"([^\"]+)\"").find(meta)?.groupValues?.get(1)
            val host = Regex("\\bhost=(\\w+)").find(meta)?.groupValues?.get(1)
            found += Block(page, start + 1, body, group, title, section, java = lang == "java", host = host)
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
        val own = block.code.filter { it.startsWith("import ") || it.startsWith("@file:") }
        val names = own.mapNotNull(::importedName).toSet()
        // A prelude import the block repeats, or whose name the block imports from elsewhere, would be ambiguous.
        val prelude = preludeHeader(block.page).filter { it !in own && importedName(it) !in names }
        val imports = own + prelude
        val body = block.code.filterNot { it.startsWith("import ") || it.startsWith("@file:") || it.startsWith("package ") }
        val topLevel = body.filter { it.isNotBlank() && !it.first().isWhitespace() && it.first() != '}' && it.first() != ')' }
        // Plain vals with no function or class are steps of a body, which may suspend or return, not a file; a val that
        // names itself, such as a menu pushing itself, can only be a property.
        val code = topLevel.filterNot { it.startsWith("//") || it.startsWith("/*") || it.startsWith("*") }
        val locals = code.isNotEmpty() && code.all { it.startsWith("val ") || it.startsWith("var ") } && !refersToItself(body)
        val isFile = topLevel.all { declaration.containsMatchIn(it) } && !locals
        val isMembers = topLevel.any { it.startsWith("override ") }
        val source = buildString {
            append("// ${block.page}.mdx:${block.line}\n")
            imports.filter { it.startsWith("@file:") }.forEach { append(it).append('\n') }
            append("package $pkg\n\n")
            imports.filter { it.startsWith("import ") }.forEach { append(it).append('\n') }
            // The names a page states it assumes, such as sculk and player: src/main/kotlin/docs/given/Given.kt.
            // A star import loses to every explicit import and member, so a block that declares them keeps its own.
            append("import docs.given.*\n")
            append("import ${pageContext(block.page)}.*\n")
            append('\n')
            // Fragments are written inside the plugin, so they see its protected members as its own code does. A fence or a
            // page whose examples run elsewhere, such as on Velocity, names another plugin class with a no-argument constructor.
            val host = block.host ?: if (declaresHost(block.page)) "SnippetHost" else "studio.sculk.paper.SculkPaperPlugin"
            when {
                isFile -> body.forEach { append(it).append('\n') }
                isMembers -> {
                    append("private abstract class Snippet : $host() {\n")
                    body.forEach { append("    ").append(it).append('\n') }
                    append("}\n")
                }
                else -> {
                    append("private abstract class Snippet : $host() {\n")
                    append("    suspend fun snippet() {\n")
                    body.forEach { append("        ").append(it).append('\n') }
                    append("    }\n")
                    append("}\n")
                }
            }
        }
        dir.resolve(name).writeText(source)
    }

    private val headers = mutableMapOf<String, List<String>>()

    private fun preludeFiles(page: String): List<File> =
        preludes.get().asFile.resolve(identifier(page)).listFiles().orEmpty().filter { it.extension == "kt" }.sortedBy { it.name }

    private fun refersToItself(body: List<String>): Boolean {
        val starts = body.indices.filter { Regex("^va[lr] ").containsMatchIn(body[it]) } + body.size
        return starts.zipWithNext().any { (from, to) ->
            val name = Regex("^va[lr] (\\w+)").find(body[from])?.groupValues?.get(1) ?: return@any false
            // A comment line above the next val belongs to that val; its words are not a reference.
            val following = body.subList(from + 1, to).filterNot { it.trimStart().startsWith("//") }
            val initializer = (listOf(body[from].substringAfter(name)) + following).joinToString("\n")
            Regex("\\b$name\\b").containsMatchIn(initializer)
        }
    }

    private val hostAlias =Regex("^(internal )?typealias SnippetHost ")

    private fun declaresHost(page: String): Boolean = preludeFiles(page).any { file -> file.readLines().any(hostAlias::containsMatchIn) }

    /** The import and `@file:` lines of the page's prelude, in the order its files give them. */
    private fun preludeHeader(page: String): List<String> = headers.getOrPut(page) {
        preludeFiles(page).flatMap { file -> file.readLines().filter { (it.startsWith("import ") && !it.startsWith("import docs.")) || it.startsWith("@file:") } }
            .distinct()
    }

    private fun importedName(line: String): String? {
        val path = line.removePrefix("import ").trim().takeIf { line.startsWith("import ") } ?: return null
        return path.substringAfter(" as ", "").ifEmpty { path.substringAfterLast('.') }.takeIf { it != "*" }
    }

    private fun pageContext(page: String): String = "docs.pages.${identifier(page)}"

    private fun identifier(text: String): String = text.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
}

val extractDocSnippets = tasks.register<ExtractDocSnippets>("extractDocSnippets") {
    description = "Writes the Kotlin and Java examples of the compiled docs pages as sources."
    pages = rootProject.layout.projectDirectory.dir("docs/src/content/docs")
    alwaysCompiled.from(rootProject.layout.projectDirectory.file("README.md"))
    preludes = layout.projectDirectory.dir("src/main/kotlin/docs/pages")
    preludeSources.from(fileTree(preludes))
    output = layout.buildDirectory.dir("generated/docs-snippets")
    projects = layout.buildDirectory.dir("generated/docs-projects")
}

// The finished code of a page's file group, for the server tests that run it: the same text a reader copies.
listOf("first-plugin", "shop").forEach { group ->
    configurations.consumable(group) {
        outgoing.artifact(layout.buildDirectory.dir("generated/docs-projects/$group/src/main/kotlin")) { builtBy(extractDocSnippets) }
    }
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
        // Experimental API is a warning to a plugin author, not an error; a page says which calls are experimental.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
