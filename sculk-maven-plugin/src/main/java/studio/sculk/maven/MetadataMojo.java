package studio.sculk.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import studio.sculk.annotation.SculkStable;
import studio.sculk.tooling.BuildTool;
import studio.sculk.tooling.LibraryFindings;
import studio.sculk.tooling.LibraryLoading;
import studio.sculk.tooling.PaperLoaderSource;
import studio.sculk.tooling.PluginFlavour;
import studio.sculk.tooling.PluginLayout;
import studio.sculk.tooling.PluginMetadata;
import studio.sculk.tooling.PluginMetadataFiles;
import studio.sculk.tooling.SculkModules;

/**
 * Writes plugin.yml, paper-plugin.yml or velocity-plugin.json from the configuration, listing the libraries
 * the server loads, and for a Paper plugin that loads libraries, the Java source of a PluginLoader that hands
 * them to Paper's MavenLibraryResolver. Fails with every problem at once when the configuration cannot
 * describe a valid plugin.
 */
@SculkStable
@Mojo(
    name = "metadata",
    defaultPhase = LifecyclePhase.GENERATE_RESOURCES,
    requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
    threadSafe = true
)
public class MetadataMojo extends AbstractSculkMojo {
    /** The plugin's name. Defaults to the project's artifactId. */
    @Parameter(property = "sculk.pluginName", defaultValue = "${project.artifactId}")
    private String pluginName;

    /** The Velocity plugin id. Defaults to the plugin name in lower case with other characters replaced by '-'. */
    @Parameter(property = "sculk.pluginId")
    private String pluginId;

    /** The plugin's version. Defaults to the project version. */
    @Parameter(property = "sculk.pluginVersion", defaultValue = "${project.version}")
    private String pluginVersion;

    /** The plugin's description. */
    @Parameter(property = "sculk.pluginDescription")
    private String pluginDescription;

    /** The plugin's authors. */
    @Parameter
    private List<String> authors;

    /** The plugin's website. */
    @Parameter(property = "sculk.website")
    private String website;

    /** Whether the plugin declares folia-supported: true. */
    @Parameter(property = "sculk.foliaSupported", defaultValue = "false")
    private boolean foliaSupported;

    /** The fully qualified name of a Paper plugin's PluginBootstrap. */
    @Parameter(property = "sculk.bootstrapper")
    private String bootstrapper;

    /** The class name of the generated Paper PluginLoader. Defaults to SculkLibraryLoader in the main class's package. */
    @Parameter(property = "sculk.loaderClass")
    private String loaderClass;

    /** The plugins this plugin depends on, each a {@code <pluginDependency>}. */
    @Parameter
    private List<PluginDependency> pluginDependencies;

    /** Extra repositories, id to URL, that a generated Paper loader resolves libraries from after Central. */
    @Parameter
    private Map<String, String> libraryRepositories;

    /** Where the metadata file is written; added to the project's resources. */
    @Parameter(defaultValue = "${project.build.directory}/generated-resources/sculk", required = true)
    private File outputDirectory;

    /** Where the Paper loader source is written; added to the project's compile source roots. */
    @Parameter(defaultValue = "${project.build.directory}/generated-sources/sculk", required = true)
    private File sourceOutputDirectory;

    /** Skips the goal. */
    @Parameter(property = "sculk.metadata.skip", defaultValue = "false")
    private boolean skip;

    /** Maven creates the goal and injects its parameters. */
    public MetadataMojo() {
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping the Sculk metadata.");
            return;
        }
        requireSupportedPackaging();
        String main = requireMainClass();
        SculkModules modules = modules();
        List<String> libraries = loadedLibraries(modules).stream().map(artifact -> {
            String classifier = artifact.getClassifier();
            if (classifier == null || classifier.isEmpty()) {
                return coordinates(artifact).toString();
            }
            return artifact.getGroupId() + ":" + artifact.getArtifactId() + ":jar:" + classifier + ":" + artifact.getBaseVersion();
        }).toList();
        boolean velocity = flavour == PluginFlavour.VELOCITY;
        String loader = flavour == PluginFlavour.PAPER && !libraries.isEmpty() ? loaderClass(main) : null;
        List<studio.sculk.tooling.PluginDependency> dependencies = pluginDependencies == null
            ? List.of()
            : pluginDependencies.stream().map(PluginDependency::toModel).toList();
        PluginMetadata metadata = new PluginMetadata(
            flavour,
            pluginName,
            pluginVersion,
            main,
            velocity ? (pluginId != null ? pluginId : PluginMetadataFiles.INSTANCE.velocityId(pluginName)) : null,
            effectiveApiVersion(),
            pluginDescription,
            authors == null ? List.of() : authors,
            website,
            foliaSupported && !velocity,
            bootstrapper,
            loader,
            dependencies,
            flavour == PluginFlavour.BUKKIT ? libraries : List.of()
        );
        LinkedHashSet<String> problems = new LinkedHashSet<>(
            modules.problems(flavour, sculkModules().stream().map(artifact -> artifact.getArtifactId()).toList()));
        if (pluginDependencies != null && pluginDependencies.stream().anyMatch(dependency -> dependency.name() == null)) {
            problems.add("Every <pluginDependency> needs a <name>.");
        }
        problems.addAll(PluginMetadataFiles.INSTANCE.problems(metadata));
        boolean extraRepositories = libraryRepositories != null && !libraryRepositories.isEmpty();
        LibraryFindings loading = LibraryLoading.INSTANCE.check(flavour, libraries, List.of(), extraRepositories, BuildTool.MAVEN);
        loading.getWarnings().forEach(getLog()::warn);
        problems.addAll(loading.getErrors());
        if (!problems.isEmpty()) {
            List<String> lines = new ArrayList<>();
            problems.forEach(problem -> lines.add("  - " + problem));
            throw new MojoFailureException("The sculk-maven-plugin configuration cannot describe this plugin:\n" + String.join("\n", lines));
        }

        Path metadataFile = outputDirectory.toPath().resolve(flavour.getMetadataFile());
        Path record = Path.of(project.getBuild().getDirectory(), "sculk", "descriptor.sha256");
        removePreviousDescriptor(record);
        recreate(outputDirectory.toPath());
        write(metadataFile, PluginMetadataFiles.INSTANCE.write(metadata));
        write(record, flavour.getMetadataFile() + " " + digest(metadataFile));
        addResourceDirectory(outputDirectory);
        getLog().info("Wrote " + flavour.getMetadataFile() + " with " + metadata.getLibraries().size() + " libraries.");

        recreate(sourceOutputDirectory.toPath());
        if (loader != null) {
            Path source = sourceOutputDirectory.toPath().resolve(loader.replace('.', '/') + ".java");
            Map<String, String> repositories = libraryRepositories == null ? Map.of() : libraryRepositories;
            write(source, PaperLoaderSource.INSTANCE.write(loader, libraries, repositories));
            project.addCompileSourceRoot(sourceOutputDirectory.getAbsolutePath());
            getLog().info("Wrote " + loader + ", which loads " + libraries.size() + " libraries.");
        }
    }

    // The resources phase can leave an old generated descriptor in classes when the flavour changes without a clean.
    private void removePreviousDescriptor(Path record) throws MojoExecutionException, MojoFailureException {
        if (!Files.isRegularFile(record)) {
            return;
        }
        try {
            String previous = Files.readString(record);
            for (PluginFlavour candidate : PluginFlavour.values()) {
                String name = candidate.getMetadataFile();
                if (candidate == flavour || !previous.startsWith(name + " ")) {
                    continue;
                }
                Path destination = Path.of(project.getBuild().getOutputDirectory(), name);
                if (!Files.exists(destination)) {
                    return;
                }
                if (!previous.equals(name + " " + digest(destination))) {
                    throw new MojoFailureException("The previous descriptor " + destination
                        + " was modified. Save any edits in src/main/resources and run mvn clean package.");
                }
                Files.delete(destination);
            }
        } catch (IOException exception) {
            throw new MojoExecutionException("Cannot check the previous plugin descriptor. Run mvn clean package.", exception);
        }
    }

    private static String digest(Path file) throws MojoExecutionException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new MojoExecutionException("Cannot fingerprint " + file, exception);
        }
    }

    private String loaderClass(String main) {
        return loaderClass != null && !loaderClass.isBlank() ? loaderClass : PluginLayout.INSTANCE.defaultLoaderClass(main);
    }

    private void addResourceDirectory(File directory) {
        String path = directory.getAbsolutePath();
        boolean present = project.getResources().stream()
            .anyMatch(resource -> new File(resource.getDirectory()).getAbsolutePath().equals(path));
        if (!present) {
            Resource resource = new Resource();
            resource.setDirectory(path);
            project.addResource(resource);
        }
    }

    // Output from an earlier build with another flavour or main class must not linger and be packaged.
    private static void recreate(Path directory) throws MojoExecutionException {
        try {
            if (Files.exists(directory)) {
                try (Stream<Path> paths = Files.walk(directory)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
            Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new MojoExecutionException("Cannot clear " + directory, exception);
        }
    }

    private static void write(Path file, String text) throws MojoExecutionException {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoExecutionException("Cannot write " + file, exception);
        }
    }
}
