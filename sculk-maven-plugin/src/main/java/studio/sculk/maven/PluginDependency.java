package studio.sculk.maven;

import studio.sculk.annotation.SculkStable;
import studio.sculk.tooling.LoadOrder;

/**
 * A {@code <pluginDependency>} in the sculk-maven-plugin configuration: another plugin this plugin depends
 * on, with the same defaults as the Gradle plugin's {@code pluginDependency}. On Velocity, {@code name} is
 * the other plugin's id.
 */
@SculkStable
public class PluginDependency {
    /** The other plugin's name. Required. */
    private String name;

    /** Whether the server refuses to load this plugin without it. */
    private boolean required = true;

    /** When it loads relative to this plugin: {@code BEFORE}, {@code AFTER} or {@code OMIT}. */
    private LoadOrder load = LoadOrder.BEFORE;

    /** Whether a Paper plugin sees its classes. */
    private boolean joinClasspath = true;

    /** Whether a Paper plugin needs it during bootstrap rather than at server load. */
    private boolean bootstrap;

    /** Maven creates the entry and sets its fields from the configuration. */
    public PluginDependency() {
    }

    /** The tooling core's model of this dependency. */
    studio.sculk.tooling.PluginDependency toModel() {
        return new studio.sculk.tooling.PluginDependency(name == null ? "" : name, required, load, joinClasspath, bootstrap);
    }

    /** The other plugin's name, or null when the configuration omits it. */
    String name() {
        return name;
    }
}
