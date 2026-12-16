# ADR-0049: The Sculk Gradle plugin, its shared tooling core and the Doctor

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Every Sculk plugin needs the same build: a metadata file (ADR-0008), Kotlin and Sculk either loaded by the
server or shaded and relocated (`LICENSING.md`), plugin integrations shaded because Paper's library class
loader cannot see other plugins (ADR-0040), and a server to try it on. Authors write this by hand today, and
the mistakes are the ones that stop plugins loading: a module that is `compileOnly` and never loaded, Kotlin
twice, a shaded GPL API, bytecode newer than the server's Java, a missing `api-version`. ADR-0015 decides the
plugin is published to the Plugin Portal and mirrored to Central; `docs/research/m-m6-tooling.md` (§2–§4, §7,
§10) recommends plugin-publish 2.2.1, Gradle 9.7 as the floor, run-task 3.1.0, Shadow 9.6.1, jpenilla's
resource-factory 1.5.0 for metadata and a generated Paper `PluginLoader`, and one Doctor check catalogue
shared by Gradle, Maven and an in-server command.

One recommendation does not survive contact with the real artifact: resource-factory 1.5.0 publishes its
runtime variant with `org.gradle.plugin.api-version` 9.9.2, the Gradle it was built with. Gradle refuses it on
anything older; on this repository's wrapper (9.9.1) a build applying it fails variant selection, which was
reproduced on 2026-12-07. Depending on it would raise our floor to 9.9.2 and leave the Maven plugin, which
needs the same files, without a model.

## Decision

- **`sculk-gradle-plugin`**, plugin id `studio.sculk`, class `studio.sculk.gradle.SculkPlugin`, published with
  `com.gradle.plugin-publish` 2.2.1 and mirrored to Central by vanniktech's `GradlePublishPlugin` platform.
  Its variants declare `org.gradle.plugin.api-version` 9.7.0, so it loads on Gradle 9.7 and later whatever
  Gradle builds it; it is compiled at Kotlin language and API level 2.3 (2.2 until Kotlin 2.5 deprecated it; Gradle reads 2.3 metadata at its level 2.2) with class-compiled lambdas, because
  Gradle supplies the Kotlin standard library and the configuration cache serialises providers. It declares
  configuration-cache compatibility, proved by TestKit builds that reuse the cache on 9.7.0 and 9.9.1, and
  Isolated Projects compatibility, proved by a TestKit build with Isolated Projects on for both versions: the
  plugin reads and configures only the project it is applied to.
- **`sculk-tooling-core`**, a plain Kotlin module with no Gradle or Maven API (an architecture rule enforces
  it), holds everything a build tool needs that is not build-tool glue: the plugin model, the
  `plugin.yml`/`paper-plugin.yml`/`velocity-plugin.json` writers and their validation, the Paper loader
  source, the provided-API list from `LICENSING.md`, the Sculk module table and the Doctor. The writers are
  ours, not resource-factory's, for the reason above; they quote every value as a JSON string, which YAML
  reads as a double-quoted scalar, so no value can change a file's structure.
- **Neither module is a library.** Both apply `sculk.publish-base` (the tooling core through the new
  `sculk.publish-kotlin`, which `sculk.publish` now wraps), so `PublishedModules` keeps them out of the BOM,
  the catalog's libraries and `sculk-paper-all`. The catalog gains `[plugins] sculk`, so
  `alias(sculkLibs.plugins.sculk)` works with the catalog imported as `sculkLibs`; a catalog named `sculk` would
  clash with the plugin's `sculk` extension.
- **Module facts come from the build.** `PublishedModules.moduleTable` writes each library's name, the groups
  it compiles against and its Sculk dependencies into the tooling core. The tooling core derives from them,
  in one place, a module's platform (Paper, Canvas, Velocity, any) and whether it must be shaded: it, or a
  Sculk module it needs, compiles against an API another plugin provides. That is the ADR-0048 split read
  from the same facts.
- **The `sculk { }` block** is properties, enums from the tooling core (`PluginFlavour`, `Packaging`,
  `LoadOrder`) and `Action` blocks, with distinct names at each level (`pluginName`, `pluginVersion`,
  `mainClass` at the top; `required`, `load`, `joinClasspath`, `bootstrap` in `pluginDependency`; versions
  and builds in `servers`) and no operator overloads. Defaults: flavour `BUKKIT`, `api-version` `1.21.4`
  (Sculk's floor), packaging `LIBRARY_LOADER` and `SHADE` on Velocity, relocation prefix and loader class in
  the main class's package, the Sculk version the plugin was released with.
- **Library loading.** The plugin imports `sculk-bom` at its own version on `implementation` and on a new
  `sculkLibrary` configuration, which `compileOnly` and `testImplementation` extend. Under `LIBRARY_LOADER`,
  requested Sculk modules go to `sculkLibrary`; a must-shade module goes to `implementation` without its
  dependencies and also to `sculkLibrary`, so its dependencies are listed and it is not. The library list is
  the resolved `sculkLibrary` graph, resolved consistently with the runtime classpath, without server-provided
  groups and must-shade modules, so the server resolves the versions the build compiled against. A
  Bukkit-style plugin lists it under `libraries` (Paper reads those from Central only); a Paper plugin gets a
  generated Java `PluginLoader` that hands it to `MavenLibraryResolver` through
  `MAVEN_CENTRAL_DEFAULT_MIRROR`, never `repo1.maven.org`, then through any `libraryRepository` the author
  adds. The last 1.21.4 API has the constant but no 1.21.4 or 1.21.5 server does, so the loader falls back to
  the places a newer server reads it from; `:integration-tests:library-loader` starts a generated loader on
  the oldest and newest Paper anchors. `kotlin-stdlib` is kept out of the shaded set under `LIBRARY_LOADER`, since
  Kotlin's Gradle plugin puts it on `implementation`.
- **Shading.** Shadow 9.6.1 always builds the main jar (`jar` becomes the `plain` classifier). Under `SHADE`,
  and always on Velocity, which has no library loader, `studio.sculk`, `kotlin` and `kotlinx` are relocated
  under the prefix, the plugin's own package is excluded from every relocation, service files are merged,
  `.kotlin_module` files are rewritten by `KotlinModuleMetadataTransformer`, and nothing is minimised.
- **Run tasks.** run-paper and run-velocity 3.1.0 are applied; `runServer`, `runFolia` and `runVelocity`
  start the Paper, Folia and Velocity builds `gradle/servers.json` pins when the plugin is built, each
  overridable in `servers { }`.
- **Doctor.** `sculkDoctor` runs before `check` completes and fails on errors. It reads the finished jar and
  the resolved graphs and runs the tooling core's catalogue: SD001 `java-level`, SD002 `kotlin-stdlib-twice`,
  SD003 `missing-runtime-entry`, SD004 `relocation-collision`, SD005 `shaded-provided-api`, SD006
  `api-version`. Checks take a `BuildFacts` value and never touch the file system, so the Maven plugin can
  build the same facts and an in-server doctor can add runtime checks under the same `DoctorCheck` type.
  Reports go to `build/reports/sculk/doctor.txt` and `doctor.json`.
- **Seams, not features.** Resource-pack builds and typed assets, Migrate, the compatibility report, the
  Maven plugin and the project generator are not in this step; each attaches to the tooling core or to a
  task the plugin already registers. ADR-0051 adds the first three.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| resource-factory 1.5.0 for metadata | Requires Gradle 9.9.2 through its `api-version` attribute; it would also give the Maven plugin nothing to share. |
| resource-factory 1.4.0 | An older release that would be pinned forever and still Gradle-only. |
| gremlin for the Paper loader | 0.0.9, zero-ver; the part we need is a 40-line generated class (research §3). |
| A Kotlin loader class | The loader runs before Kotlin, itself a library, is loaded. |
| Flatten the library list without consistent resolution | Kotlin's Gradle plugin may request a newer stdlib than Sculk; the server would load an older one than the build compiled against. |
| Shade everything by default | Every plugin would carry its own relocated Kotlin and Sculk; LICENSING.md prefers the library loader on Paper. |
| Leave Isolated Projects undeclared | It is proved on both supported Gradle lines; once declared, every later release must keep it, which the functional test enforces. |
| The plugin in the BOM | A BOM aligns runtime libraries; a Gradle plugin is resolved from the plugin classpath. |

## Consequences

Authors write a `sculk { }` block instead of a metadata file, a Shadow block and run-task configuration.
`./gradlew :sculk-gradle-plugin:functionalTest` publishes the plugin and the modules its fixtures use into the
consumer test repository and builds a Bukkit-style, a Paper and a Velocity plugin plus two failing builds on
Gradle 9.7.0 and the wrapper's version, with the configuration cache on, and one Paper build with
Isolated Projects on; like `verifyConsumers`, it needs the
network and runs in CI's build job, not in `build`. The provided-API list in `LICENSING.md` now has an
executable copy in `ProvidedApis`; changing one means changing both. Raising the plugin's Gradle floor, or
moving to resource-factory once it publishes for older Gradle, is a decision for a later ADR. A generated
snapshot plugin cannot be loaded by a real server's library loader, because Central has no snapshots; the
real-server proof waits for the first release or uses `SHADE`.
