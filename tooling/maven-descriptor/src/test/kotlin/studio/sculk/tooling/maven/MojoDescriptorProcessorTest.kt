package studio.sculk.tooling.maven

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.w3c.dom.Element
import java.io.File
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import javax.xml.parsers.DocumentBuilderFactory

class MojoDescriptorProcessorTest {
    @TempDir
    lateinit var directory: File

    private val options = listOf(
        "-Asculk.maven.name=Sample",
        "-Asculk.maven.description=A sample plugin",
        "-Asculk.maven.groupId=com.example",
        "-Asculk.maven.artifactId=sample-maven-plugin",
        "-Asculk.maven.version=1.0",
        "-Asculk.maven.goalPrefix=sample",
        "-Asculk.maven.requiredJavaVersion=21",
        "-Asculk.maven.requiredMavenVersion=3.9.0",
    )

    private class Compilation(val success: Boolean, val messages: String, val descriptor: File)

    private fun compile(vararg sources: Pair<String, String>, arguments: List<String> = options): Compilation {
        val sourceDirectory = directory.resolve("src")
        val files = sources.map { (path, text) ->
            sourceDirectory.resolve(path).apply { parentFile.mkdirs() }.apply { writeText(text.trimIndent()) }
        }
        val output = directory.resolve("classes").apply { mkdirs() }
        val compiler = ToolProvider.getSystemJavaCompiler()
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, null).use { manager ->
            val task = compiler.getTask(
                null,
                manager,
                diagnostics,
                listOf("-d", output.path, "-classpath", System.getProperty("java.class.path"), "-proc:full") + arguments,
                null,
                manager.getJavaFileObjectsFromFiles(files),
            )
            task.setProcessors(listOf(MojoDescriptorProcessor()))
            val success = task.call()
            return Compilation(
                success,
                diagnostics.diagnostics.joinToString("\n") {
                    it.getMessage(null)
                },
                output.resolve("META-INF/maven/plugin.xml"),
            )
        }
    }

    private val base = "sample/BaseMojo.java" to """
        package sample;

        import org.apache.maven.plugins.annotations.Parameter;

        public abstract class BaseMojo {
            /** Which file to write, such as {@code plugin.yml}. */
            @Parameter(property = "sample.flavour", defaultValue = "BUKKIT")
            protected String flavour;

            /** Hidden by the subclass. */
            @Parameter
            protected String shared;
        }
    """

    private val metadata = "sample/MetadataMojo.java" to """
        package sample;

        import java.io.File;
        import java.util.List;
        import org.apache.maven.plugins.annotations.LifecyclePhase;
        import org.apache.maven.plugins.annotations.Mojo;
        import org.apache.maven.plugins.annotations.Parameter;
        import org.apache.maven.plugins.annotations.ResolutionScope;

        /**
         * Writes the metadata.
         *
         * @since 1.0
         */
        @Mojo(name = "metadata", defaultPhase = LifecyclePhase.GENERATE_RESOURCES,
              requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe = true)
        public class MetadataMojo extends BaseMojo {
            /** The output directory. */
            @Parameter(defaultValue = "${'$'}{project.build.directory}/generated", required = true)
            private File outputDirectory;

            /** The authors. */
            @Parameter
            private List<String> authors;

            /** Overrides the base. */
            @Parameter(name = "shared", alias = "common")
            private String sharedValue;

            @Parameter(defaultValue = "${'$'}{project}", readonly = true, required = true)
            private Object project;

            @Parameter(property = "sample.skip")
            private boolean skip;
        }
    """

    private fun parse(file: File): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun Element.child(name: String): Element? =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().firstOrNull { it.tagName == name }

    private fun Element.children(name: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == name }

    private fun Element.text(name: String): String? = child(name)?.textContent

    @Test
    fun `a Mojo becomes a goal with its phase, resolution scope and Javadoc`() {
        val compilation = compile(base, metadata)
        assertTrue(compilation.success, compilation.messages)
        val plugin = parse(compilation.descriptor)
        assertEquals("sample", plugin.text("goalPrefix"))
        assertEquals("sample-maven-plugin", plugin.text("artifactId"))
        assertEquals("3.9.0", plugin.text("requiredMavenVersion"))
        val mojo = plugin.child("mojos")?.children("mojo")?.single() ?: error("no mojo")
        assertEquals("metadata", mojo.text("goal"))
        assertEquals("Writes the metadata.", mojo.text("description"))
        assertEquals("generate-resources", mojo.text("phase"))
        assertEquals("compile+runtime", mojo.text("requiresDependencyResolution"))
        assertEquals("sample.MetadataMojo", mojo.text("implementation"))
        assertEquals("true", mojo.text("threadSafe"))
        assertEquals("per-lookup", mojo.text("instantiationStrategy"))
        assertNull(mojo.child("requiresDependencyCollection"))
    }

    @Test
    fun `parameters carry their erased types, inherited ones included, and a subclass hides a base parameter`() {
        val compilation = compile(base, metadata)
        assertTrue(compilation.success, compilation.messages)
        val mojo = parse(compilation.descriptor).child("mojos")?.child("mojo") ?: error("no mojo")
        val parameters = mojo.child("parameters")?.children("parameter").orEmpty().associateBy { it.text("name") }
        assertEquals(listOf("authors", "flavour", "outputDirectory", "project", "shared", "skip"), parameters.keys.toList())
        assertEquals("java.util.List", parameters["authors"]?.text("type"))
        assertEquals("java.io.File", parameters["outputDirectory"]?.text("type"))
        assertEquals("boolean", parameters["skip"]?.text("type"))
        assertEquals("Which file to write, such as plugin.yml.", parameters["flavour"]?.text("description"))
        assertEquals("Overrides the base.", parameters["shared"]?.text("description"))
        assertEquals("common", parameters["shared"]?.text("alias"))
        assertEquals("false", parameters["project"]?.text("editable"))
        assertEquals("true", parameters["outputDirectory"]?.text("required"))

        val configuration = mojo.child("configuration") ?: error("no configuration")
        val flavour = configuration.child("flavour") ?: error("no flavour")
        assertEquals("java.lang.String", flavour.getAttribute("implementation"))
        assertEquals("BUKKIT", flavour.getAttribute("default-value"))
        assertEquals("\${sample.flavour}", flavour.textContent)
        assertEquals("\${project.build.directory}/generated", configuration.child("outputDirectory")?.getAttribute("default-value"))
        assertNull(configuration.child("authors"), "a parameter without property or default has no configuration entry")
    }

    @Test
    fun `an injected component is refused rather than dropped`() {
        val compilation = compile(
            "sample/ComponentMojo.java" to """
                package sample;

                import org.apache.maven.plugins.annotations.Component;
                import org.apache.maven.plugins.annotations.Mojo;

                @Mojo(name = "component")
                public class ComponentMojo {
                    @Component
                    private Object helper;
                }
            """,
        )
        assertFalse(compilation.success)
        assertTrue(compilation.messages.contains("@Component is not supported"), compilation.messages)
    }

    @Test
    fun `a descriptor without the plugin's coordinates is refused`() {
        val compilation = compile(base, metadata, arguments = options.filterNot { it.contains("goalPrefix") })
        assertFalse(compilation.success)
        assertTrue(compilation.messages.contains("-Asculk.maven.goalPrefix"), compilation.messages)
    }
}
