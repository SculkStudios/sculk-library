package studio.sculk.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipFile;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import studio.sculk.annotation.SculkStable;
import studio.sculk.tooling.BuildTool;
import studio.sculk.tooling.MinecraftVersions;
import studio.sculk.tooling.SculkModules;
import studio.sculk.tooling.doctor.BuildChecks;
import studio.sculk.tooling.doctor.BuildFacts;
import studio.sculk.tooling.doctor.Coordinates;
import studio.sculk.tooling.doctor.DoctorReport;
import studio.sculk.tooling.doctor.JarFacts;
import studio.sculk.tooling.doctor.LoadedLibrary;
import studio.sculk.tooling.doctor.Relocation;
import studio.sculk.tooling.doctor.ShadedComponents;

/**
 * Runs the Doctor's build-time checks over the finished plugin jar and the resolved dependencies: Java level,
 * a second Kotlin, modules nothing loads, relocation collisions, shaded provided APIs and api-version. Writes
 * doctor.txt and doctor.json and fails the build when a check reports an error.
 */
@SculkStable
@Mojo(
    name = "doctor",
    defaultPhase = LifecyclePhase.VERIFY,
    requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
    threadSafe = true
)
public class DoctorMojo extends AbstractSculkMojo {
    /** The oldest Java the plugin's servers run. Defaults to 25 for Paper 26.x and Velocity, and to 21 otherwise. */
    @Parameter(property = "sculk.minimumJava")
    private Integer minimumJava;

    /** The jar to check. Defaults to the project's main artifact, which maven-shade-plugin replaces when it runs. */
    @Parameter(property = "sculk.pluginJar")
    private File pluginJar;

    /** Where doctor.txt and doctor.json are written. */
    @Parameter(defaultValue = "${project.build.directory}/sculk", required = true)
    private File reportDirectory;

    /** Skips the goal. */
    @Parameter(property = "sculk.doctor.skip", defaultValue = "false")
    private boolean skip;

    /** Maven creates the goal and injects its parameters. */
    public DoctorMojo() {
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping the Sculk Doctor.");
            return;
        }
        requireSupportedPackaging();
        SculkModules modules = modules();
        File jar = pluginJar();
        JarFacts plugin = JarFacts.Companion.scan(jar);
        List<Relocation> relocations = ShadeConfiguration.declaredRelocations(project);
        List<LoadedLibrary> libraries = loadedLibraries(modules).stream()
            .map(artifact -> new LoadedLibrary(coordinates(artifact), JarFacts.Companion.scan(artifact.getFile())))
            .toList();
        List<Coordinates> shaded = jars().stream()
            .filter(artifact -> ShadedComponents.INSTANCE.isShaded(plugin.getEntries(), entries(artifact.getFile()), relocations))
            .map(AbstractSculkMojo::coordinates)
            .toList();
        String compiledPaperApi = jars().stream()
            .filter(artifact -> "io.papermc.paper".equals(artifact.getGroupId()) && artifact.getArtifactId().endsWith("-api"))
            .map(Artifact::getVersion)
            .findFirst()
            .orElse(null);
        String api = effectiveApiVersion();
        BuildFacts facts = new BuildFacts(
            flavour,
            packaging(),
            api,
            compiledPaperApi,
            minimumJava != null ? minimumJava : MinecraftVersions.INSTANCE.minimumJava(flavour, api),
            plugin,
            libraries,
            shaded,
            sculkModules().stream().map(AbstractSculkMojo::coordinates).toList(),
            relocations,
            BuildTool.MAVEN
        );
        DoctorReport report = BuildChecks.INSTANCE.run(facts, modules);
        try {
            Files.createDirectories(reportDirectory.toPath());
            Files.writeString(reportDirectory.toPath().resolve("doctor.txt"), report.toText(), StandardCharsets.UTF_8);
            Files.writeString(reportDirectory.toPath().resolve("doctor.json"), report.toJson(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoExecutionException("Cannot write the Doctor reports to " + reportDirectory, exception);
        }
        if (report.getHasErrors()) {
            throw new MojoFailureException(report.toText());
        }
        if (report.getFindings().isEmpty()) {
            report.toText().lines().forEach(line -> getLog().info(line));
        } else {
            report.toText().lines().forEach(line -> getLog().warn(line));
        }
    }

    private File pluginJar() throws MojoFailureException {
        if (pluginJar != null) {
            return pluginJar;
        }
        File artifact = project.getArtifact() == null ? null : project.getArtifact().getFile();
        if (artifact != null && artifact.isFile()) {
            return artifact;
        }
        File built = new File(project.getBuild().getDirectory(), project.getBuild().getFinalName() + ".jar");
        if (!built.isFile()) {
            throw new MojoFailureException("There is no plugin jar at " + built + "; run the doctor goal after package, as it is by default.");
        }
        return built;
    }

    // Only the entry names are needed to tell whether a component went into the plugin jar.
    private static Set<String> entries(File file) {
        if (!file.isFile()) {
            return Set.of();
        }
        try (ZipFile zip = new ZipFile(file)) {
            return zip.stream().map(entry -> entry.getName()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        } catch (IOException exception) {
            return Set.of();
        }
    }
}
