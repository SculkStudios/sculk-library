package studio.sculk.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import studio.sculk.annotation.SculkStable;
import studio.sculk.tooling.PluginLayout;
import studio.sculk.tooling.SculkModules;
import studio.sculk.tooling.doctor.Relocation;

/**
 * Prints the maven-shade-plugin configuration this plugin needs and writes it to a file: under the library
 * loader, only the Sculk modules that link against another plugin's API; under SHADE and on Velocity, every
 * compile-scope library with Sculk and Kotlin relocated under the plugin's package. Paste it into the POM;
 * the doctor goal checks the jar it produces.
 */
@SculkStable
@Mojo(name = "relocations", requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME, threadSafe = true)
public class RelocationsMojo extends AbstractSculkMojo {
    /** Where the configuration is written. */
    @Parameter(defaultValue = "${project.build.directory}/sculk/maven-shade-plugin.xml", required = true)
    private File outputFile;

    /** Maven creates the goal and injects its parameters. */
    public RelocationsMojo() {
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        requireSupportedPackaging();
        SculkModules modules = modules();
        boolean shadesEverything = PluginLayout.INSTANCE.shadesEverything(flavour, packaging());
        List<String> includes = shadesEverything
            ? List.of()
            : mustShade(modules).stream().map(artifact -> artifact.getGroupId() + ":" + artifact.getArtifactId()).toList();
        List<Relocation> relocations = expectedRelocations();
        String ownPackage = mainClass == null ? "" : PluginLayout.INSTANCE.mainPackage(mainClass);
        String text;
        if (!shadesEverything && includes.isEmpty()) {
            text = "<!-- Nothing to shade: under LIBRARY_LOADER the server loads every library, so maven-shade-plugin is not needed. -->\n";
        } else {
            text = ShadeConfiguration.pluginXml(includes, relocations, ownPackage);
        }
        try {
            Files.createDirectories(outputFile.toPath().getParent());
            Files.writeString(outputFile.toPath(), text, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoExecutionException("Cannot write " + outputFile, exception);
        }
        getLog().info("maven-shade-plugin configuration for " + packaging() + " (also in " + outputFile + "):");
        text.lines().forEach(line -> getLog().info(line));
    }
}
