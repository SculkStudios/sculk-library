package studio.sculk.gradle

import com.github.jengelman.gradle.plugins.shadow.relocation.SimpleRelocator
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.KotlinModuleMetadataTransformer
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ModuleDependency
import org.gradle.api.artifacts.ResolvedDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.gradle.language.base.plugins.LifecycleBasePlugin
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.MinecraftVersions
import studio.sculk.tooling.MinimizeRules
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginDependency
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.PluginLayout
import studio.sculk.tooling.PluginMetadataFiles
import studio.sculk.tooling.SculkModules
import studio.sculk.tooling.doctor.PluginJarCheck
import studio.sculk.tooling.metrics.BStats
import studio.sculk.tooling.obfuscate.Obfuscation
import studio.sculk.tooling.pack.PackEmbedding
import studio.sculk.tooling.pack.PackFormats
import studio.sculk.tooling.pack.PackSettings
import xyz.jpenilla.runpaper.RunPaperExtension
import xyz.jpenilla.runpaper.task.RunServer
import xyz.jpenilla.runtask.service.DownloadsAPIService
import xyz.jpenilla.runvelocity.task.RunVelocity

/**
 * `studio.sculk`: generates plugin metadata from the `sculk { }` block, resolves Sculk through its BOM, loads
 * libraries through the server's library loader or shades and relocates them, registers run tasks and the
 * Doctor. Applies `java`, Shadow, run-paper and run-velocity.
 */
@SculkStable
public abstract class SculkPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        listOf("java", SHADOW, "xyz.jpenilla.run-paper", "xyz.jpenilla.run-velocity").forEach(project.pluginManager::apply)
        val sculk = project.extensions.create(EXTENSION, SculkExtension::class.java)
        applyConventions(project, sculk)
        val classpaths = configureDependencies(project, sculk)
        configureTasks(project, sculk, classpaths)
        configureRunTasks(project, sculk)
        configureCodegen(project, sculk)
        configureOptIn(project, sculk)
        registerDocsManifest(project, sculk)
    }

    private fun applyConventions(project: Project, sculk: SculkExtension) {
        sculk.sculkVersion.convention(Defaults.sculkVersion)
        sculk.flavour.convention(PluginFlavour.BUKKIT)
        sculk.packaging.convention(sculk.flavour.map(PluginLayout::defaultPackaging))
        sculk.pluginName.convention(project.name)
        sculk.pluginId.convention(sculk.pluginName.map(PluginMetadataFiles::velocityId))
        sculk.pluginVersion.convention(project.provider { project.version.toString() })
        sculk.apiVersion.convention(MinecraftVersions.SCULK_FLOOR)
        sculk.foliaSupported.convention(false)
        sculk.loaderClass.convention(sculk.mainClass.map(PluginLayout::defaultLoaderClass))
        sculk.relocationPrefix.convention(sculk.mainClass.map(PluginLayout::defaultRelocationPrefix))
        sculk.minimumJava.convention(
            sculk.flavour.zip(sculk.apiVersion.orElse("")) { flavour, api ->
                MinecraftVersions.minimumJava(flavour, api.ifEmpty { null })
            },
        )
        sculk.servers.paperVersion.convention(Defaults.paperVersion)
        sculk.servers.paperBuild.convention(Defaults.paperBuild)
        sculk.servers.foliaVersion.convention(Defaults.foliaVersion)
        sculk.servers.foliaBuild.convention(Defaults.foliaBuild)
        sculk.servers.velocityVersion.convention(Defaults.velocityVersion)
        sculk.servers.velocityBuild.convention(Defaults.velocityBuild)
        val pack = sculk.resourcePack
        pack.source.convention(project.layout.projectDirectory.dir("src/main/resourcepack"))
        pack.packName.convention(sculk.pluginId)
        pack.description.convention(sculk.pluginName)
        pack.minFormat.convention(sculk.apiVersion.map { PackFormats.forVersion(it).toString() })
        pack.maxFormat.convention(PackFormats.NEWEST.toString())
        pack.embedding.convention(PackEmbedding.ZIP)
        pack.maxFileSize.convention(PackSettings.DEFAULT_MAX_FILE_BYTES)
        pack.typedAssets.convention(true)
        pack.glyphFont.convention(pack.packName.map { "$it:glyphs" })
        pack.shiftFont.convention(false)
        sculk.translations.directory.convention(project.layout.projectDirectory.dir("src/main/resources/lang"))
        sculk.translations.defaultLocale.convention("en")
        sculk.dev.developmentChecks.convention(true)
        sculk.dev.hotswap.convention(false)
        sculk.metrics.bstatsVersion.convention(BStats.VERSION)
        sculk.metrics.metricsClass.convention(sculk.mainClass.map(BStats::defaultMetricsClass))
        sculk.codegen.convention(false)
        sculk.optInExperimental.convention(false)
        sculk.minimize.convention(false)
        sculk.obfuscation.enabled.convention(false)
        sculk.obfuscation.proguardVersion.convention(Obfuscation.PROGUARD_VERSION)
        sculk.doctor.metadataVersion.convention(false)
        pack.assetsClass.convention(
            sculk.mainClass.map { PluginLayout.mainPackage(it).let { pkg -> if (pkg.isEmpty()) "Assets" else "$pkg.Assets" } },
        )
    }

    private class Classpaths(
        val library: Configuration,
        val shade: Configuration,
        val compile: Configuration,
        /** `group:name` of everything the proxy's sculk plugin carries under VELOCITY_RUNTIME; empty otherwise. */
        val carried: Provider<Set<String>>,
    )

    private fun configureDependencies(project: Project, sculk: SculkExtension): Classpaths {
        val configurations = project.configurations
        val dependencies = project.dependencies
        val runtimeClasspath = configurations.getByName(JavaPlugin.RUNTIME_CLASSPATH_CONFIGURATION_NAME)
        val library = configurations.create(LIBRARY) {
            it.isCanBeConsumed = false
            it.isCanBeResolved = false
            it.description = "Libraries the server downloads and loads for this plugin instead of shading them."
        }
        configurations.getByName(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME).extendsFrom(library)
        configurations.getByName(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME).extendsFrom(library)

        val libraryClasspath = configurations.create("${LIBRARY}Classpath") {
            it.isCanBeConsumed = false
            it.isCanBeResolved = true
            it.description = "The resolved $LIBRARY dependencies, listed in the plugin metadata or the generated loader."
            it.extendsFrom(library)
            it.shouldResolveConsistentlyWith(runtimeClasspath)
            runtimeAttributes(project, it)
        }
        val shadeClasspath = configurations.create("sculkShadeClasspath") {
            it.isCanBeConsumed = false
            it.isCanBeResolved = true
            it.description = "What Shadow puts into the plugin jar."
            it.extendsFrom(
                configurations.getByName(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME),
                configurations.getByName(JavaPlugin.RUNTIME_ONLY_CONFIGURATION_NAME),
            )
            it.shouldResolveConsistentlyWith(runtimeClasspath)
            runtimeAttributes(project, it)
        }
        // Kotlin's Gradle plugin puts kotlin-stdlib on implementation; under the library loader the server
        // loads it with the Sculk modules, and a shaded second copy would meet it in one class loader.
        project.afterEvaluate {
            if (shading(sculk).get().not()) {
                shadeClasspath.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib"))
                shadeClasspath.exclude(mapOf("group" to "org.jetbrains", "module" to "annotations"))
            }
        }

        // Under VELOCITY_RUNTIME the plugin compiles against everything the proxy's sculk plugin carries and ships none of it.
        val usesRuntime = usesVelocityRuntime(sculk)
        val shared = configurations.create(VELOCITY_RUNTIME) {
            it.isCanBeConsumed = false
            it.isCanBeResolved = false
            it.description = "Under packaging VELOCITY_RUNTIME, the proxy's sculk plugin: compiled against, never shaded."
        }
        configurations.getByName(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME).extendsFrom(shared)
        configurations.getByName(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME).extendsFrom(shared)
        val sharedClasspath = configurations.create("${VELOCITY_RUNTIME}Classpath") {
            it.isCanBeConsumed = false
            it.isCanBeResolved = true
            it.description = "Everything the proxy's sculk plugin carries, which the plugin jar leaves out."
            it.extendsFrom(shared)
            it.shouldResolveConsistentlyWith(runtimeClasspath)
            runtimeAttributes(project, it)
        }
        val runtimePlugin = configurations.create(VELOCITY_RUNTIME_PLUGIN) {
            it.isCanBeConsumed = false
            it.isCanBeResolved = true
            it.description = "The sculk plugin jar runVelocity installs beside this plugin under packaging VELOCITY_RUNTIME."
            runtimeAttributes(project, it)
        }

        val bom = sculk.sculkVersion.map { dependencies.platform("$SCULK_GROUP:sculk-bom:$it") }
        dependencies.addProvider(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, bom)
        dependencies.addProvider(LIBRARY, bom)
        dependencies.addProvider(VELOCITY_RUNTIME, bom)
        shared.dependencies.addAllLater(
            usesRuntime.map { uses ->
                if (uses) listOf(dependencies.create("$SCULK_GROUP:${SculkModules.VELOCITY_RUNTIME}")) else emptyList()
            },
        )
        runtimePlugin.dependencies.addAllLater(
            usesRuntime.zip(sculk.sculkVersion) { uses, version ->
                if (!uses) {
                    emptyList()
                } else {
                    val jar = dependencies.create("$SCULK_GROUP:${SculkModules.VELOCITY_RUNTIME}:$version:plugin") as ModuleDependency
                    listOf(jar.also { it.isTransitive = false })
                }
            },
        )
        val nothing = project.provider { emptySet<String>() }
        val carried = usesRuntime.flatMap { uses ->
            if (uses) sharedClasspath.incoming.resolutionResult.rootComponent.map(ResolvedLibrary::components) else nothing
        }

        val plan = project.provider { ModulePlan.of(sculk.flavour.get(), sculk.packaging.get(), sculk.modules.get()) }
        configurations.getByName(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME).dependencies.addAllLater(
            plan.map { modules ->
                modules.shaded.map { (name, transitive) ->
                    (dependencies.create("$SCULK_GROUP:$name") as ModuleDependency).also { it.isTransitive = transitive }
                }
            },
        )
        library.dependencies.addAllLater(plan.map { modules -> modules.loaded.map { dependencies.create("$SCULK_GROUP:$it") } })
        // bStats is always shaded, under the library loader too: it refuses to run unrelocated.
        val metrics = sculk.metrics
        configurations.getByName(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME).dependencies.addAllLater(
            project.provider {
                listOfNotNull(
                    metrics.serviceId.orNull?.let {
                        dependencies.create(BStats.coordinates(sculk.flavour.get(), metrics.bstatsVersion.get()))
                    },
                )
            },
        )
        val compileClasspath = configurations.getByName(JavaPlugin.COMPILE_CLASSPATH_CONFIGURATION_NAME)
        return Classpaths(libraryClasspath, shadeClasspath, compileClasspath, carried)
    }

    private fun runtimeAttributes(project: Project, configuration: Configuration) {
        val objects = project.objects
        configuration.attributes {
            it.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
            it.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
            it.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
            it.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            it.attribute(
                TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
                objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM),
            )
        }
    }

    private fun configureTasks(project: Project, sculk: SculkExtension, classpaths: Classpaths) {
        val tasks = project.tasks
        val loaded = classpaths.library.incoming.artifacts.resolvedArtifacts.map { ResolvedLibrary.toLoad(it, SculkModules.bundled()) }
        val loadedCoordinates = loaded.map { libraries -> libraries.map { it.coordinates } }
        val notModules = classpaths.library.incoming.artifacts.resolvedArtifacts.map { artifacts ->
            artifacts.map { it.id.componentIdentifier }.filter { it !is ModuleComponentIdentifier }.map { it.displayName }.distinct()
        }
        val generated = project.layout.buildDirectory.dir("generated/sculk")
        val noVersion = project.provider<String> { null }
        val dependencies = project.provider {
            sculk.pluginDependencies.map { spec ->
                PluginDependency(spec.name, spec.required.get(), spec.load.get(), spec.joinClasspath.get(), spec.bootstrap.get())
            }
        }

        val metadata = tasks.register("generateSculkMetadata", GenerateSculkMetadata::class.java) {
            it.group = GROUP
            it.description = "Writes plugin.yml, paper-plugin.yml or velocity-plugin.json from the sculk { } block."
            it.flavour.set(sculk.flavour)
            it.pluginName.set(sculk.pluginName)
            it.pluginId.set(sculk.pluginId)
            it.pluginVersion.set(sculk.pluginVersion)
            it.mainClass.set(sculk.mainClass)
            it.apiVersion.set(sculk.apiVersion)
            it.pluginDescription.set(sculk.pluginDescription)
            it.authors.set(sculk.authors)
            it.website.set(sculk.website)
            it.foliaSupported.set(sculk.foliaSupported)
            it.bootstrapper.set(sculk.bootstrapper)
            it.loaderClass.set(sculk.loaderClass)
            it.dependencies.set(dependencies)
            it.modules.set(sculk.modules)
            it.libraries.set(loadedCoordinates)
            it.notModules.set(notModules)
            it.libraryRepositories.set(sculk.libraryRepositories)
            it.velocityRuntimeVersion.set(usesVelocityRuntime(sculk).flatMap { uses -> if (uses) sculk.sculkVersion else noVersion })
            it.outputDirectory.set(generated.map { dir -> dir.dir("resources") })
        }
        val loader = tasks.register("generateSculkLoader", GenerateSculkLoader::class.java) {
            it.group = GROUP
            it.description = "Writes the Paper PluginLoader that loads the plugin's libraries."
            it.flavour.set(sculk.flavour)
            it.loaderClass.set(sculk.loaderClass)
            it.libraries.set(loadedCoordinates)
            it.repositories.set(sculk.libraryRepositories)
            it.outputDirectory.set(generated.map { dir -> dir.dir("loader") })
        }
        val metrics = tasks.register("generateSculkMetrics", GenerateSculkMetrics::class.java) {
            it.group = GROUP
            it.description = "Writes the class that starts bStats with the service id in sculk { metrics { bstats(id) } }."
            it.flavour.set(sculk.flavour)
            it.serviceId.set(sculk.metrics.serviceId)
            it.metricsClass.set(sculk.metrics.metricsClass)
            it.bstatsVersion.set(sculk.metrics.bstatsVersion)
            it.outputDirectory.set(generated.map { dir -> dir.dir("metrics") })
        }
        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        sourceSets.named("main") {
            it.resources.srcDir(metadata.flatMap { task -> task.outputDirectory })
            it.java.srcDir(loader.flatMap { task -> task.outputDirectory })
            it.java.srcDir(metrics.flatMap { task -> task.outputDirectory })
        }

        val prefix = sculk.relocationPrefix.orElse("")
        val libraryRelocations = shading(sculk).zip(prefix) { shading, prefix ->
            if (!shading) {
                emptyList()
            } else {
                if (prefix.isEmpty()) {
                    throw GradleException(
                        "Set sculk { mainClass } or sculk { relocationPrefix }: shaded libraries are relocated under it.",
                    )
                }
                PluginLayout.relocations(prefix).map { it.from to it.to }
            }
        }
        val metricsRelocations = sculk.metrics.serviceId.zip(prefix) { _, prefix ->
            if (prefix.isEmpty()) {
                throw GradleException("Set sculk { mainClass } or sculk { relocationPrefix }: bStats is relocated under it.")
            }
            listOf(BStats.relocation(prefix).let { it.from to it.to })
        }.orElse(emptyList())
        val relocations = libraryRelocations.zip(metricsRelocations) { libraries, bstats -> libraries + bstats }
        tasks.named(JavaPlugin.JAR_TASK_NAME, Jar::class.java) { it.archiveClassifier.set("plain") }
        val minimizing = sculk.minimize.zip(shading(sculk)) { wanted, shading -> wanted && shading }
        val minimizeRoots = tasks.register("sculkMinimizeRoots", MinimizeRoots::class.java) {
            it.description = "Lists the integration adapters sculk { minimize() } keeps, which Sculk loads by name."
            it.minimizing.set(minimizing)
            it.libraries.from(classpaths.shade)
            it.rootsJar.set(project.layout.buildDirectory.file("sculk/minimize-roots.jar"))
        }
        val shadowJar = tasks.named(SHADOW_JAR, ShadowJar::class.java) { shadow ->
            shadow.archiveClassifier.set(sculk.obfuscation.enabled.map { if (it) UNOBFUSCATED else "" })
            shadow.configurations.set(listOf(classpaths.shade))
            shadow.from(metrics.flatMap { task -> task.outputDirectory }) { it.include(BStats.LICENCE_PATH) }
            // Gradle drops duplicates before Shadow's transformers see them, so merged files must be let through.
            shadow.filesMatching(listOf("META-INF/services/**", "META-INF/*.kotlin_module") + MergedLicenceTexts.PATTERNS) {
                it.duplicatesStrategy = DuplicatesStrategy.INCLUDE
            }
            shadow.mergeServiceFiles()
            shadow.transform(MergedLicenceTexts::class.java)
            shadow.exclude(MinimizeRules.DEAD_FILES)
            shadow.exclude(UnusedTestFakes(project.files(sourceSets.named("main").map { it.output.classesDirs }, classpaths.shade)))
            shadow.dependencies { filter -> filter.exclude(CarriedByVelocityRuntime(classpaths.carried)) }
            // Rewrites .kotlin_module files so relocated top-level declarations stay discoverable.
            shadow.transform(KotlinModuleMetadataTransformer::class.java)
            val ownPackage = sculk.mainClass.map { listOf(PluginLayout.mainPackage(it) + ".**") }.orElse(emptyList())
            shadow.relocators.addAll(
                relocations.zip(ownPackage) { pairs, excludes ->
                    // The plugin's own classes keep their package even when it lies inside a relocated one.
                    pairs.map { (from, to) -> SimpleRelocator(from, to, emptyList(), excludes.filter { it != ".**" }) }
                },
            )
            ShadedMinimize.configure(shadow, classpaths.shade, minimizing, sculk.minimizeKeeps, minimizeRoots.flatMap { it.rootsJar })
        }
        val plainJar = tasks.named(JavaPlugin.JAR_TASK_NAME, Jar::class.java).flatMap { it.archiveFile }
        val finalJar = configureObfuscation(project, sculk, shadowJar, plainJar, libraryRelocations)
        tasks.named(LifecycleBasePlugin.ASSEMBLE_TASK_NAME) { it.dependsOn(shadowJar, finalJar) }
        SculkPublishing.register(project, sculk, finalJar)
        configureResourcePack(project, sculk, sourceSets)

        val compileArtifacts = classpaths.compile.incoming.artifacts.resolvedArtifacts
        val paperApiJars = compileArtifacts.map { artifacts ->
            artifacts.filter { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                id != null && SculkCompatibility.isServerApi(id.group, id.module)
            }.map { it.file }
        }
        tasks.register("sculkCompatibility", SculkCompatibility::class.java) {
            it.group = LifecycleBasePlugin.VERIFICATION_GROUP
            it.description = "Reports the Paper API the plugin uses that is missing or experimental on the versions it claims."
            it.flavour.set(sculk.flavour)
            it.apiVersion.set(sculk.apiVersion)
            it.pluginClasses.set(plainJar)
            it.apiJars.from(paperApiJars)
            it.ignored.set(sculk.compatibility.ignored)
            it.textReport.set(project.layout.buildDirectory.file("reports/sculk/compatibility.txt"))
            it.jsonReport.set(project.layout.buildDirectory.file("reports/sculk/compatibility.json"))
        }
        tasks.register("sculkMigrate", SculkMigrate::class.java) {
            it.group = GROUP
            it.description = "Rewrites Sculk 5 imports and coordinates to Sculk 6 (a dry run unless --apply) and lists what needs a person."
            val directory = project.layout.projectDirectory
            it.projectDirectory.set(directory)
            it.sources.from(
                directory.dir("src").asFileTree.matching { files -> files.include("**/*.kt", "**/*.java") },
            )
            it.buildFiles.from(
                project.files(BUILD_FILES.map(directory::file)).filter { file -> file.isFile },
            )
            it.sculkVersion.set(sculk.sculkVersion)
            it.report.set(project.layout.buildDirectory.file("reports/sculk/migrate.txt"))
        }
        val writer = project.gradle.sharedServices.registerIfAbsent("sculkAgentFileWriter", AgentFileWriter::class.java) {
            it.maxParallelUsages.set(1)
        }
        tasks.register("sculkAgentFiles", SculkAgentFiles::class.java) {
            it.group = GROUP
            it.description = "Updates the Sculk block in AGENTS.md and adds CLAUDE.md and a Cursor rule where missing."
            it.projectDirectory.set(project.layout.settingsDirectory)
            it.usesService(writer)
            val version = it.sculkVersion
            it.onlyIf("The root instructions have not been refreshed") { writer.get().claim(version.get()) }
            it.sculkVersion.set(sculk.sculkVersion)
        }
        val doctor = tasks.register("sculkDoctor", SculkDoctor::class.java) {
            it.group = LifecycleBasePlugin.VERIFICATION_GROUP
            it.description = "Checks the plugin jar and its libraries for the problems that stop plugins loading."
            it.flavour.set(sculk.flavour)
            it.packaging.set(sculk.packaging)
            it.apiVersion.set(sculk.apiVersion)
            it.minimumJava.set(sculk.minimumJava)
            it.compiledPaperApi.set(
                compileArtifacts.map { artifacts ->
                    artifacts.firstNotNullOfOrNull { artifact ->
                        (artifact.id.componentIdentifier as? ModuleComponentIdentifier)
                            ?.takeIf { id -> id.group == "io.papermc.paper" && id.module.endsWith("-api") }?.version
                    }
                },
            )
            it.pluginJar.set(finalJar)
            it.libraries.set(loaded.map { libraries -> libraries.map(ResolvedLibrary::encode) })
            it.libraryJars.from(classpaths.library)
            it.shaded.set(
                classpaths.shade.incoming.artifacts.resolvedArtifacts.zip(classpaths.carried) { artifacts, carried ->
                    ResolvedLibrary.of(artifacts).map { library -> library.coordinates }.filter { coordinates ->
                        coordinates.substringBeforeLast(':') !in carried
                    }
                },
            )
            it.sculkModules.set(
                compileArtifacts.map { artifacts ->
                    ResolvedLibrary.of(artifacts).map { library ->
                        library.coordinates
                    }.filter { coordinates -> coordinates.startsWith("$SCULK_GROUP:") }
                },
            )
            it.relocations.set(relocations.map { pairs -> pairs.map { (from, to) -> "$from=$to" } })
            it.pluginClasses.set(plainJar)
            it.paperApiJars.from(paperApiJars)
            it.compatibilityIgnores.set(sculk.compatibility.ignored)
            it.textReport.set(project.layout.buildDirectory.file("reports/sculk/doctor.txt"))
            it.jsonReport.set(project.layout.buildDirectory.file("reports/sculk/doctor.json"))
            it.pluginChecks.set(project.provider { sculk.doctor.pluginChecks(sculk.pluginVersion.get()) })
            // A check is code from the build script, which no input fingerprints; the jar is read again every build.
            it.outputs.upToDateWhen(NoPluginChecks(it.pluginChecks))
        }
        val translations = tasks.register("sculkTranslations", SculkTranslations::class.java) {
            it.group = LifecycleBasePlugin.VERIFICATION_GROUP
            it.description = "Checks every translation bundle against the default locale's for missing keys and placeholders."
            val spec = sculk.translations
            val projectDirectory = project.projectDir
            it.directory.set(spec.directory)
            it.bundles.from(spec.directory.map { dir -> dir.asFileTree.matching { files -> files.include("messages*.properties") } })
            it.displayDirectory.set(
                spec.directory.map { dir -> dir.asFile.relativeToOrSelf(projectDirectory).invariantSeparatorsPath },
            )
            it.defaultLocale.set(spec.defaultLocale)
            it.styles.set(spec.styles)
            it.report.set(project.layout.buildDirectory.file("reports/sculk/translations.txt"))
        }
        val probe = registerProbe(project, sculk, finalJar)
        tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { task ->
            task.dependsOn(doctor, translations)
            task.dependsOn(sculk.doctor.probeClass.map { listOf(probe) }.orElse(emptyList()))
        }
    }

    /**
     * Registers `sculkObfuscate` and returns the jar the server loads: the obfuscated one when the plugin is obfuscated,
     * otherwise the shaded one.
     */
    private fun configureObfuscation(
        project: Project,
        sculk: SculkExtension,
        shadowJar: TaskProvider<ShadowJar>,
        plainJar: Provider<RegularFile>,
        libraryRelocations: Provider<List<Pair<String, String>>>,
    ): Provider<RegularFile> {
        val obfuscation = sculk.obfuscation
        val configurations = project.configurations
        val dependencies = project.dependencies
        // ProGuard is GPL-2.0: resolved here, in the author's build, and run as a separate program; never a dependency of Sculk.
        val proguard = configurations.create(PROGUARD) {
            it.isCanBeConsumed = false
            it.isCanBeResolved = true
            it.description = "ProGuard, which sculk { obfuscate { } } runs as a separate program over the plugin's own classes."
            it.defaultDependencies { added ->
                added.add(dependencies.create("${Obfuscation.PROGUARD_MODULE}:${obfuscation.proguardVersion.get()}"))
            }
            runtimeAttributes(project, it)
        }
        val releaseName = shadowJar.flatMap { task ->
            task.archiveBaseName.zip(task.archiveVersion.orElse("")) { base, version -> if (version.isEmpty()) base else "$base-$version" }
        }
        obfuscation.mappingFile.convention(
            project.layout.buildDirectory.zip(releaseName) { dir, name -> dir.file("sculk/mapping/$name.txt") },
        )
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
        val toolchain = project.extensions.getByType(JavaPluginExtension::class.java).toolchain
        val obfuscate = project.tasks.register("sculkObfuscate", SculkObfuscate::class.java) {
            it.group = GROUP
            it.description = "Renames the plugin's own classes in the finished jar with ProGuard and writes the mapping."
            it.inputJar.set(shadowJar.flatMap { task -> task.archiveFile })
            it.pluginClasses.set(plainJar)
            it.libraries.from(
                configurations.named(JavaPlugin.COMPILE_CLASSPATH_CONFIGURATION_NAME),
                configurations.named(JavaPlugin.RUNTIME_CLASSPATH_CONFIGURATION_NAME),
            )
            it.proguardClasspath.from(proguard)
            it.keeps.set(obfuscation.keeps)
            it.rules.addAll(
                libraryRelocations.map { pairs ->
                    pairs.filter { it.first == "kotlinx" }.map { Obfuscation.serializationRules(it.second) }
                },
            )
            it.rules.addAll(obfuscation.rules)
            it.rulesFiles.from(obfuscation.rulesFiles)
            // Raw options and rule files can read further files recursively, outside the declared task inputs.
            val rawOptions = obfuscation.rules.map { rules -> rules.isNotEmpty() }
            val selfContained = Spec<Task> { task -> !rawOptions.get() && (task as SculkObfuscate).rulesFiles.isEmpty }
            it.outputs.upToDateWhen(selfContained)
            it.outputs.cacheIf("All obfuscation inputs are known", selfContained)
            // A probe that ships in the jar keeps its name; one from a source set is not in the jar to keep.
            val doctorSpec = sculk.doctor
            it.probeClass.set(project.provider { doctorSpec.probeClass.orNull.takeUnless { doctorSpec.probeSourceSet.isPresent } })
            it.javaLauncher.convention(toolchains.launcherFor(toolchain))
            it.outputJar.set(
                shadowJar.flatMap { task -> task.destinationDirectory }.zip(releaseName) { dir, name -> dir.file("$name.jar") },
            )
            it.mappingFile.set(obfuscation.mappingFile)
        }
        val obfuscated = obfuscate.flatMap { it.outputJar }
        val shaded = shadowJar.flatMap { it.archiveFile }
        return obfuscation.enabled.flatMap { enabled -> if (enabled) obfuscated else shaded }
    }

    private fun registerProbe(project: Project, sculk: SculkExtension, finalJar: Provider<RegularFile>): TaskProvider<SculkProbe> {
        val configurations = project.configurations
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
        val toolchain = project.extensions.getByType(JavaPluginExtension::class.java).toolchain
        val obfuscate = project.tasks.named("sculkObfuscate", SculkObfuscate::class.java)
        val noMapping = project.layout.buildDirectory.file(project.provider<String> { null })
        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val probeSourceSet = sculk.doctor.probeSourceSet
        return project.tasks.register("sculkProbe", SculkProbe::class.java) {
            it.group = LifecycleBasePlugin.VERIFICATION_GROUP
            it.description = "Loads the finished plugin jar beside its libraries and runs the probe sculk { doctor { probe() } } names."
            it.pluginJar.set(finalJar)
            it.libraries.from(
                configurations.named(JavaPlugin.COMPILE_CLASSPATH_CONFIGURATION_NAME),
                configurations.named(JavaPlugin.RUNTIME_CLASSPATH_CONFIGURATION_NAME),
            )
            it.probeClass.set(sculk.doctor.probeClass)
            it.probeClasses.from(probeSourceSet.map<FileCollection> { name -> sourceSets.getByName(name).output }.orElse(project.files()))
            it.dependsOn(probeSourceSet.map { name -> listOf(sourceSets.getByName(name).classesTaskName) }.orElse(emptyList()))
            it.mappingFile.set(
                sculk.obfuscation.enabled.flatMap { enabled -> if (enabled) obfuscate.flatMap { task -> task.mappingFile } else noMapping },
            )
            it.javaLauncher.convention(toolchains.launcherFor(toolchain))
            it.report.set(project.layout.buildDirectory.file("reports/sculk/probe.txt"))
        }
    }

    private fun configureResourcePack(project: Project, sculk: SculkExtension, sourceSets: SourceSetContainer) {
        val pack = sculk.resourcePack
        val files = pack.source.map { it.asFileTree }
        val generated = project.layout.buildDirectory.dir("generated/sculk")
        val build = project.tasks.register("sculkResourcePack", BuildSculkResourcePack::class.java) {
            it.group = GROUP
            it.description = "Validates and zips src/main/resourcepack reproducibly and bundles it, or its SHA-1 and URL, into the jar."
            it.sourceFiles.from(files)
            it.sourceRoot.set(pack.source)
            it.packName.set(pack.packName)
            it.packDescription.set(pack.description)
            it.minFormat.set(pack.minFormat)
            it.maxFormat.set(pack.maxFormat)
            it.maxFileSize.set(pack.maxFileSize)
            it.embedding.set(pack.embedding)
            it.url.set(pack.url)
            it.glyphs.set(pack.glyphDeclarations)
            it.glyphFont.set(pack.glyphFont)
            it.shiftFont.set(pack.shiftFont)
            it.zipFile.set(project.layout.buildDirectory.zip(pack.packName) { dir, name -> dir.file("sculk/resourcepack/$name.zip") })
            it.sha1File.set(project.layout.buildDirectory.zip(pack.packName) { dir, name -> dir.file("sculk/resourcepack/$name.sha1") })
            it.report.set(project.layout.buildDirectory.file("reports/sculk/resourcepack.txt"))
            it.jarResources.set(generated.map { dir -> dir.dir("resourcepack") })
        }
        val assets = project.tasks.register("generateSculkAssets", GenerateSculkAssets::class.java) {
            it.group = GROUP
            it.description = "Writes Kotlin constants for the sounds, fonts, glyphs and item models the resource pack defines."
            it.sourceFiles.from(files)
            it.sourceRoot.set(pack.source)
            it.assetsClass.set(pack.assetsClass)
            it.outputDirectory.set(generated.map { dir -> dir.dir("assets") })
            it.enabledByAuthor.set(pack.typedAssets)
            it.glyphs.set(pack.glyphDeclarations)
            it.glyphFont.set(pack.glyphFont)
            it.shiftFont.set(pack.shiftFont)
        }
        val main = sourceSets.getByName("main")
        main.resources.srcDir(build.flatMap { it.jarResources })
        // Kotlin's plugin adds a `kotlin` source directory set to each source set; typed assets are Kotlin.
        project.pluginManager.withPlugin(KOTLIN_JVM_PLUGIN) {
            (main.extensions.findByName("kotlin") as? SourceDirectorySet)?.srcDir(assets.flatMap { it.outputDirectory })
        }
    }

    private fun configureRunTasks(project: Project, sculk: SculkExtension) {
        val servers = sculk.servers
        val dev = sculk.dev
        // Classes an IDE recompiles name the libraries unrelocated, so they cannot replace classes in a relocated jar.
        val hotswap = dev.hotswap.zip(shading(sculk)) { wanted, shading -> wanted && !shading }
        project.tasks.named("runServer", RunServer::class.java) {
            it.version.set(servers.paperVersion)
            it.build.set(servers.paperBuild.map(DownloadsAPIService.Build::Specific))
            it.jvmArgumentProviders.add(DevelopmentArguments(dev.developmentChecks, hotswap))
        }
        project.extensions.getByType(RunPaperExtension::class.java).folia.registerTask {
            it.version.set(servers.foliaVersion)
            it.build.set(servers.foliaBuild.map(DownloadsAPIService.Build::Specific))
            it.jvmArgumentProviders.add(DevelopmentArguments(dev.developmentChecks, hotswap))
        }
        val runtimePlugin = project.configurations.named(VELOCITY_RUNTIME_PLUGIN)
        project.tasks.named("runVelocity", RunVelocity::class.java) {
            it.version.set(servers.velocityVersion)
            it.pluginJars(runtimePlugin)
            it.build.set(servers.velocityBuild.map(DownloadsAPIService.Build::Specific))
            it.jvmArgumentProviders.add(DevelopmentArguments(dev.developmentChecks, project.provider { false }))
        }
        // run-task sets its own launcher convention after evaluation; the JetBrains Runtime replaces it only for hot swap.
        project.afterEvaluate {
            if (dev.hotswap.get() && !hotswap.get()) project.logger.warn(HOTSWAP_SHADED)
            if (!hotswap.get()) return@afterEvaluate
            val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
            project.tasks.withType(RunServer::class.java).configureEach { task ->
                task.javaLauncher.set(
                    toolchains.launcherFor { spec ->
                        spec.vendor.set(JvmVendorSpec.JETBRAINS)
                        spec.languageVersion.set(
                            task.version.map { JavaLanguageVersion.of(MinecraftVersions.minimumJava(PluginFlavour.PAPER, it)) },
                        )
                    },
                )
            }
        }
    }

    private fun configureCodegen(project: Project, sculk: SculkExtension) {
        val dependencies = project.dependencies
        fun added(module: String) = sculk.codegen.zip(sculk.sculkVersion) { enabled, version ->
            if (enabled) listOf(dependencies.create("$SCULK_GROUP:$module:$version")) else emptyList()
        }
        // The annotations are source-retained, so the plugin compiles against them and never ships or loads them.
        project.configurations.getByName(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME).dependencies.addAllLater(added(CODEGEN_ANNOTATIONS))
        // The KSP plugin creates `ksp` when it applies, in whichever order the build script lists the plugins.
        project.configurations.named { it == KSP_CONFIGURATION }.configureEach { it.dependencies.addAllLater(added(CODEGEN_PROCESSOR)) }
        project.afterEvaluate {
            if (sculk.codegen.get() && !project.pluginManager.hasPlugin(KSP_PLUGIN)) {
                throw GradleException(
                    "sculk { codegen() } compiles annotations with KSP: add id(\"$KSP_PLUGIN\") to plugins { }, " +
                        "at the KSP version the Sculk documentation names.",
                )
            }
        }
    }

    private fun configureOptIn(project: Project, sculk: SculkExtension) {
        // Kotlin's types are visible only where its plugin is; looked up only for a build that asked, after it applied.
        project.afterEvaluate {
            if (sculk.optInExperimental.get()) project.pluginManager.withPlugin(KOTLIN_JVM_PLUGIN) { KotlinOptIn.add(project) }
        }
    }

    private fun shading(sculk: SculkExtension): Provider<Boolean> =
        sculk.packaging.zip(sculk.flavour) { packaging, flavour -> PluginLayout.shadesEverything(flavour, packaging) }

    private fun usesVelocityRuntime(sculk: SculkExtension): Provider<Boolean> =
        sculk.packaging.zip(sculk.flavour) { packaging, flavour -> PluginLayout.usesVelocityRuntime(flavour, packaging) }

    private companion object {
        const val EXTENSION = "sculk"
        const val LIBRARY = "sculkLibrary"
        const val VELOCITY_RUNTIME = "sculkVelocityRuntime"
        const val VELOCITY_RUNTIME_PLUGIN = "sculkVelocityRuntimePlugin"
        const val GROUP = "sculk"
        const val SHADOW = "com.gradleup.shadow"
        const val SHADOW_JAR = "shadowJar"
        const val KSP_PLUGIN = "com.google.devtools.ksp"
        const val KOTLIN_JVM_PLUGIN = "org.jetbrains.kotlin.jvm"
        const val KSP_CONFIGURATION = "ksp"
        const val CODEGEN_ANNOTATIONS = "sculk-codegen-annotations"
        const val CODEGEN_PROCESSOR = "sculk-codegen-ksp"
        const val PROGUARD = "sculkProguard"
        const val UNOBFUSCATED = "unobfuscated"
        const val HOTSWAP_SHADED =
            "sculk { dev { hotswap } } is ignored: the plugin shades and relocates its libraries, so recompiled classes " +
                "would not match the jar. Use packaging LIBRARY_LOADER on Paper to hot swap."
        const val SCULK_GROUP = ResolvedLibrary.SCULK_GROUP
        val BUILD_FILES = listOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle", "gradle/libs.versions.toml")
    }
}

/** Which requested Sculk modules are shaded (and whether with their dependencies) and which the server loads. */
internal class ModulePlan(val shaded: List<Pair<String, Boolean>>, val loaded: List<String>) {
    companion object {
        fun of(
            flavour: PluginFlavour,
            packaging: Packaging,
            requested: Set<String>,
            modules: SculkModules = SculkModules.bundled(),
        ): ModulePlan {
            val problems = modules.problems(flavour, requested)
            if (problems.isNotEmpty()) throw GradleException("sculk { modules(...) }:\n" + problems.joinToString("\n") { "  - $it" })
            PluginLayout.packagingProblem(flavour, packaging)?.let { throw GradleException("sculk { packaging }: $it") }
            if (PluginLayout.usesVelocityRuntime(flavour, packaging)) {
                // What the proxy's sculk plugin carries is compiled against through it; the rest is shaded, unrelocated.
                val carried = modules.velocityRuntime()
                return ModulePlan(requested.filterNot(carried::contains).map { it to true }, emptyList())
            }
            if (PluginLayout.shadesEverything(flavour, packaging)) {
                return ModulePlan(requested.map { it to true }, emptyList())
            }
            // The loader resolves the full graph but omits every adapter, including transitive ones.
            val adapters = mutableSetOf<String>()
            fun visit(name: String) {
                if (modules.mustShade(name) && adapters.add(name)) modules.find(name)?.dependencies?.forEach(::visit)
            }
            requested.forEach(::visit)
            return ModulePlan(adapters.map { it to false }, requested.toList())
        }
    }
}

/** Keeps out of the plugin jar every component the proxy's sculk plugin carries, at whatever version it was resolved. */
internal class CarriedByVelocityRuntime(private val carried: Provider<Set<String>>) : Spec<ResolvedDependency> {
    override fun isSatisfiedBy(element: ResolvedDependency): Boolean = "${element.moduleGroup}:${element.moduleName}" in carried.get()
}

/** Lets `sculkDoctor` be up to date only while the plugin adds no checks of its own, whose code no input fingerprints. */
internal class NoPluginChecks(private val checks: Provider<List<PluginJarCheck>>) : Spec<Task> {
    override fun isSatisfiedBy(element: Task): Boolean = checks.get().isEmpty()
}
