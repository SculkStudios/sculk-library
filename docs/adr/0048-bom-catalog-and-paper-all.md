# ADR-0048: The BOM, the version catalog and sculk-paper-all, generated from one module list

**Status**: Proposed · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Sculk 6 publishes 61 code modules at one version. An author who picks five of them should write the
version once, in Gradle or in Maven, and an author who wants everything for Paper should write one
dependency. ADR-0015 already decides that a BOM and a version catalog are published beside the modules;
`MODULES.md` adds `sculk-paper-all`. The research (`docs/research/f-build-distribution.md` §6,
`docs/research/m-m6-tooling.md` §5 and §6) settles the shapes: a `java-platform` BOM with `api`
constraints only, because a Maven BOM has no api/runtime split; a catalog published from the
`version-catalog` plugin; the aggregate kept out of the BOM; and a Maven consumer, not Gradle alone, as
the test. What it leaves open is where the list of modules comes from, how aliases are named, and which
modules count as Paper-side.

## Decision

- **One list, read from the build.** A project is a published library exactly when it applies the
  `sculk.publish` convention. The POM metadata, signing and Central target moved into
  `sculk.publish-base`, which the BOM, the catalog and `sculk-paper-all` apply; `sculk.publish` adds the
  sources, Dokka javadoc and licence gate for code modules on top. `PublishedModules` in `build-logic`
  reads the list once every project is configured and feeds the BOM, the catalog, `sculk-paper-all`,
  the aggregated API reference and the consumer test. A module added on any branch joins all of them by
  applying `sculk.publish`; there is no list to edit.
- **`sculk-bom`** (`java-platform`) holds an `api` constraint for every library and for
  `sculk-paper-all`. Gradle publishes it with module metadata; Maven reads it as
  `<dependencyManagement>` and imports it with `<scope>import</scope>`. The `sculk-paper-all` entry
  carries `<type>pom</type>`, written into the POM, because Maven matches managed versions by type and
  the aggregate has no jar.
- **`sculk-catalog`** (`version-catalog`) publishes one version, `sculk`, and an alias per library,
  plus `bom` and `paperAll`. An alias is the module name without `sculk-`, in camel case:
  `sculk-commands-paper` is `commandsPaper`. With dashes, eleven pairs such as `commands` and
  `commands-paper` would make the shorter name a group as well as a library, reachable in the Kotlin DSL
  only as `sculk.commands.asProvider()`; camel case keeps every alias one accessor. The catalog lists
  Sculk modules only, never Paper, Kotlin or test libraries, so it cannot fight the consumer's own
  catalog. Test fixtures need a classifier, which TOML cannot express, so the catalog cannot offer them.
- **`sculk-paper-all`** is a POM-only aggregate (`java-platform` with dependencies allowed, published
  without Gradle module metadata, so Gradle and Maven both read a plain POM and Gradle users need no
  `platform()`). Its members are the libraries that run on a plain Paper or Folia server with nothing
  else installed. A library is out when it is a test kit, when it compiles against anything a Paper
  server does not provide itself (only `io.papermc.paper` and Adventure's `net.kyori` count), or when a
  Sculk module it depends on is out. Today that keeps 32 modules and leaves out:
  - Velocity: `sculk-velocity`, `sculk-commands-velocity`, `sculk-resourcepack-velocity`.
  - Canvas: `sculk-canvas`, which needs `canvas-api` and Java 25.
  - Test kits: `sculk-testkit`, `sculk-testkit-paper`, which belong in test scope.
  - Plugin integrations and packet backends, which need another plugin installed and must be shaded
    rather than loaded by Paper's library loader (ADR-0040). This also keeps every module compiled
    against a GPL plugin (`sculk-packets-packetevents`, `sculk-packets-protocollib`,
    `sculk-craftengine`) out of the aggregate. Their upstream APIs are `compileOnly` and never reach a
    consumer either way.
  - Bindings to a library the author chooses: the SQL driver modules, `sculk-cache-valkey`,
    `sculk-network-valkey`, `sculk-web-ktor`, `sculk-resourcepack-ktor`, `sculk-discord-jda`.
  The rule reads each module's declared `compileOnly` dependencies, so a new module is classified
  without anyone deciding by hand. Neutral modules that need nothing else (`sculk-discord`,
  `sculk-web`, `sculk-cache-caffeine`) are in. Each member keeps its own licence gate; the aggregate
  adds nothing to the runtime classpath that its members do not.
- **Proved by consumers, not by inspecting files.** `:integration-tests:consumers:verifyConsumers`
  publishes every artifact into a repository in the build directory, which it empties first, so nothing
  stale from `~/.m2` can stand in for a missing module. It then runs a Gradle build that resolves
  modules through the BOM alone, through the catalog alone and through `sculk-paper-all`, checking that
  the aggregate resolves exactly its members, against this repository's verification metadata with
  only `studio.sculk` trusted. It also runs Maven 3.10.2, downloaded and checked against the SHA-512
  Apache publishes, which imports the BOM, depends on `sculk-paper-all` and a versionless
  `sculk-data-sqlite`, compiles a Java file that links classes from both and finds a jar for every
  member. The task is not part of `build`.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| A hand-kept module list (in `settings.gradle.kts`, `MODULES.md` or the BOM) | Drifts: branches that add modules would each have to remember the BOM, the catalog and the aggregate. |
| Dashed aliases (`commands-paper`) | Gradle's recommendation, but eleven of our names are prefixes of others, and those libraries would need `asProvider()` in the Kotlin DSL. |
| `sculk-paper-all` with Gradle module metadata | Gradle marks a `java-platform` as a platform; a plain `implementation` dependency on it fails variant selection. |
| Every Paper-capable module in `sculk-paper-all`, integrations included | Integrations must be shaded (ADR-0040) and some link against GPL plugins; an aggregate meant for the library loader would carry modules that cannot work there. |
| Putting the aggregate's members in the BOM as dependencies | A BOM that pulls modules defeats `dependencyManagement` (research §5). |

## Consequences

Publishing order matters only at release: the BOM, the catalog and the aggregate publish in the same
Central deployment as the modules, which the Portal releases atomically. `PublishedModules` reads other
projects' plugins and dependencies after configuration, which Isolated Projects would forbid; the build
does not enable it, and when it does, the list has to move into a settings plugin. The consumer check
needs network for Central and for Maven's own plugins (`maven-compiler-plugin` 3.16.0,
`maven-resources-plugin` 3.5.0, pinned in the fixture and checked with `--strict-checksums` against
Central's checksums only). It belongs in CI's build job after `publishToMavenLocal`, where the artifacts
are already built; it needs no server.
