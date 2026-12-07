# M — M6 author tooling: Gradle plugin, Maven plugin, BOM, catalog, generator, Doctor

Research date: 2026-12-07. Builds on `f-build-distribution.md` (2026-10-12; §6, §8, §9) and does not repeat it. Scope: what
changed or is still open for M6 (`REBUILD.md` M6 row; `MODULES.md` "Build tooling"; ADR-0008, ADR-0015).

Versions were read on the research date from Maven Central / Plugin Portal `maven-metadata.xml`, `services.gradle.org`,
the GitHub API (licence, releases) or the official docs pages listed in §10. UNVERIFIED items are marked inline. Licence
statements are what the GitHub licence detector or the repository's licence file shows; they are not legal advice.

---

## 1. Where the repo stands (read from the tree)

| Fact | Value |
| --- | --- |
| Wrapper | Gradle 9.9.1 (`gradle-wrapper.properties`); current stable is **9.9.3** (2026-11-27) |
| Kotlin in the repo | 2.4.21. **Kotlin 2.5.0 is released** (kotlin-maven-plugin and stdlib 2.5.0 on Central, 2026-12-02). KGP 2.5.0 is fully supported on Gradle 8.14–9.8.1 only; 2.4.20–2.4.21 on 7.6.3–9.7.0 (both older than 9.9, so "works, may warn" applies today) |
| Gradle embedded Kotlin (9.9.x) | 2.4.21, language level 2.2. A plugin jar must be compiled to that language level or Gradle cannot load it. `kotlin-dsl` does this; a plain `kotlin("jvm")` plugin project must set `languageVersion`/`apiVersion` to 2.2 and not bundle `kotlin-stdlib` (UNVERIFIED for 9.9 specifically; the rule is long-standing) |
| `build-logic` | already depends on `run-task`, Shadow, maven-publish, license-report. `ServerMatrix.kt` (349 lines) + `ServerMatrixTasks.kt` + `gradle/servers.json` pin Paper/Folia/Canvas/Velocity builds, plugins by SHA-256, and call run-task's `DownloadsAPIService`. `sculk.servers.gradle.kts` registers `checkServerMatrix`/`updateServerMatrix` |
| Reusable by the author plugin | The JSON model and download/verify logic of `ServerMatrix` (server pin + SHA-256 download of Canvas) and `VerifyBytecodeLevel`. They live in `build-logic` (an included build, not published) and read the Sculk repo's own `servers.json`, so they must be **copied into** `sculk-gradle-plugin` behind a smaller public model, not depended on. `CompatibilityScan` (`tooling/compatibility`) is the basis of the "compatibility report" |
| Paper API latest | `26.4-rc-2.build.48-alpha` is the metadata `latest`; stable pin is 26.3 (`COMPATIBILITY.md`). Velocity API release **4.3.1** (4.3.2-SNAPSHOT current) |

## 2. Gradle plugin authoring (Gradle 9.9.x)

| Topic | Finding | Source |
| --- | --- | --- |
| Publishing | `com.gradle.plugin-publish` **2.2.1** (2026-09-10) is still latest. It auto-applies `java-gradle-plugin` + `maven-publish`, publishes sources/javadoc jars, signs when `signing` is applied. `gradlePlugin { website; vcsUrl; plugins { id; displayName; description; tags; implementationClass } }` required | docs.gradle.org publishing page; plugins.gradle.org |
| Compatibility declaration | `gradlePlugin { plugins { create(..) { compatibility { features { configurationCache = true; isolatedProjects = true } } } } }`. Omitting it is deprecated since 2.1.0 and will be rejected later. **Declaring `isolatedProjects` needs plugin-publish 2.2.1+.** Once declared, later releases must keep declaring it or the publish fails | same |
| Acceptance | `./gradlew publishPlugins --validate-only` first. A non-prefixed group (`studio.sculk`, not `io.github.*`) goes through manual approval ("a few days"). Keep the 0.0.1 placeholder plan from `f` §8. Plugin ids must not start with `org.gradle`/`com.gradle` | same; `blog.gradle.org` acceptance post (read in `f`) |
| Configuration cache | Task state must be serialisable: no `Project`, `SourceSet`, `Configuration` or extension reads at execution time; use `Property`/`FileCollection`/`ProviderFactory`; no `taskGraph` listeners (use a build service); run processes via `providers.exec`/`ExecOperations`; read env/system props via `providers.*`. Secrets lazily, `transient` | docs.gradle.org CC requirements |
| Isolated Projects | **Still incubating in 9.9.3** (promoted from experimental in 9.7.0). Forbidden: reading another project's `version`, `tasks`, `configurations`, `extensions`, `ext`; applying plugins or registering callbacks on `Gradle` from a project; `Project.getProperties()`. Allowed: `project.isolated`, task dependency by path, convention plugins, `gradle.lifecycle.beforeProject` from settings. Requires CC enabled | docs.gradle.org isolated projects |
| Structure | Plugin class + extension + task types. `Property`/`ListProperty`/`DirectoryProperty` only, `convention()` defaults, `tasks.register`, `@Nested` + `Action` for nested blocks, `domainObjectContainer` for named lists, `PluginManager.withPlugin` to react to Kotlin/Shadow instead of applying them eagerly, `validatePlugins` in CI. Prefer a base plugin plus a convention plugin so authors can opt out | docs.gradle.org binary plugin page |
| Dependencies of the plugin | Plugins share one classloader per build: keep runtime deps minimal, `compileOnly` other plugins' APIs, isolate heavy libraries with the Worker API | same |
| Multiple Gradle versions in TestKit | `GradleRunner.withGradleVersion("9.x")` / `withGradleDistribution(uri)` supported; the docs show a loop over versions. Cost is one distribution download per version (cached in the TestKit dir, which persists across runs; hosted CI caches it with `setup-gradle`). Limits: cannot pick the JDK for the build under test; separate Gradle user home; `withPluginClasspath()` breaks for plugins that `compileOnly` another plugin (workaround: publish to a local repo and resolve it in the test build's `settings`). **Cheap enough for 2-3 versions** (min supported, current, optionally a CC-on run); not for a wide matrix | docs.gradle.org TestKit |
| Min Gradle for the plugin | Recommendation: **Gradle 9.7+**. run-task 3.1.0 states "Requires Gradle 9.7+"; paperweight-userdev 2.0.0-beta.24 needs ≥ 9.7.1 (per `f`); Shadow 9.x is Gradle-9-only. Supporting 8.x buys nothing for a Paper-26 audience (Java 25) |

**DSL rule (project rule: no operator-overload DSLs).** Use `Property<T>` with `=` assignment (Kotlin DSL's built-in
assignment overload for `Property` is Gradle's, not ours), explicit `fun module(name)`, `fun modules(vararg)`, `Action<T>`
blocks. No `+"x"`, no `unaryPlus`, no `infix`, no `invoke` on strings. Typed enums for `packaging` (`SHADE`, `RUNTIME_LOADER`)
and platform (`PAPER`, `FOLIA`, `VELOCITY`).

## 3. Prior art: depend, wrap or reimplement

| Project | Version (date) | Licence | What it gives us | Verdict |
| --- | --- | --- | --- | --- |
| jpenilla `run-task` (`run-paper`, `run-velocity`, `run-waterfall`; Folia via `runPaper.folia.registerTask`) | **3.1.0** (2026-08-08); repo pushed 2026-11-28 | **Apache-2.0** | `runServer`/`runVelocity`/`runFolia` tasks, Fill v3 downloads, `downloadPlugins` (Modrinth/Hangar/GitHub/URL), shadowJar auto-detect. 3.1.0 "Requires Gradle 9.7+" (only fix: garbled output). Canvas/Leaf: no native support, use `serverJar` (UNVERIFIED in 3.1.0 sources; per `f` §7) | **Depend** (`implementation` of the plugin; apply via `pluginManager`). Wrap the tasks behind `sculk { run { } }`. Already in `build-logic`. Keep Canvas download via our own pinned `Download` task, as the repo does |
| jpenilla `resource-factory` (+ `-paper-convention`, `-bukkit-convention`, `-velocity-convention`, bungee, fabric, neoforge) | **1.5.0** (2026-11-23); repo pushed 2026-11-27 | **Apache-2.0** | Typed `Property`-based factories: `PaperPluginYaml` (apiVersion, main, **loader, bootstrapper**, load, authors, contributors, website, prefix, defaultPermission, **foliaSupported**, `dependencies.bootstrap`/`.server` containers with `load`/`required`/`joinClasspath`, provides, permissions) with class-name and plugin-name pattern validation; `VelocityPluginJson` (id pattern `[a-z][a-z0-9-_]{0,63}`, name, version, description, url, authors, dependencies, main); `BukkitPluginYaml` | **Depend, wrap behind our DSL.** It is the maintained successor to the archived Minecrell plugin, models every Paper field we need and uses the lazy Property API. Gaps to check in the spike: `has-open-classloader` and `libraries` for Paper-plugin flavour are not in its Paper model (UNVERIFIED; fields read from `PaperPluginYaml.kt` on master). Gradle minimum and CC support not stated in the README (UNVERIFIED) |
| Minecrell `plugin-yml` | 0.6.0 (2023-06-19), **archived** | MIT | n/a | **Do not use.** Fork `eldoriarpg/plugin-yml` 0.9.0 (2026-03-25, MIT) is alive; `f` §9 picked it, but resource-factory is Apache-2.0, more complete (Velocity, Paper `dependencies`) and by the run-task maintainer, so one vendor for both tasks. **Supersedes `f` §9 "plugin-yml"** |
| Shadow `com.gradleup.shadow` | **9.6.1** (2026-07-22), repo pushed 2026-12-07 | **Apache-2.0** | `relocate(from, to)` (ant patterns, `%regex[]`), `skipStringConstants`, `mergeServiceFiles()`, `minimize { exclude }`, `enableAutoRelocation`. Docs: "Be specific"; **relocating Kotlin stdlib is not recommended if the project uses Kotlin Metadata or Reflection**; auto-relocation "can significantly slow" the build. Not covered by the page (UNVERIFIED): `.kotlin_module` handling, 9.x CC status | **Depend** (already a dependency). Apply only when `packaging = SHADE`. Our defaults: relocate `studio.sculk`, `kotlin`, `kotlinx` under the author's package (author supplies a prefix, no default `shadow.*`), `mergeServiceFiles()`, **no `minimize()`** (serialization descriptors, ServiceLoader), refuse GPL groups (`f` §5) |
| jpenilla `gremlin` (`xyz.jpenilla.gremlin-gradle` + `gremlin-runtime`) | **0.0.9** (2025-08-12), repo pushed 2026-12-01; **zero-ver, 29 stars** | **Apache-2.0** | Resolves a Gradle `Configuration` at build time to a flat `dependencies.txt`; runtime resolves, caches, relocates (`RelocationProcessor`), appends to classpath; `DefaultsPaperPluginLoader` is a ready Paper `PluginLoader`; also Velocity/Fabric appenders | **Do not depend on 0.0.x for 6.0; reimplement the small part.** Reason: the Paper path (PluginLoader + `MavenLibraryResolver`) is ~60 lines and Paper's own docs, and gremlin's flattened list is the one idea worth copying: **generate the resolved coordinate list at build time** so the runtime loader needs no resolution rules. Revisit when gremlin reaches 0.1+/1.0; never expose its types in our public API |
| `paperweight-userdev` | **2.0.0-beta.24** (2026-09-25); still beta | **LGPL-2.1** (`license/LGPLv2.1.txt`; GitHub detector shows none) | Mojang-mapped `net.minecraft` access; Gradle ≥ 9.7.1, Java 21 per `f` | **Do not depend or wrap.** Only the internals tier (`sculk-internals-*`, "only where a benchmark justifies") needs it, and that is an in-repo build concern. Authors who want it apply it themselves; the plugin may detect it (`withPlugin`) to skip `compileOnly paper-api`. LGPL is a build-time tool, not shipped in a plugin jar, so no distribution issue, but bundling it into our plugin jar would pull LGPL into a published artifact |
| Paper `PluginLoader` / `MavenLibraryResolver` | Paper 26.3 docs | Paper API: MIT (see `LICENSING.md`) | The supported runtime library mechanism for `paper-plugin.yml` | **Use directly** from a generated/shipped `SculkLibraryLoader` (§4) |
| SpongeGradle `ore`/`vanilla` (for reference) | 2.5.1 (2026-10-25) | MIT | Sponge-only | Out of scope |

Licence summary for what the Gradle plugin would bundle or depend on: run-task, resource-factory, Shadow, gremlin
(if ever) = Apache-2.0, fine for use inside proprietary plugins and for redistribution with a NOTICE. **Flag: paperweight
= LGPL-2.1 (do not bundle). IntelliJ Minecraft Development plugin = LGPL-3.0 (§8, do not copy its templates).**
No GPL/AGPL and no "no licence" repository was found among the candidates.

## 4. Paper / Velocity metadata (as of Paper 26.3, Velocity 4.3.x)

### 4.1 `paper-plugin.yml` (docs.papermc.io, read 2026-12-07)

| Field | Facts |
| --- | --- |
| `name`, `version`, `main`, `description`, `api-version` | `api-version` is a string such as `'26.3'`; minor versions honoured from 1.20.5; valid 1.13–26.3 (the plugin.yml page; the Paper page example uses `'26.3'`). Omitted = legacy plugin + warning. Servers older than the value refuse to load |
| `bootstrapper`, `loader` | FQCN of `PluginBootstrap` / `PluginLoader`. Bootstrapper "highly experimental" per the page. No `commands` field (Brigadier only) |
| `dependencies.bootstrap` / `dependencies.server` | Per entry: `load` (`BEFORE`/`AFTER`/`OMIT`, default `OMIT` = undefined order), `required` (default true), `join-classpath` (default true). Paper plugins **do not** derive load order from the dependency list; use `load` |
| Isolation | A Paper plugin cannot see another plugin's classes without declaring a dependency (`join-classpath: true`); others cannot see yours |
| `folia-supported`, `provides`, `load-before`, `has-open-classloader` | **Not documented on the Paper-plugins page.** `folia-supported` and `provides` exist in resource-factory's Paper model; `load-before` and `has-open-classloader` do not appear there (UNVERIFIED whether Paper 26.3 still reads them). Treat as unsupported in generated output until checked against the Paper 26.3 source in the spike |
| Libraries in `paper-plugin.yml` | The page documents libraries **only through `PluginLoader`** (`JarLibrary`, `MavenLibraryResolver` with `addDependency`/`addRepository`). There is no `libraries:` key for this flavour (UNVERIFIED negative). So "Paper `libraries` loader entries" for a Paper plugin means *generating a `PluginLoader` class*, not YAML |
| Repository rule | "Do not use Maven Central directly as a CDN" (ToS, rate limits). Use `MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR` with `RemoteRepository.Builder("central", "default", ...)`. Paper warns on any repo URL on `*.maven.org`/`*.maven.apache.org`. Mirror override: env `PAPER_DEFAULT_CENTRAL_REPOSITORY` or system property `org.bukkit.plugin.java.LibraryLoader.centralURL` |

### 4.2 `plugin.yml` (Bukkit flavour)

`libraries:` is a list of `group:artifact:version`; Paper downloads them **from Maven Central only** (override via the
same env var / system property), adds them to the plugin classpath, no shading or relocation needed. Experimental
`paper-skip-libraries: true` skips resolving them (meant for use with a plugin loader) and `paper-plugin-loader` names a
loader class. `load` is `STARTUP`/`POSTWORLD` (default `POSTWORLD`); `depend`, `softdepend`, `loadbefore`, `provides`,
`api-version` as above.

Consequence for Sculk: `libraries:` can only name artifacts on Central. All `studio.sculk:*` modules, kotlin-stdlib,
coroutines and serialization are on Central (ADR-0015), so the Bukkit flavour works with `libraries:`; third-party
adapters on CodeMC or other repos need the Paper-plugin flavour with a custom `PluginLoader`. The Gradle plugin should
therefore emit `libraries:` for `RUNTIME_LOADER` + Bukkit flavour, and a generated loader class for the Paper flavour.
The Maven-Central-as-CDN warning applies to `libraries:` as implemented by Paper (it uses the mirror by default); our
generated `PluginLoader` must use the mirror constant, never `repo1.maven.org`.

### 4.3 Velocity 4.3

- `velocity-plugin.json` required fields: `id` and `main`; optional `name`, `version`, `description`, `url`, `authors`,
  `dependencies` (`[{id, optional}]`). Id must match `[a-z][a-z0-9-_]{0,63}`. The same file is generated by the
  `velocity-api` annotation processor from `@Plugin`, or may be written by hand (docs.papermc.io Velocity "creating
  your first plugin"; ids from resource-factory source).
- Annotation processor: the processor is the `velocity-api` artifact itself (`annotationProcessor` in Gradle; in Maven 4
  a dependency with `<type>processor</type>`, in Maven 3 `annotationProcessorPaths`). **On JDK 23+ annotation processing
  is off by default; Maven needs the processor added explicitly** (page caution).
- `velocity-api` 4.3.1 release; docs show 4.3.2-SNAPSHOT.
- Recommendation: generate `velocity-plugin.json` from the DSL (resource-factory) rather than rely on `@Plugin` + kapt/ap.
  Kotlin projects would need `kapt` for `@Plugin`; that is a second compiler toolchain for no benefit. The Velocity page
  that documents the file's full field list returned 404 at `/velocity/dev/plugin-metadata/`; the field list above is from
  `docs.papermc.io/velocity/dev/velocity-plugin-json/` as indexed by search (UNVERIFIED against the live page).

## 5. Maven side

| Item | State on 2026-12-07 |
| --- | --- |
| Maven | **3.10.2** current recommended (JDK 8+), 3.9.16 maintained, **4.0.0-rc-7** "not safe for production" (JDK 17+). 4.0 GA has not shipped; `f`/ADR-0010 plan stays: target Maven 3.9/3.10, smoke-test 4.0-rc |
| `maven-plugin-plugin` | **3.16.0** stable (4.0.0-beta-2 exists, 2026-09-09) |
| `maven-plugin-annotations` | **3.16.0** stable (4.0.0-beta-3). `provided` scope, retention CLASS |
| `maven-shade-plugin` | **3.6.2** (2026-03-05). Corrects `f` §6 "3.6.0 UNVERIFIED" |
| `maven-invoker-plugin` | **3.10.1** (2026-05-05) |
| `maven-plugin-testing-harness` | **3.5.1** latest stable (4.0.0-beta-4 exists). `@MojoTest` / `@InjectMojo` / `@MojoParameter` |
| `maven-verifier` | **retired at 2.0.0**; new tests should use **Maven Executor** (JUnit-driven, forked or embedded) per Apache's plugin-testing guide |
| `kotlin-maven-plugin` | **2.5.0** (2026-12-02); repo targets 2.4.21 |
| Takari lifecycle | 2.4.0 (2026-11-07), not needed |

**Kotlin Mojos.** `maven-plugin-plugin` reads annotations from class files and Javadoc from sources; Apache's page
documents only Java (UNVERIFIED that Kotlin KDoc is read; ASM scanning of bytecode is the usual explanation but Apache's
page does not state it). A Kotlin `@Mojo extends AbstractMojo` with `@Parameter` is a known working pattern
(gantsign `kotlin-maven-plugin-tools` example, 2020s-era, UNVERIFIED for current versions). Practical setup:
`<packaging>maven-plugin</packaging>`, `kotlin-maven-plugin` compile execution before the (disabled-default) javac
executions, `maven-plugin-plugin` `descriptor` goal in `process-classes`. Kotlin does not read `@Parameter`
Javadoc descriptions, so put the user-facing descriptions in `@Parameter`-less constants or in the generated `plugin.xml`
via `description` attributes (UNVERIFIED API; spike item). **Fallback that avoids the whole risk: write the Mojo shells
(~100 lines) in Java and call Kotlin logic in `sculk-tooling-core`.** For a solo maintainer this is the lower-risk choice
and is what I recommend; the project rule is "Kotlin where it helps", not "Kotlin everywhere".

**Testing.** Unit: `maven-plugin-testing-harness` 3.5.1 for Mojo wiring. Integration: `maven-invoker-plugin` 3.10.1
(`src/it/*` fixture projects, Groovy/BeanShell verify scripts) because it exercises a real lifecycle and is run by Maven
itself, which matches the gate "generated projects build under Maven". Maven Executor only if JUnit assertions on log
output are wanted. Whether each tool works on Maven 4 is not stated by Apache (UNVERIFIED): run the invoker suite against
3.9.16 and 4.0.0-rc-7 in CI.

**Goals worth shipping (metadata + verification).** `sculk:generate-metadata` (writes `plugin.yml` /
`paper-plugin.yml` / `velocity-plugin.json` into `target/classes`, same model as the Gradle plugin through a shared
`sculk-tooling-core`), `sculk:verify` (Doctor checks that are static: Kotlin duplication, relocation collisions,
`libraries` entries vs dependency tree, jar class-file version), `sculk:report` (compatibility). Resource-pack build and
run-server stay Gradle-only (Maven has `exec` and community plugins; do not chase parity). Build tooling shared
by both plugins goes in one non-published or published `sculk-tooling-core` JVM module with no Gradle or Maven types.

**BOM and `sculk-paper-all` for Maven consumers.** Gradle publishes `.module` metadata next to the POM; Maven ignores it.
Per Gradle's docs, what Maven sees: dependency constraints become `<dependencyManagement>` (not transitive, unlike
Gradle), rich versions publish the `requires` version, **capabilities are not published**, feature variants become
extra artifacts with optional dependencies. Consequences:

1. The BOM from `java-platform` (`from(components["javaPlatform"])`) becomes a real `<dependencyManagement>` BOM; import it
   with `<scope>import</scope>`. Gradle warns that "BOMs lack api/runtime scoping"; a platform declaring `api` and
   `runtime` constraints loses that distinction in Maven. Declare only `api` constraints.
2. A `java-platform` project cannot apply `java`/`java-library`. Dependencies (not constraints) need
   `javaPlatform { allowDependencies() }`. For `sculk-paper-all` (POM-only aggregate) that is intentional: it *is* a
   dependency set. Keep it a separate `java-platform`-or-`java-library`-without-sources module; **do not put it in the BOM**
   (a BOM that also pulls everything defeats `dependencyManagement`).
3. Do not use Gradle-only features in published modules (capabilities, `testFixtures` variants with capabilities, strictly
   versions): Gradle emits warnings at publish; suppress only deliberately
   (`suppressPomMetadataWarningsFor`). `testFixtures` already publish as classifier jars in the POM (`f` §6).
4. Gradle's validation rule: if a module has dependencies, at least one must carry a version in the metadata. BOM-managed
   dependency-less constraints are fine in the platform.
5. `sculk-paper-all` as POM-only: for Gradle consumers Gradle metadata is still emitted; make sure
   `packaging=pom` is expressed (publish via `MavenPublication` with `pom { packaging = "pom" }`; `java-platform` does
   this automatically). Test it in the Maven consumer project, not just in Gradle.

## 6. Version catalog and BOM generated from the module list

- `version-catalog` plugin + `maven-publish`: `from(components["versionCatalog"])`; artifact is a plain TOML, published with
  `.toml` extension. Consumers: `versionCatalogs { create("sculk") { from("studio.sculk:sculk-catalog:6.0.0") } }`.
  Gradle's page states: only TOML or the `catalog { }` extension can be published; **a catalog declared in
  `dependencyResolutionManagement.versionCatalogs` cannot**; `from()` is allowed once; TOML cannot express classifiers,
  artifact types, excludes or capabilities; catalog versions are *requests*, not enforced; a plugin entry's version only
  constrains its marker artifact. Pitfalls for Sculk: (a) `testFixtures` jars need a classifier, which TOML cannot
  express, so the catalog cannot offer them (document the `testFixtures(...)` accessor in docs); (b) never name a
  programmatic catalog `libs` if `gradle/libs.versions.toml` exists; (c) republish only Sculk modules plus the few aligned
  libraries (`f` §6); (d) put the `sculk` Gradle plugin in `[plugins]` so `alias(sculk.plugins.sculk)` works.
- Generation: iterate the project list once (one source: the module list in `settings.gradle.kts` /
  `MODULES.md` rows marked published) and feed both `java-platform` constraints and `catalog { library(...) }`. A single
  `generateBom` task driven by `ModuleRules` (already in `build-logic`) avoids drift; a check task compares the generated
  set to `publishedModules` and fails CI if a published module is missing from both. Micronaut's pattern (melix blog,
  2023) is the same: every module ships a BOM and the catalog is generated alongside it, as "a list of dependencies you
  can pick from, not a set you must use". I could not find Ktor's or Kotlin's own generation approach in the sources read
  (UNVERIFIED).
- Community option `dev.aga.gradle.version-catalog-generator` (generates a catalog *from* a BOM, consumer side) and
  `io.github.gradlebom.generator-plugin` exist; not needed for 30 lines of build-logic.
- Order in `sculk.publish`: BOM and catalog publish with the same version as modules and are the last items in the
  release job, so a consumer who resolves the BOM never sees a half-released set (Central Portal publishes a deployment
  atomically; vanniktech 0.37.0 handles `java-platform` and `version-catalog` components, per `f` §4).

## 7. "Doctor": comparable ecosystems and checks that matter

Prior art (general knowledge, not re-fetched; UNVERIFIED as quotes): `flutter doctor` prints a ticked/crossed checklist per
toolchain component with a one-line fix per failure and a final summary; `brew doctor` and `npm doctor` do the same.
Paper itself warns at startup about: legacy plugin (no `api-version`), plugin using `*.maven.org` as a library repo
(confirmed in the Paper docs above), deprecated/experimental API use, and running on an unsupported Java. Design rules:
read-only, one fix line per problem, exit code non-zero only for errors, machine-readable JSON for CI, runs as Gradle
`sculkDoctor` and Maven `sculk:verify`, and as an optional in-server `/sculk doctor` that reuses the runtime checks.

| Check | Where it runs | Severity | Notes |
| --- | --- | --- | --- |
| Build JDK ≥ toolchain needed; target bytecode ≤ server Java (jar class version vs `COMPATIBILITY.md` floors: 65 for the 1.21.4 floor, 69 for Java 25 servers) | build | error | Reuses `VerifyBytecodeLevel` logic |
| Server Java too old for the declared `api-version` (26.x needs Java 25) | build + runtime | error | Table from `COMPATIBILITY.md` |
| `api-version` missing or newer than the Paper API compiled against | build | error/warn | Paper warns "legacy plugin" otherwise |
| Kotlin stdlib present both shaded and as `libraries`/loader entry, or present twice at different versions | build (jar scan) | error | Classloader duplication is the common failure |
| Kotlin stdlib relocated while `kotlin-reflect`/kotlinx-metadata is used | build | error | Shadow docs warn against it |
| Missing `libraries`/loader entry for a `compileOnly` Sculk module that is not shaded | build | error | Compare dependency tree vs metadata |
| Library repo is `*.maven.org` / uses Central as CDN | build | warn | Paper emits a console warning too |
| `libraries:` lists an artifact not on Central (Bukkit flavour) | build | error | Only Central is read |
| `folia-supported` not set but Sculk module use or scheduler API is region-based | build | warn | Compare against module `THREADING.md` marker |
| Relocation collisions: two relocations map to the same target; relocation prefix equals another plugin's; `META-INF/services` not merged; `.kotlin_module` collisions | build (jar scan) | error | `mergeServiceFiles()` default |
| GPL/LGPL group in the shaded set (`com.github.retrooper`, `net.dmulloy2`, trove4j, ...) | build | error | `f` §5 stance |
| Both a Paper plugin and a Bukkit-style metadata file in the jar, or `bootstrapper` set while the main class is `JavaPlugin`-only | build | error | ADR-0008 |
| `velocity-plugin.json` id pattern, duplicate annotation processor output | build | error | |
| Two Sculk runtimes of different versions on one server (shared classloader on `join-classpath: true`) | runtime | warn | `sculk-velocity-runtime` is the sanctioned shared copy |
| Running on an unsupported Paper build (below floor or an untested newer major) | runtime | warn | Pinned builds, not versions (`COMPATIBILITY.md`) |
| Project-level: ABI dump stale, verification metadata missing, wrapper below 9.7 | build | info | Only for repos that apply the Sculk convention |

## 8. Project generators

| Option | Facts | Fit |
| --- | --- | --- |
| `gradle init` custom type via `BuildInitSpec` | Interface is **still incubating** (introduced 8.12, in 9.9.0 javadoc). Types are discovered via `ServiceLoader`, selected with `init --type`, parameters via `BuildInitParameter`. The user guide's build-init page documents only built-in types and says nothing about loading third-party specs (UNVERIFIED loading mechanism, as in `f` §8). One generator per type. Gradle only; no Maven output | Not for 6.0 |
| IntelliJ "Minecraft Development" plugin (`minecraft-dev/MinecraftDev`, release 1.9.1-2026.2, 2026-11-10) | **LGPL-3.0**. Project templates live in a separate `minecraft-dev/templates` repo pinned as a submodule (README shows commit `5bb14a6`; template engine not stated, UNVERIFIED). No third-party template plug-in mechanism is documented; adding a "Sculk" template would be a pull request to their repos. Generic IntelliJ file templates exist (`fileTemplateGroup` extension point) but do not do multi-file project creation ("child or multiple files ... not supported") | Worth a courtesy PR later; do not copy their templates (LGPL) and do not depend on it |
| Web generator (Spring-initializr style / Fabric template generator) | Pure function `(options) -> zip`; same engine can emit Gradle and Maven. Fits the Astro docs site (docs.daisy.cat, Cloudflare Workers) as a static page that builds the zip client-side from templates stored in the repo | **Recommended primary** |
| CLI (`bunx create-sculk-plugin` / small JVM jar) | Same template tree; useful offline and for CI | Secondary; thin wrapper over the same templates |
| GitHub "template repository" per flavour | Zero code, but cannot offer options and drifts | Fallback / README link |

**Recommendation for a solo maintainer.** One template tree in the repo (`tooling/templates/…`) with a single
Mustache-style placeholder set (`{{group}}`, `{{artifact}}`, `{{pluginName}}`, `{{flavour}}`, `{{platform}}`, `{{build}}`),
rendered by (a) a small Kotlin/JS-free TypeScript function in the docs site that outputs a zip, and (b) the same function
as `bunx create-sculk-plugin`. The M6 gate ("generated projects build under Gradle and Maven") is then a CI matrix:
render N option combinations, run `./gradlew build` and `mvn verify` on each against the just-published snapshot, using
the existing `consumers/*` idea from `f` §6. Extending `gradle init` is a later nice-to-have once `BuildInitSpec`
stabilises.

## 9. Open items / spikes before M6 code starts

1. `has-open-classloader`, `load-before`, `libraries` for Paper-plugin flavour: confirm against Paper 26.3 source
   (`PaperPluginMeta` / loader) before the Doctor and generator emit or check them.
2. Does resource-factory 1.5.0 pass `--configuration-cache` and `--isolated-projects` on Gradle 9.9.3 (plugin-publish 2.2.1
   requires an explicit declaration on our side, and ours must not claim more than our dependencies allow)? Run once.
3. `kotlin-maven-plugin` + `maven-plugin-plugin` 3.16.0 with a Kotlin Mojo (descriptor from Kotlin class files; KDoc
   not read) versus Java Mojo shells. Decide after a one-hour spike; default Java shells.
4. Kotlin 2.5.0 is out; the repo is on 2.4.21. KGP 2.5.0's "fully supported" range stops at Gradle 9.8.1, below the wrapper
   (9.9.1). Do not bump in M6 unless the author plugin needs it; generated projects pin their own Kotlin.
5. TestKit: confirm the cost of `withGradleVersion` for 9.7.0 and 9.9.3 in CI (cache the TestKit dir).
6. Paper API metadata `latest` is `26.4-rc-2.build.48-alpha`; generated projects must pin the stable build from the same
   `servers.json`-style source and never resolve `latest` or `+` in published templates (stale in `f` §8: "26.3.build.*").

## 10. Recommendation

1. **Gradle plugin**: `studio.sculk` plugin, published with `com.gradle.plugin-publish` 2.2.1, minimum Gradle 9.7, built with
   `kotlin-dsl`-compatible language level 2.2, declares `configurationCache` and `isolatedProjects` compatibility only after
   a TestKit run on 9.7.0 and 9.9.3 proves both. Public DSL is `Property`/`Action`/enum based, no operator overloads.
2. **Depend on** run-task 3.1.0, resource-factory 1.5.0 and Shadow 9.6.1 (all Apache-2.0); **drop the `de.eldoria` plugin-yml
   recommendation of `f` §9**. **Reimplement** the Paper `PluginLoader`/`MavenLibraryResolver` generation (small, generated
   at build time from the resolved dependency list, using Paper's Central mirror constant). **Do not depend on** gremlin
   0.0.9 (too young) or paperweight (LGPL-2.1; internals tier only, applied by the author).
3. Emit `libraries:` for Bukkit-flavour plugins (Central only) and a generated `PluginLoader` for Paper-flavour plugins;
   Velocity gets a generated `velocity-plugin.json`, never the annotation processor.
4. **Maven plugin**: Java Mojo shells over a shared `sculk-tooling-core`, `maven-plugin-plugin` 3.16.0, tested with
   `maven-invoker-plugin` 3.10.1 on Maven 3.9.16 and 4.0.0-rc-7; goals `generate-metadata`, `verify`, `report`. Gradle
   keeps run-server, resource pack and Migrate.
5. **BOM + catalog + `sculk-paper-all`** generated from one module list; BOM carries `api` constraints only; `sculk-paper-all`
   stays out of the BOM; Maven consumer project is the test, not Gradle alone.
6. **Generator**: template tree in the repo, a static page in the docs site plus `create-sculk-plugin`, CI renders combinations
   and builds each under Gradle and Maven. `BuildInitSpec` and the IntelliJ plugin are follow-ups, not 6.0 work.
7. **Doctor** is one check catalogue (§7) shared by Gradle task, Maven goal and an optional `/sculk doctor`; start with
   the six build-time errors that cause real outages (Java/bytecode level, stdlib duplication, missing loader entries,
   relocation collisions, GPL in shaded set, `api-version`).

## Sources (read 2026-12-07 unless noted)

- https://plugins.gradle.org/m2/ metadata: `com.gradle.plugin-publish` 2.2.1 (2026-09-10), `xyz.jpenilla.run-paper` 3.1.0 (2026-08-08), `xyz.jpenilla.resource-factory` 1.5.0 (2026-11-23), `xyz.jpenilla.gremlin-gradle` 0.0.9, paperweight-userdev 2.0.0-beta.24 (2026-09-25)
- https://repo1.maven.org/maven2/ metadata: shadow-gradle-plugin 9.6.1, maven-plugin-plugin 3.16.0 / 4.0.0-beta-2, maven-plugin-annotations 3.16.0 / 4.0.0-beta-3, maven-invoker-plugin 3.10.1, maven-shade-plugin 3.6.2, apache-maven 3.10.2 / 4.0.0-rc-7, maven-plugin-testing-harness 3.5.1, maven-verifier 2.0.0, kotlin-maven-plugin 2.5.0, gremlin-runtime 0.0.9
- https://services.gradle.org/versions/current (9.9.3, 2026-11-27); https://repo.papermc.io/repository/maven-public/ (velocity-api 4.3.1 / 4.3.2-SNAPSHOT; paper-api latest `26.4-rc-2.build.48-alpha`)
- GitHub API licence/releases: jpenilla/run-task (Apache-2.0, v3.1.0), jpenilla/resource-factory (Apache-2.0, v1.5.0), GradleUp/shadow (Apache-2.0, 9.6.1), jpenilla/gremlin (Apache-2.0, v0.0.9), eldoriarpg/plugin-yml (MIT, v0.9.0), Minecrell/plugin-yml (MIT, archived), PaperMC/paperweight (`license/LGPLv2.1.txt`), minecraft-dev/MinecraftDev (LGPL-3.0, 1.9.1-2026.2)
- https://github.com/jpenilla/resource-factory (README + `PaperPluginYaml.kt`, `VelocityPluginJson.kt` on master); https://github.com/jpenilla/run-task (README, release v3.1.0 notes); https://github.com/jpenilla/gremlin
- https://docs.gradle.org/current/userguide/: `publishing_gradle_plugins`, `implementing_gradle_plugins_binary`, `configuration_cache_requirements`, `isolated_projects`, `test_kit`, `version_catalogs`, `java_platform_plugin`, `publishing_gradle_module_metadata`, `compatibility`, `build_init_plugin`; BuildInitSpec javadoc (9.9.0)
- https://kotlinlang.org/docs/gradle-configure-project.html (KGP 2.5.0 vs Gradle table)
- https://docs.papermc.io/paper/dev/getting-started/paper-plugins/ ; https://docs.papermc.io/paper/dev/plugin-yml/ ; https://docs.papermc.io/velocity/dev/creating-your-first-plugin/ ; https://docs.papermc.io/velocity/dev/velocity-plugin-json/ (via search only)
- https://gradleup.com/shadow/configuration/relocation/
- https://maven.apache.org/download.cgi ; https://maven.apache.org/plugin-tools/maven-plugin-plugin/examples/using-annotations.html ; https://maven.apache.org/plugin-developers/plugin-testing.html
- https://github.com/minecraft-dev/MinecraftDev ; https://plugins.jetbrains.com/docs/intellij/providing-file-templates.html
- https://melix.github.io/blog/2023/03-12-micronaut-catalogs.html (search result only; not fetched)
