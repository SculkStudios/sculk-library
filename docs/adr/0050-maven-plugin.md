# ADR-0050: The Sculk Maven plugin and its descriptor processor

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

M6's gate is that generated projects build under Gradle and Maven. ADR-0049 put everything a build tool
needs that is not build-tool glue into `sculk-tooling-core` so a Maven plugin could share it: the metadata
writers, the Paper loader source, the module table and the Doctor. `docs/research/m-m6-tooling.md` §5
recommends Java Mojo shells over that core, `maven-plugin-plugin` 3.16.0 for the descriptor,
`maven-invoker-plugin` 3.10.1 for tests, and Maven 3.9.x with a 4.0 release candidate as the test matrix.

Two of those recommendations assume a Maven build. This repository is built by Gradle only, and a Maven
plugin jar is only usable when it carries `META-INF/maven/plugin.xml`, which `maven-plugin-plugin` writes
from the Mojo annotations and Javadoc. The options were: run `maven-plugin-plugin` through a downloaded
Maven inside the Gradle build; apply GradleX's `org.gradlex.maven-plugin-development` 1.0.3, which runs
plugin-tools 3.15.1 in a Gradle worker; or generate the descriptor ourselves. The first makes every
`build` depend on a Maven download and a second dependency resolver that Gradle's dependency
verification does not see. The second was last released in February 2025, predates Gradle 9, and brings
plugin-tools' whole graph (Maven core, Plexus, Sisu, Velocity, QDox) under verification for one XML file.
A Maven build also cannot add dependencies to the project it runs in, so the Gradle plugin's
`sculk { modules(...) }` has no direct equivalent, and Maven's own shading is `maven-shade-plugin`,
configured in the author's POM rather than by Sculk.

## Decision

- **`sculk-maven-plugin`**, `studio.sculk:sculk-maven-plugin`, published with POM packaging
  `maven-plugin` and goal prefix `sculk`, requiring Maven 3.9 and Java 21. Its Mojos are Java (about 500
  lines) and call `sculk-tooling-core`; it compiles against the Maven 3.9.16 API (`maven-plugin-api`,
  `maven-core`, `maven-model`, `maven-artifact`) `compileOnly` and without their dependencies, because
  Maven supplies them at run time. Like the Gradle plugin it applies `sculk.publish-kotlin`, not
  `sculk.publish`, so `PublishedModules` keeps it out of the BOM, the catalog and `sculk-paper-all`.
- **The descriptor comes from an annotation processor**, `tooling/maven-descriptor` (never published).
  javac runs it on the Mojos and it writes `plugin.xml` in the shape `maven-plugin-plugin` writes, with
  each goal's and parameter's Javadoc as its description, inherited `@Parameter` fields included. It
  models the annotations the plugin uses and fails compilation on `@Component` and `@Execute`, which it
  does not model, rather than drop them. The plugin's own coordinates reach it as `-A` options from the
  build. Its unit tests compile sample Mojos with `javax.tools`; the functional test builds the same
  sources with `maven-plugin-plugin` 3.16.0 and requires both descriptors to agree on every goal's
  phase, resolution scope, implementation, threading and every parameter's type, requiredness,
  editability, default and property.
- **Goals.** `sculk:metadata` (bound to `generate-resources`) writes `plugin.yml`, `paper-plugin.yml` or
  `velocity-plugin.json` into a resource directory and, for a Paper plugin that loads libraries, the
  loader source into a compile source root. `sculk:doctor` (bound to `verify`) runs the six build-time
  checks and writes `target/sculk/doctor.txt` and `doctor.json`. `sculk:relocations` (unbound) prints the
  `maven-shade-plugin` 3.6.2 configuration the plugin needs and writes it to
  `target/sculk/maven-shade-plugin.xml`. The configuration uses the `sculk { }` names: `flavour`,
  `packaging`, `mainClass`, `apiVersion`, `pluginName`, `pluginDependencies` with `name`, `required`,
  `load`, `joinClasspath`, `bootstrap`, and the rest, with the same defaults.
- **Scope decides where a dependency goes.** Sculk modules are ordinary dependencies versioned by the
  imported BOM. Under `LIBRARY_LOADER`, every compile- and runtime-scope jar is listed for the server
  except what the server provides and the Sculk modules that link against another plugin, which must be
  shaded; `provided` means neither loaded nor shaded. Under `SHADE`, and always on Velocity, every
  compile-scope jar is shaded. The rule is `PluginLayout.isLoadable` in the tooling core, which the
  Gradle plugin now uses too.
- **Sculk states the shading; `maven-shade-plugin` does it.** `sculk:relocations` prints an
  `<artifactSet>` with only the must-shade modules under `LIBRARY_LOADER`, or the relocations of
  `studio.sculk`, `kotlin` and `kotlinx` under the relocation prefix (the plugin's own package excluded)
  under `SHADE`, plus service-file merging and signature filtering. The functional tests paste the
  printed configuration into the fixture POM and build with it.
- **The Doctor checks what was built.** It reads the relocations from the POM's `maven-shade-plugin`
  configuration and decides which components were shaded by finding their classes in the jar, at their
  own path or a relocated one (`ShadedComponents` in the tooling core), so a POM that drifts from the
  printed configuration is caught. `BuildFacts` now names the build tool, and every finding's fix names
  the setting in that tool: `provided` scope rather than `compileOnly`, `<apiVersion>` rather than
  `sculk { apiVersion }`.
- **Tests.** `./gradlew :sculk-maven-plugin:functionalTest` publishes the plugin and the modules its
  fixtures use into the consumer test repository and runs real Maven builds of a Bukkit-style plugin with a
  shaded integration, a Paper plugin with a generated loader, a relocated Velocity plugin, a Doctor
  failure and an invalid configuration on Maven 3.9.16, 3.10.2 and 4.0.0-rc-7, each downloaded and
  checked against the SHA-512 Apache publishes (`MavenDistributions` in `build-logic`, which
  `verifyConsumers` now uses too). Like the Gradle plugin's, it needs the network and runs in CI's build
  job, not in `build`.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| `maven-plugin-plugin` through a downloaded Maven in every build | `build` would need Maven and Maven's own resolver, outside Gradle's dependency verification. It stays as the reference the functional test compares against. |
| GradleX `maven-plugin-development` 1.0.3 | Unreleased since February 2025, older than Gradle 9 and plugin-tools 3.16; puts plugin-tools' whole dependency graph under verification for one file. |
| A hand-written `plugin.xml` | Drifts from the Mojos; the processor reads the annotations the Mojos already carry. |
| Kotlin Mojos | `maven-plugin-plugin` reads Javadoc only from Java sources, and an annotation processor sees only Java sources; the Mojos are thin enough that Java costs nothing. |
| `maven-invoker-plugin` | Needs a Maven build to run it. JUnit driving the pinned Maven directly gives the same real-lifecycle builds with assertions in the language of the rest of the suite. |
| A `modules` parameter that adds Sculk dependencies | A Maven plugin cannot change the project's dependencies before compilation; the BOM import already gives versionless modules. |
| Sculk shading in its own goal | Reimplements `maven-shade-plugin`; authors already know it, and the Doctor checks its result. |
| Run-server goals | Maven has `exec` and community plugins; research §5 recommends no parity chase. |

## Consequences

A Maven author gets the same metadata, loader and Doctor as a Gradle author, from the same tooling core,
and adds one `<plugin>` plus, when shading, the configuration `sculk:relocations` prints. A change to the
Mojos' annotations changes the descriptor without a second file to edit, and a change that
`maven-plugin-plugin` would read differently fails the functional test. `maven-shade-plugin` does not
rewrite `.kotlin_module` files as Shadow's `KotlinModuleMetadataTransformer` does; that only affects
`kotlin-reflect`, which Sculk forbids. Run tasks and resource-pack builds stay Gradle-only. Kotlin
compilation in a Maven build is the author's `kotlin-maven-plugin`; Maven KSP stays unavailable
(ADR-0010).
