# ADR-0052: The runtime Doctor and the shared finding model

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

ADR-0049 built the Doctor's build-time half: six checks (SD001–SD006) in `sculk-tooling-core` over facts a
build collects, with a `DoctorCheck` type meant to be shared with "an in-server doctor". Some failures only a
live server shows: the Java it runs, the build it is, whether Folia is underneath, which other plugins carry
which Sculk and Kotlin, which integration plugins are installed, which jars failed to load and what the server
logged about the plugin (`docs/research/m-m6-tooling.md` §7). `REBUILD.md` lists "runtime checks and
`/sculk doctor`" as what remains of the Doctor in M6.

Two constraints shape where the code goes. The tooling core runs in Gradle's and Maven's class loaders and must
reach no platform type; the runtime must reach no build-tool type. And the catalogue (ids, severities, the
documentation link) has to be one model, or the two halves drift.

## Decision

- **The finding model lives in `sculk-core`**, package `studio.sculk.diagnostics`, where `MODULES.md` already
  puts the diagnostics model: `Severity`, `Finding`, `DoctorCheck<F>` (with a `docsUrl` defaulting to an
  anchor on `docs.sculk.studio/guides/doctor/`) and `DoctorCatalogue` (the `SD` id scheme: `SD0xx` build,
  `SD1xx` runtime, never reused). All `@SculkExperimental`. `sculk-tooling-core` now depends on `sculk-core`
  with `api` instead of `compileOnly`, and its own `Severity`, `Finding` and `DoctorCheck` become type aliases
  of these, so its API and the Gradle plugin's code are unchanged. Only plain value types are reached, so they
  load under the Kotlin standard library Gradle supplies; the core has no other dependency.
- **Three modules, named like the commands modules.** `sculk-doctor` (neutral, `studio.sculk.doctor`): the
  facts model, the runtime catalogue, the report (chat, log text, JSON), the `Doctor` that runs it, the
  `/sculk doctor` command spec and the `FactSource` seam. `sculk-doctor-paper` and `sculk-doctor-velocity`:
  one fact source each and the `PaperRuntime.doctor()` / `VelocityRuntime.doctor()` entry points. The command
  is a neutral `CommandSpec`, so the platform modules need neither command compiler; the plugin registers it
  with `sculk.commands()` like any other command, or adds the `doctor` branch under its own root.
- **Checks are pure.** Each runs over a `RuntimeFacts` value; only the fact sources read the world, and only
  on the Async context (jars, logs). The sources load no class from another plugin: jars are opened as zip
  files and class loaders are asked for resources only. Names that relocation would rewrite (`kotlin.`,
  `studio.sculk.`, coordinates) are joined at run time.
- **Module versions come from a marker.** `sculk.publish` writes `META-INF/sculk/<module>.properties` (name
  and version) into every library jar. The path is unique per module, so the marker survives shading, and
  `ClassLoader.getResources` finds it in the plugin's jar and in library-loaded jars alike.
- **Tested anchors ship with the module.** `sculk-doctor` embeds, at build time, the pinned servers and plugins
  of `gradle/servers.json` (never the canary's), the PacketEvents and ProtocolLib versions of the catalog and
  the published module list.
- **The catalogue**: SD101 `java-runtime`, SD102 `server-version`, SD103 `folia-supported`, SD104
  `shared-runtimes`, SD105 `module-versions`, SD106 `packet-backend`, SD107 `integrations`, SD108
  `unloaded-plugins`, SD109 `server-warnings`. A check that throws becomes an error finding of its own id;
  the others still run.
- **Output.** `/sculk doctor` (permission `sculk.doctor`, operators only by Bukkit's default for an
  unregistered node; on Velocity only a provider or the console grants it) renders fixed MiniMessage templates
  with every value as an unparsed placeholder and a click-to-open docs link. Once the runtime is READY the
  Doctor runs, writes `doctor.json` to the data folder, logs every finding at error level when any finding is
  an error and one line otherwise. `DoctorOptions` turn integrations and packets from optional (warning) into
  required (error), narrow the supported Minecraft range and switch the startup run off.
- **Fakes.** `FakeFactSource` with healthy Paper and Velocity facts ships in `sculk-doctor`'s `testing`
  package, as the integration and resource-pack modules ship theirs, so `sculk-testkit` gains no dependency
  on commands and text.
- **`sculk-doctor-paper` is in `sculk-paper-all`.** ADR-0048's rule picks it, since it compiles only against
  what a Paper server provides; `sculk-doctor-velocity` is not, as it compiles against Velocity.

## Not built

| Item | Why |
| --- | --- |
| Primary-thread blocking | Sculk's executors do not measure how long work holds a tick thread; the development thread checker is M7 (`THREADING.md`). A check would need profiling the Doctor should not invent. |
| Paper library-loader failures of this plugin | A plugin whose libraries fail to resolve never enables, so it cannot report on itself. SD108 reports it from any other Sculk plugin on the server, by its jar in `plugins/` that did not load. |
| Class probes of other plugins | Loading another plugin's classes defines them in its loader and can run its static initialisers. Jar scans and declared `libraries` find unrelocated copies; a Paper plugin whose loader is code shows no libraries. |
| Kotlin version of a shaded copy | Shading drops the stdlib manifest; such copies are reported as `unknown` and not compared. |

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| A new neutral model module | One more published artifact for three types that are the diagnostics model `sculk-core` already claims. |
| The runtime on `sculk-tooling-core` | Puts build tooling on every server and couples the server to the plugin's build. |
| Checks inside `sculk-paper` and `sculk-velocity` | Every plugin would carry the command, the report and the catalogue whether it opts in or not. |
| Fakes in `sculk-testkit` | Would make the test kit depend on `sculk-commands` and `sculk-text`. |
| Read `logs/latest.log` lines by level only | Paper names the plugin in its own warnings; filtering by plugin name and wording keeps other plugins' warnings out. The wording is a heuristic and may miss a reworded warning. |

## Consequences

A plugin opts in with two lines (`val doctor = sculk.doctor()`; `sculk.commands().register(doctor.command())`).
`./gradlew :integration-tests:doctor:verifyDoctor` runs it on Paper 1.21.4 and 26.3, Folia 26.3 and Canvas
26.3, and `verifyVelocity` on Velocity 4.3.1, each with `sculk-luckperms` shaded and LuckPerms absent: the
environment checks pass and SD107 is the only finding. Code built against `sculk-tooling-core`'s `Finding`
or `Severity` now opts in to `SculkExperimental`, as `sculk-gradle-plugin` does. Two plugins both
registering `/sculk` follow the platform's rule: the second keeps only its namespaced label, so a plugin that
expects company names its own root and uses `addBranch`.
