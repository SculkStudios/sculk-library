package studio.sculk.maven;

import java.util.List;
import java.util.Set;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import studio.sculk.annotation.SculkInternal;
import studio.sculk.tooling.MinecraftVersions;
import studio.sculk.tooling.Packaging;
import studio.sculk.tooling.PluginFlavour;
import studio.sculk.tooling.PluginLayout;
import studio.sculk.tooling.SculkModules;
import studio.sculk.tooling.doctor.Coordinates;
import studio.sculk.tooling.doctor.Relocation;

/**
 * What every Sculk goal shares: the plugin's flavour, packaging and main class, and the project's resolved
 * dependencies read the way the Gradle plugin reads its configurations. The rules live in
 * {@code sculk-tooling-core}; this class only adapts Maven's model to them.
 */
@SculkInternal
public abstract class AbstractSculkMojo extends AbstractMojo {
    private static final Set<String> SHIPPED_SCOPES = Set.of(Artifact.SCOPE_COMPILE, Artifact.SCOPE_RUNTIME);

    /** The project being built. */
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    protected MavenProject project;

    /**
     * Which metadata file the plugin ships: {@code BUKKIT} for plugin.yml, {@code PAPER} for paper-plugin.yml,
     * {@code VELOCITY} for velocity-plugin.json.
     */
    @Parameter(property = "sculk.flavour", defaultValue = "BUKKIT")
    protected PluginFlavour flavour;

    /**
     * How libraries reach the server: {@code LIBRARY_LOADER}, where the server downloads compile-scope
     * dependencies, or {@code SHADE}, where maven-shade-plugin puts them into the jar. Defaults to
     * {@code LIBRARY_LOADER}, and to {@code SHADE} on Velocity, which has no library loader. {@code VELOCITY_RUNTIME}
     * is refused: the Gradle plugin alone builds against the proxy's shared Sculk plugin.
     */
    @Parameter(property = "sculk.packaging")
    protected Packaging packaging;

    /** The fully qualified name of the plugin's main class. Required. */
    @Parameter(property = "sculk.mainClass")
    protected String mainClass;

    /** The api-version of a Paper or Bukkit-style plugin. Defaults to 1.21.4, the oldest Paper Sculk supports. */
    @Parameter(property = "sculk.apiVersion", defaultValue = MinecraftVersions.SCULK_FLOOR)
    protected String apiVersion;

    /** The package shaded libraries are relocated under. Defaults to {@code libs} in the main class's package. */
    @Parameter(property = "sculk.relocationPrefix")
    protected String relocationPrefix;

    /** The Sculk module table this plugin was released with. */
    protected final SculkModules modules() {
        return SculkModules.Companion.bundled();
    }

    /** The packaging in effect, defaulted from the flavour. */
    protected final Packaging packaging() {
        return packaging != null ? packaging : PluginLayout.INSTANCE.defaultPackaging(flavour);
    }

    /**
     * Fails for {@code VELOCITY_RUNTIME}: leaving what the proxy's shared Sculk plugin carries out of the jar is
     * built into the Gradle plugin only; a Maven build shades and relocates.
     */
    protected final void requireSupportedPackaging() throws MojoFailureException {
        if (packaging() == Packaging.VELOCITY_RUNTIME) {
            throw new MojoFailureException(
                "<packaging>VELOCITY_RUNTIME</packaging> is supported by the Sculk Gradle plugin only; use SHADE in a Maven build.");
        }
    }

    /** The api-version written and checked; Velocity has none. */
    protected final String effectiveApiVersion() {
        return flavour == PluginFlavour.VELOCITY ? null : apiVersion;
    }

    /** The main class, or a failure naming the setting. */
    protected final String requireMainClass() throws MojoFailureException {
        if (mainClass == null || mainClass.isBlank()) {
            throw new MojoFailureException(
                "Set <mainClass>com.example.MyPlugin</mainClass> in the sculk-maven-plugin configuration: the plugin's main class.");
        }
        return mainClass;
    }

    /** Every resolved dependency that is a jar, in resolution order, test scope excluded. */
    protected final List<Artifact> jars() {
        return project.getArtifacts().stream()
            .filter(artifact -> "jar".equals(artifact.getArtifactHandler().getExtension()) && artifact.getFile() != null)
            .toList();
    }

    /** Whether the artifact reaches the plugin's runtime: compile or runtime scope, not provided. */
    protected static boolean isShipped(Artifact artifact) {
        return SHIPPED_SCOPES.contains(artifact.getScope());
    }

    /** The Sculk modules on the compile classpath, whatever their scope. */
    protected final List<Artifact> sculkModules() {
        return jars().stream().filter(artifact -> PluginLayout.SCULK_GROUP.equals(artifact.getGroupId())).toList();
    }

    /**
     * The libraries the server loads: under {@code LIBRARY_LOADER}, every compile- and runtime-scope jar except
     * what the server provides and the Sculk modules that link against another plugin, which are shaded.
     */
    protected final List<Artifact> loadedLibraries(SculkModules modules) throws MojoFailureException {
        if (PluginLayout.INSTANCE.shadesEverything(flavour, packaging())) {
            return List.of();
        }
        List<Artifact> libraries = project.getArtifacts().stream()
            .filter(AbstractSculkMojo::isShipped)
            .filter(artifact -> !"pom".equals(artifact.getArtifactHandler().getExtension()))
            .filter(artifact -> PluginLayout.INSTANCE.isLoadable(artifact.getGroupId(), artifact.getArtifactId(), modules))
            .toList();
        for (Artifact artifact : libraries) {
            String classifier = artifact.getClassifier();
            if (!"jar".equals(artifact.getArtifactHandler().getExtension()) || artifact.getFile() == null
                    || (classifier != null && !classifier.matches("[\\w.+-]*"))) {
                throw new MojoFailureException("Cannot load " + artifact + " as a Maven jar. Use SHADE with maven-shade-plugin.");
            }
        }
        return libraries;
    }

    /** The Sculk modules that must be inside the jar under {@code LIBRARY_LOADER}. */
    protected final List<Artifact> mustShade(SculkModules modules) {
        return sculkModules().stream()
            .filter(AbstractSculkMojo::isShipped)
            .filter(artifact -> modules.mustShade(artifact.getArtifactId()))
            .toList();
    }

    /** The relocations Sculk expects when every library is shaded; empty under the library loader. */
    protected final List<Relocation> expectedRelocations() throws MojoFailureException {
        if (!PluginLayout.INSTANCE.shadesEverything(flavour, packaging())) {
            return List.of();
        }
        String prefix = relocationPrefix;
        if (prefix == null || prefix.isBlank()) {
            prefix = PluginLayout.INSTANCE.defaultRelocationPrefix(requireMainClass());
        }
        if (prefix.isEmpty()) {
            throw new MojoFailureException("Set <relocationPrefix> or a main class in a package: shaded libraries are relocated under it.");
        }
        return PluginLayout.INSTANCE.relocations(prefix);
    }

    /** {@code group:name:version}, with a snapshot's base version, as the Doctor names the component. */
    protected static Coordinates coordinates(Artifact artifact) {
        return new Coordinates(artifact.getGroupId(), artifact.getArtifactId(), artifact.getBaseVersion());
    }
}
