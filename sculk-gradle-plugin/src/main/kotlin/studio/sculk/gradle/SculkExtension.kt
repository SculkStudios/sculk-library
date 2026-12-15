package studio.sculk.gradle

import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.LoadOrder
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.pack.GlyphDeclaration
import studio.sculk.tooling.pack.PackEmbedding
import javax.inject.Inject

/**
 * The `sculk { }` block: what the plugin is, which Sculk modules it uses and how they reach the server.
 * Every value is lazy, so it may be set anywhere in the build script.
 */
@SculkStable
public abstract class SculkExtension @Inject constructor(objects: ObjectFactory) {
    /** The Sculk version every module and the BOM resolve at. Defaults to this plugin's own version. */
    public abstract val sculkVersion: Property<String>

    /** Which metadata file to generate. Defaults to [PluginFlavour.BUKKIT]. */
    public abstract val flavour: Property<PluginFlavour>

    /**
     * How libraries reach the server. Defaults to [Packaging.LIBRARY_LOADER], and to [Packaging.SHADE] on Velocity, where
     * [Packaging.VELOCITY_RUNTIME] instead depends on the proxy's shared `sculk` plugin and ships none of what it carries.
     */
    public abstract val packaging: Property<Packaging>

    /** The plugin's name. Defaults to the project name. */
    public abstract val pluginName: Property<String>

    /** The Velocity plugin id. Defaults to [pluginName] in lower case with other characters replaced by `-`. */
    public abstract val pluginId: Property<String>

    /** The plugin's version. Defaults to the project version. */
    public abstract val pluginVersion: Property<String>

    /** The fully qualified name of the plugin's main class. Required. */
    public abstract val mainClass: Property<String>

    /** The `api-version` of a Paper or Bukkit-style plugin. Defaults to `1.21.4`, the oldest Paper Sculk supports. */
    public abstract val apiVersion: Property<String>

    /** The plugin's description. */
    public abstract val pluginDescription: Property<String>

    /** The plugin's authors. */
    public abstract val authors: ListProperty<String>

    /** The plugin's website. */
    public abstract val website: Property<String>

    /** Whether the plugin declares `folia-supported: true`. Defaults to false. */
    public abstract val foliaSupported: Property<Boolean>

    /** The fully qualified name of a Paper plugin's `PluginBootstrap`. */
    public abstract val bootstrapper: Property<String>

    /** The class name of the generated Paper `PluginLoader`. Defaults to `SculkLibraryLoader` in the main class's package. */
    public abstract val loaderClass: Property<String>

    /** The package shaded libraries are relocated under. Defaults to `libs` in the main class's package. */
    public abstract val relocationPrefix: Property<String>

    /** The oldest Java the plugin's servers run. Defaults to 25 for Paper 26.x and Velocity, and to 21 otherwise. */
    public abstract val minimumJava: Property<Int>

    /** The Sculk modules the plugin uses, by artifact name; add them with [module] or [modules]. */
    public abstract val modules: SetProperty<String>

    /** Extra repositories, id to URL, that a generated Paper loader resolves libraries from after Central. */
    public abstract val libraryRepositories: MapProperty<String, String>

    /** The plugins this plugin depends on, by name. */
    public val pluginDependencies: NamedDomainObjectContainer<PluginDependencySpec> =
        objects.domainObjectContainer(PluginDependencySpec::class.java)

    /** The server versions the run tasks start. */
    public val servers: ServersSpec = objects.newInstance(ServersSpec::class.java)

    /** How the run tasks start a server for development. */
    public val dev: DevSpec = objects.newInstance(DevSpec::class.java)

    /** The resource pack built from `src/main/resourcepack`, if the plugin has one. */
    public val resourcePack: ResourcePackSpec = objects.newInstance(ResourcePackSpec::class.java)

    /** What `sculkCompatibility` and the Doctor's SD007 and SD008 leave out. */
    public val compatibility: CompatibilitySpec = objects.newInstance(CompatibilitySpec::class.java)

    /** The translation bundles `sculkTranslations` checks. */
    public val translations: TranslationsSpec = objects.newInstance(TranslationsSpec::class.java)

    /** Metrics the build adds to the plugin: bStats, shaded and relocated into the plugin's package. */
    public val metrics: MetricsSpec = objects.newInstance(MetricsSpec::class.java)

    /** Uses the Sculk module [name], written with or without the `sculk-` prefix: `"commands-paper"`. */
    public fun module(name: String) {
        modules.add(if (name.startsWith("sculk-")) name else "sculk-$name")
    }

    /** Uses every Sculk module in [names]. */
    public fun modules(vararg names: String) {
        names.forEach(::module)
    }

    /** Lets a generated Paper loader resolve libraries from the repository [url] as well, after Central. */
    public fun libraryRepository(id: String, url: String) {
        libraryRepositories.put(id, url)
    }

    /** Declares a required dependency on the plugin [name] with no load order. */
    public fun pluginDependency(name: String) {
        pluginDependencies.maybeCreate(name)
    }

    /** Declares a dependency on the plugin [name], configured by [action]. */
    public fun pluginDependency(name: String, action: Action<PluginDependencySpec>) {
        action.execute(pluginDependencies.maybeCreate(name))
    }

    /** Configures the server versions the run tasks start. */
    public fun servers(action: Action<ServersSpec>) {
        action.execute(servers)
    }

    /** Configures how the run tasks start a server for development. */
    public fun dev(action: Action<DevSpec>) {
        action.execute(dev)
    }

    /** Configures the resource pack build. */
    public fun resourcePack(action: Action<ResourcePackSpec>) {
        action.execute(resourcePack)
    }

    /** Configures the compatibility report. */
    public fun compatibility(action: Action<CompatibilitySpec>) {
        action.execute(compatibility)
    }

    /** Configures the translation check. */
    public fun translations(action: Action<TranslationsSpec>) {
        action.execute(translations)
    }

    /** Configures metrics. */
    public fun metrics(action: Action<MetricsSpec>) {
        action.execute(metrics)
    }

    /** Whether `sculk-codegen-ksp` compiles the plugin's `@Command`, `@Listen` and `@Observe` declarations; set by [codegen]. */
    @SculkExperimental
    public abstract val codegen: Property<Boolean>

    /**
     * Compiles the plugin's annotated commands and listeners with `sculk-codegen-ksp` at [sculkVersion]: puts the
     * annotations on the compile classpath only and the processor on `ksp`. The build must apply the KSP Gradle
     * plugin, `com.google.devtools.ksp`, itself; without it the build fails and says so.
     */
    @SculkExperimental
    public fun codegen() {
        codegen.set(true)
    }

    /** Whether every Kotlin compilation opts in to `@SculkExperimental`; set by [optInExperimental]. Defaults to false. */
    @SculkStable
    public abstract val optInExperimental: Property<Boolean>

    /**
     * Lets every Kotlin source set use `@SculkExperimental` API without `@OptIn`: adds
     * `-opt-in=studio.sculk.annotation.SculkExperimental` to each Kotlin compilation. Has no effect on Java, and none
     * until the build applies the Kotlin JVM plugin.
     */
    @SculkStable
    public fun optInExperimental() {
        optInExperimental.set(true)
    }

    /** Whether a shading plugin jar leaves out shaded classes it never reaches; set by [minimize]. Defaults to false. */
    @SculkExperimental
    public abstract val minimize: Property<Boolean>

    /** The libraries [minimize] keeps whole besides its own rules, as `group` or `group:name`. */
    @SculkExperimental
    public abstract val minimizeKeeps: SetProperty<String>

    /**
     * Under [Packaging.SHADE], and on Velocity unless the plugin uses [Packaging.VELOCITY_RUNTIME], leaves out the
     * classes of shaded libraries that the plugin's own classes never reach in bytecode. A library is kept whole when
     * it is Kotlin or kotlinx, provides services through `META-INF/services`, carries kotlinx.serialization's generated
     * serializers, loads classes by name, as sculk-core and Sculk's packet backends do, or is named in [keepWhole] as
     * `group` or `group:name`; whatever a library kept whole reaches stays too. The adapter each Sculk integration
     * module names in its call to `IntegrationLoader.load` is kept, with whatever it reaches. A class reached only
     * through reflection on a name from outside those libraries is removed, and loading it fails at run time with
     * `NoClassDefFoundError`. No effect under [Packaging.LIBRARY_LOADER].
     */
    @SculkExperimental
    public fun minimize(vararg keepWhole: String) {
        minimize.set(true)
        minimizeKeeps.addAll(*keepWhole)
    }

    /** How the plugin's own classes are obfuscated; nothing is until [obfuscate] is called. */
    @SculkExperimental
    public val obfuscation: ObfuscationSpec = objects.newInstance(ObfuscationSpec::class.java)

    /** The plugin's own checks of its finished jar, and the probe `sculkProbe` runs from it. */
    @SculkExperimental
    public val doctor: DoctorSpec = objects.newInstance(DoctorSpec::class.java)

    /**
     * Renames the plugin's own classes with ProGuard after shading, under every packaging, configured by [action]; see
     * [ObfuscationSpec]. The jar `build` writes is obfuscated, the shaded jar before it gets the `unobfuscated`
     * classifier, and the run tasks start that one. Libraries, Sculk and Kotlin are never renamed.
     */
    @SculkExperimental
    public fun obfuscate(action: Action<ObfuscationSpec>) {
        obfuscation.enabled.set(true)
        action.execute(obfuscation)
    }

    /** Renames the plugin's own classes with ProGuard after shading, with Sculk's keep rules only. */
    @SculkExperimental
    public fun obfuscate() {
        obfuscation.enabled.set(true)
    }

    /** Configures the plugin's own checks of its finished jar and its probe. */
    @SculkExperimental
    public fun doctor(action: Action<DoctorSpec>) {
        action.execute(doctor)
    }

    /** The class `sculkDocsManifest` runs from the test class path; set by [docsManifest]. */
    @SculkExperimental
    public abstract val docsManifestClass: Property<String>

    /**
     * Has `sculkDocsManifest` write `build/sculk/docs-manifest.json` from [className]'s public `manifest()`, a static
     * method, a method of a Kotlin `object` or a top-level function of a file whose facade is [className], returning a
     * `studio.sculk.docs.DocsManifest`. It runs on the test runtime class path, so it may live in test sources.
     */
    @SculkExperimental
    public fun docsManifest(className: String) {
        docsManifestClass.set(className)
    }
}

/**
 * The plugin's resource pack: `sculkResourcePack` validates [source], zips it reproducibly, computes its SHA-1 and
 * puts it, or its SHA-1 and [url], into the jar for `sculk-resourcepack`'s `BundledPack`; `generateSculkAssets`
 * writes [assetsClass], constants for the pack's sounds, fonts, glyphs and item models. Declared [glyph]s and the
 * [shiftFont] are added to the source through the pack model's builder, and the pack is checked against the
 * version rules for its formats. Nothing runs while [source] is empty or missing.
 */
@SculkStable
public abstract class ResourcePackSpec {
    /** The unpacked pack. Defaults to `src/main/resourcepack`. */
    public abstract val source: DirectoryProperty

    /** The pack's name in the jar and at its host: 1 to 64 of `a-z`, `0-9`, `_`, `-`, `.`. Defaults to the plugin id. */
    public abstract val packName: Property<String>

    /** The description a generated `pack.mcmeta` carries. Defaults to the plugin name. */
    public abstract val description: Property<String>

    /** The oldest pack format the pack claims, such as `46`. Defaults to the format of the plugin's `apiVersion`. */
    public abstract val minFormat: Property<String>

    /** The newest pack format the pack claims, such as `97.1`. Defaults to the newest Minecraft version Sculk is tested on. */
    public abstract val maxFormat: Property<String>

    /** How the pack reaches the jar. Defaults to [PackEmbedding.ZIP]. */
    public abstract val embedding: Property<PackEmbedding>

    /**
     * Where the pack is uploaded, for [PackEmbedding.HASH_AND_URL]; `{sha1}` is replaced by the pack's SHA-1, so a
     * content-addressed URL changes with every new build.
     */
    public abstract val url: Property<String>

    /** The largest single file the pack may hold, in bytes. Defaults to 8 MiB. */
    public abstract val maxFileSize: Property<Long>

    /** Whether `generateSculkAssets` writes typed assets into the Kotlin sources. Defaults to true. */
    public abstract val typedAssets: Property<Boolean>

    /** The fully qualified name of the generated assets object. Defaults to `Assets` in the main class's package. */
    public abstract val assetsClass: Property<String>

    /** The glyphs declared with [glyph], one encoded declaration each; add to it only through [glyph]. */
    public abstract val glyphDeclarations: ListProperty<String>

    /** The font declared glyphs are drawn in, `namespace:path`. Defaults to `<packName>:glyphs`. */
    public abstract val glyphFont: Property<String>

    /** Whether the pack carries the shift font `<shift:N>` draws with (`sculk:shift`). Defaults to false. */
    public abstract val shiftFont: Property<Boolean>

    /**
     * Declares the glyph [name], drawn by `<glyph:name>` once the plugin installs `BundledPack.glyphs()` with
     * `Text.withGlyphs`: the whole PNG [texture] (`namespace:path.png` under `textures/`, in the pack source) as one
     * character of [glyphFont], [height] pixels tall and [ascent] above the baseline. The build assigns its
     * character, measures its advance, writes the font and adds `Assets.GlyphTags`.
     */
    public fun glyph(name: String, texture: String, ascent: Int, height: Int) {
        glyphDeclarations.add(GlyphDeclaration(name, texture, ascent, height).encode())
    }

    /** Declares the glyph [name], 8 pixels tall; see the four-argument overload. */
    public fun glyph(name: String, texture: String, ascent: Int) {
        glyph(name, texture, ascent, GlyphDeclaration.DEFAULT_HEIGHT)
    }
}

/** What the compatibility report and the Doctor leave out, for Paper API the plugin guards itself. */
@SculkStable
public abstract class CompatibilitySpec {
    /** Classes (`org.bukkit.Foo`), packages ending in `.` (`io.papermc.paper.datacomponent.`) and members (`org.bukkit.Foo#bar`). */
    public abstract val ignored: ListProperty<String>

    /** Leaves [symbol] out: a class, a package ending in `.`, or `Class#member`. */
    public fun ignore(symbol: String) {
        ignored.add(symbol)
    }
}

/**
 * The plugin's translation bundles, `messages_<language>[_<COUNTRY>].properties` in [directory], as `sculk-text`'s
 * `TranslationFiles.load` reads them from the jar; `sculkTranslations` checks every locale against [defaultLocale].
 */
@SculkStable
public abstract class TranslationsSpec {
    /** The directory holding the bundles. Defaults to `src/main/resources/lang`. */
    public abstract val directory: DirectoryProperty

    /** The locale the plugin passes to `TranslationFiles.load`, as `en` or `en_US`. Defaults to `en`. */
    public abstract val defaultLocale: Property<String>

    /** The plugin's own theme styles, which translations may use freely; `Theme.DEFAULT`'s styles always are. */
    public abstract val styles: SetProperty<String>

    /** Lets translations use the theme style [name] where the default text does not. */
    public fun style(name: String) {
        styles.add(name)
    }
}

/**
 * bStats for the plugin: with a [serviceId], the build adds `bstats-bukkit` (Paper and Bukkit-style) or
 * `bstats-velocity` to `implementation`, relocates `org.bstats` to `bstats` under the relocation prefix, and generates
 * [metricsClass], whose `start` the plugin calls once it is enabled.
 */
@SculkStable
public abstract class MetricsSpec {
    /** The plugin's service id on bStats; nothing is added without one. */
    public abstract val serviceId: Property<Int>

    /** The bStats client version. Defaults to the one this Sculk was released with. */
    public abstract val bstatsVersion: Property<String>

    /** The fully qualified name of the generated class. Defaults to `SculkMetrics` in the main class's package. */
    public abstract val metricsClass: Property<String>

    /** Sends the plugin's metrics to bStats as service [serviceId], the number on the plugin's bStats page. */
    public fun bstats(serviceId: Int) {
        this.serviceId.set(serviceId)
    }
}

/** A dependency on another plugin. On Velocity, its name is the other plugin's id. */
@SculkStable
public abstract class PluginDependencySpec @Inject constructor(private val dependencyName: String) : Named {
    /** Whether the server refuses to load this plugin without it. Defaults to true. */
    public abstract val required: Property<Boolean>

    /** When it loads relative to this plugin. Defaults to [LoadOrder.BEFORE]. */
    public abstract val load: Property<LoadOrder>

    /** Whether a Paper plugin sees its classes. Defaults to true. */
    public abstract val joinClasspath: Property<Boolean>

    /** Whether a Paper plugin needs it during bootstrap rather than at server load. Defaults to false. */
    public abstract val bootstrap: Property<Boolean>

    init {
        required.convention(true)
        load.convention(LoadOrder.BEFORE)
        joinClasspath.convention(true)
        bootstrap.convention(false)
    }

    override fun getName(): String = dependencyName
}

/**
 * How `runServer`, `runFolia` and `runVelocity` start a server for development. Paper refuses `/reload` and a plugin's
 * class loader cannot be replaced safely, so a changed plugin is picked up by hot swap into the running JVM, or by a
 * restart.
 */
@SculkStable
public abstract class DevSpec {
    /** Whether the run tasks pass `-Dsculk.development=true`, which turns Sculk's development checks on. Defaults to true. */
    public abstract val developmentChecks: Property<Boolean>

    /**
     * Whether `runServer` and `runFolia` start on the JetBrains Runtime with `-XX:+AllowEnhancedClassRedefinition`, so
     * a debugger attached through `--debug-jvm` can reload changed classes, new methods and fields included, without
     * a restart. The toolchain is resolved like any Gradle toolchain, so the build needs a resolver such as foojay's.
     * Ignored, with a warning, when the plugin shades and relocates its libraries. Defaults to false.
     */
    public abstract val hotswap: Property<Boolean>
}

/** Which server builds `runServer`, `runFolia` and `runVelocity` start; defaults are the builds Sculk is tested on. */
@SculkStable
public abstract class ServersSpec {
    /** The Paper version `runServer` starts. */
    public abstract val paperVersion: Property<String>

    /** The Paper build `runServer` starts. */
    public abstract val paperBuild: Property<Int>

    /** The Folia version `runFolia` starts. */
    public abstract val foliaVersion: Property<String>

    /** The Folia build `runFolia` starts. */
    public abstract val foliaBuild: Property<Int>

    /** The Velocity version `runVelocity` starts. */
    public abstract val velocityVersion: Property<String>

    /** The Velocity build `runVelocity` starts. */
    public abstract val velocityBuild: Property<Int>
}
