# Q4 review: build, tooling, integration harness, examples and docs

Scope: `build-logic/`, root build files, `.github/workflows/*`, `sculk-bom`, `sculk-catalog`, `sculk-paper-all`,
`sculk-tooling-core`, `sculk-gradle-plugin`, `sculk-maven-plugin`, `tooling/*`, `integration-tests/*`, `examples/*`,
`docs/` and the top-level documents. Read-only review of `dev` at `a16c930d`.

Method and limits: files were read and grepped; docs imports were machine-checked against the `.api` dumps. Gradle was
not run and `docs/node_modules` is absent, so nothing below was measured. Anything that depends on runtime behaviour is
marked "unverified". Effort: S under half a day, M one to three days, L more.

## Executive summary: top 10 changes by value over effort

| # | Change | Why it matters | Effort |
| --- | --- | --- | --- |
| 1 | Serialise real-server runs with a Gradle `BuildService` (`maxParallelUsages`) | `org.gradle.parallel=true` plus no service means one `verifyX` starts every anchor at once (7 servers x `-Xmx2g`, plus bots). This is the most likely cause of the low-memory kills. | S |
| 2 | Make the test server deterministic: peaceful, no mob spawns, clean world per run, loopback bind, watchdog off | Run directories are reused and mobs spawn freely, so the slime incident will recur. The server also listens on all interfaces in offline mode. | S |
| 3 | Move the 26 copies of the results writer, `scenario`, `check` and the polling loops into a shared harness module, and replace the 23 near-identical `verifyX` blocks with one `sculk.server-suite` convention plugin | Removes about 1,000 lines of duplication and the unescaped `Properties` hazard. Fixed sleeps become `awaitTrue`. | M |
| 4 | Cut CI minutes: path filters, move tooling proofs out of the dev-push `build` job, stop the canary firing on every renovate merge | A renovate PR runs about 23 server jobs, databases and hardening on top of a 30 to 40 minute build. Several are open at once. | S to M |
| 5 | Try configuration cache and in-process Kotlin compile, then set worker limits | About 130 projects reconfigure on every invocation, and the Kotlin daemon takes 3 GB beside a 4 GB Gradle daemon. Unverified, but cheap to try. | S |
| 6 | Fix the stale and contradictory documents (list in section 3.1) | README, MODULES, roadmap.mdx, REBUILD, DOCS_ARCHITECTURE and `docs/README.md` disagree with the code and each other. The roadmap page is public. | S |
| 7 | Reorder the docs sidebar for zero to working plugin, add a README quick start and a security page | "Setup" puts Doctor, Publishing and Updates before "Your first plugin". README has no docs link or code. | S |
| 8 | Enforce the "snippets compile" release blocker (and build the docs in CI) | REBUILD lists it as a blocker. The snippet pipeline in `DOCS_ARCHITECTURE.md` does not exist, and about 250 Kotlin fences in guides are plain text. | M |
| 9 | Gradle plugin DX: `permissions { }` block, `runServer` plugin downloads, flavour-aware run tasks, no `afterEvaluate` | Closest competitor features (plugin-yml, run-paper `downloadPlugins`) are missing. | M |
| 10 | Examples that use `studio.sculk` and cover data, discord, web, scenes/NPCs, packs and integrations | All five examples hand-write `plugin.yml` and bypass the plugin Sculk sells. About 20 modules have no example. | M |

---

## 1. Build, CI and harness

### 1.1 Memory: parallel real servers (highest value)

- `build-logic/.../ServerMatrix.kt:186` `registerServerRun` registers one `RunServer` task per anchor, and
  `registerResultsVerification` (`:323`) does `dependsOn(runs)`. Nothing limits concurrency: no `usesService`, no
  `mustRunAfter` between runs (grep of `build-logic` and `integration-tests` finds only the `boot` registry check, the
  consumers repo clean and ABI ordering). `gradle.properties` has `org.gradle.parallel=true` and no
  `org.gradle.workers.max`.
- Each server gets `-Xmx2g` (`ServerMatrix.kt:240`) and each client bot `-Xmx256m` (`BotDriver.kt:~46`). `verifyClient`,
  `verifyHud`, `verifyExamples` and others cover 7 targets (`matrix.paper + folia + canvas`). On a many-core machine all
  seven start together: about 14 GB heap plus metaspace, JIT and the bots, on a PC that is already shared. On the
  two-core CI runner Gradle's own worker limit hides the problem.
- Fix: a `ServerRunLimit : BuildService<...>` with `maxParallelUsages = 1` (2 where RAM allows, read from
  `-Psculk.itest.parallel`), attached with `usesService` inside `registerServerRun`. Also make `-Xmx` a property
  (`-Psculk.itest.heap`, default 1g for non-client suites; the registry and boot suites do not need 2g). Effort S.
- Also: `gradle.properties:3-4` allocate `-Xmx4g` for the daemon and `-Xmx3g` for the Kotlin daemon, about 8 GB with
  metaspace, before any test JVM. Try `kotlin.compiler.execution.strategy=in-process` with `-Xmx5g`: it removes one JVM
  (saves the separate 3 GB). Add `org.gradle.workers.max=2` as the documented low-memory profile in `CONTRIBUTING.md` and
  put it in the user-level `~/.gradle/gradle.properties`, not the repo. Effort S. Unverified.
- Unit tests are not memory-bounded: `sculk.jvm.gradle.kts:34-48` configures no `maxHeapSize` or `maxParallelForks`,
  and every library runs its tests three times (`test` on 21, `testJdk25`, and `testAdventureLatest` in
  `sculk.adventure-latest.gradle.kts:34`). That is by design for the gate, but a `-x testJdk25 -x testAdventureLatest`
  fast path for local work and dev pushes (see 1.3) saves two thirds of unit-test time.

### 1.2 Flakiness in the integration harness

1. **Reused run directory and an unmanaged world.** `ServerMatrix.kt:~249` reuses `build/servers/<task>`. It deletes
   `results.properties`, and for client suites the player data and overworld entities (`:255-258`), but never the world
   itself, and the written `server.properties` (`:261`) sets no `difficulty`, `spawn-monsters`, `spawn-animals` or
   `spawn-npcs`. Only `ScenesCheckPlugin.kt:65` sets `Difficulty.PEACEFUL`; no suite sets `doMobSpawning`,
   `doDaylightCycle` or `doWeatherCycle` (grep). So hostile mobs, including slimes, spawn near bots in any client suite
   on a flat world at night. Fix in the one place, `registerServerRun`: write `difficulty=peaceful`,
   `spawn-monsters=false`, `spawn-animals=false`, `spawn-npcs=false`, `allow-nether=false`, `level-seed=0`, a small
   `view-distance`/`simulation-distance`, and delete `world*` (and `*/entities`) on every start; a flat world regenerates
   in seconds. Add `gamerule`s in the shared harness plugin base (3.2). Effort S.
2. **Watchdog kills on a loaded runner.** Nothing sets `max-tick-time=-1` (vanilla) or Paper's `watchdog` settings, so a
   slow 2-core CI box running a server and a bot can trip the 60 s tick watchdog and report a crash, not a failure.
   Effort S, unverified.
3. **Listens on all interfaces in offline mode.** `server.properties` has `online-mode=false` and no `server-ip`
   (`ServerMatrix.kt:261`), unlike the Velocity run (`integration-tests/velocity/build.gradle.kts:123`, which sets
   `server-ip=127.0.0.1`). On a developer PC, an offline-mode server with a test plugin is reachable from the LAN and
   triggers firewall prompts on Windows. Add `server-ip=127.0.0.1`. Effort S.
4. **Hand-picked, non-overlapping port ranges.** Each suite hardcodes `port = 25xxx + index`
   (about 25 call sites, e.g. `boot/build.gradle.kts:22`, `client/build.gradle.kts:18`). Ranges are ten wide and
   consecutive (boot 25601, threading 25611, commands 25621), so a suite that grows past ten targets silently collides
   with its neighbour, and a stray local server on any port fails the run. Allocate in `registerServerRun` from a
   registry (`PortAllocator` build service keyed by task name) or probe a free port in `doFirst` and pass it as a system
   property to the plugin and the bot. Effort S to M.
5. **Fixed sleeps and polling loops.** 35 `Thread.sleep` calls across `integration-tests` (menus `1_000` x4,
   `MenusCheckPlugin.kt:158,183,373,465`; scenes `1_500`, `ScenesCheckPlugin.kt:255`; effects `500`; packets `2_000`,
   `PacketsCheckPlugin.kt:481`; recipes `RecipesCheckPlugin.kt:187`; and 250 ms retry loops such as
   `RegistryCheckPlugin.kt:385`) and 69 tick delays. A fixed sleep is either too long (cost) or too short on a loaded
   runner (flake). Replace with one `awaitTrue(timeout) { condition }` in the shared harness that polls the bot or the
   server. `BotDriver.await` already has the right shape; the plugins should use the same pattern. Effort M.
6. **`results.properties` written as `key=value` text without escaping.** Every plugin builds
   `"$key=$value"` (`SculkBootPlugin.kt:36`, `ChatCheckPlugin.kt:80`, and 24 more). A failure detail containing a newline
   or backslash (stack traces are added in `CommandsPlugin.kt:205-210`) splits a line or is unescaped by
   `Properties.load`, so the verifier may read a different value than was written, or drop the `FAIL` and miss it.
   Write with `Properties.store` (as `leaks` already does) or JSON. Effort S once centralised (3.2).
7. **Results are written once, at the end.** Most plugins write only after all scenarios; a crash or timeout mid-suite
   loses every earlier verdict, and the verifier reports "no results were written". `CommandsPlugin` and `DoctorPlugin`
   already write after each scenario (`@Synchronized write()`); make that the default. Effort S once centralised.
8. **`registerResultsVerification` only checks listed keys** (`ServerMatrix.kt:323`). A plugin that silently stops
   registering a scenario still passes unless it is in `required`, and `required` is hand-maintained per suite. Have the
   plugin write its planned scenario names first (a `planned=` line) and fail on any planned but unreported key.
   Effort S once centralised.
9. **CI failure artifacts miss the useful files.** `ci.yml` uploads `build/servers/*/logs/` only. The bot's own log is
   `File("bot-$name.log")` in the server working directory (`BotDriver.kt:39`), so `bot-*.log`, `crash-reports/` and
   `plugins/*/results.properties` are not uploaded, which is exactly what is needed to diagnose a failed client run.
   Effort S.
10. **No retry, no per-suite timeout beyond 10 minutes** (`ServerMatrix.kt:244`). A hung scenario waits ten minutes
    of runner time. Fail faster: a plugin-side watchdog scenario timeout already exists (60 s in
    `ThreadingPlugin.kt:80`); add an overall plugin deadline that writes results and shuts down at, say, 4 minutes, and
    cut the Gradle timeout to match. Effort S.

### 1.3 CI cost (private repo, 2,000 minutes a month)

Facts from `.github/workflows/ci.yml`: the `build` job is 30 to 40 minutes on a two-core runner (comment at `:51`) and
runs on every push to `main` or `dev` and every PR. It runs `./gradlew build`, then `publishToMavenLocal`,
`verifyCentralBundle cyclonedxBom`, osv-scanner, `verifyConsumers`, `verifyGeneratedProjects`, and both plugin
functional-test suites (`:75-92`).

- **Dev pushes are not "Build only".** The memory note says dev push = Build job, but that one job contains the whole
  tooling proof: three Gradle consumer builds, generated-project builds with their own wrappers, and Gradle plus three
  Maven versions' functional tests. Split it: `build` (compile, ktlint, tests, ABI, architecture, bytecode) on every
  push; `tooling` (publish, bundle, consumers, generated projects, functional tests, osv) on PRs and when
  `sculk-bom/**`, `sculk-catalog/**`, `sculk-paper-all/**`, `sculk-tooling-core/**`, `sculk-gradle-plugin/**`,
  `sculk-maven-plugin/**`, `tooling/**`, `build-logic/**`, `gradle/**` change (use `paths:` in a second workflow or
  `dorny/paths-filter`). Effort S to M.
- **Every PR runs everything.** `servers` (23 matrix jobs, about 75 minutes per the comment at `:136`), `databases` and
  `hardening` run on all pull requests, including docs-only and renovate PRs (`ci.yml:112,145`). There is no
  `paths-ignore`. `renovate.json` has `baseBranchPatterns: ["dev"]`, so each dependency PR costs roughly 150 runner
  minutes. Recent history shows six renovate merges in a row (#118 to #123): about 900 minutes, nearly half a month.
  Fixes, in order of value: (a) `paths-ignore: ['**.md', 'docs/**']` on the heavy jobs; (b) group renovate updates by
  weekly schedule (`"schedule": ["before 6am on monday"]` and `"groupName"` for runtime libs, test libs, build plugins)
  so one PR carries them; (c) for renovate PRs run `build` plus only the suites whose modules changed; (d) cache the
  server jars (`build/server-jars`, run-task's cache) explicitly, since 23 jobs each download Paper, Folia and Canvas.
- **The canary fires on every pin change.** `canary.yml` triggers on push to `dev` when `gradle/libs.versions.toml`
  changes, which every merged renovate PR does, and then runs boot, threading and Velocity on the newest builds across
  all anchors in `newest-servers`. The comment says this is a stand-in for the schedule GitHub cannot run on a
  non-default branch; the cheaper stand-in is `workflow_dispatch` plus a weekly `schedule` that exists once the file
  reaches the default branch. Narrow the path filter to `gradle/servers.json` only. Effort S.
- **Docs are not built on PRs.** `docs.yml` runs on `main` only; a broken MDX page or nav entry merged to `dev` is found
  after the merge to `main`. A `bun run build` job (about two minutes, no Gradle) on `docs/**` changes catches it.
  Effort S.
- **Two JDKs of unit tests on the gate.** See 1.1: `testJdk25` and `testAdventureLatest` could run only on PRs or
  nightly, with dev pushes running `test` on 21 only. Effort S, a policy choice.
- **`dokkaGeneratePublicationHtml` is the javadoc jar** (`sculk.publish-kotlin.gradle.kts:55`). If `build` or
  `assemble` wires it (the vanniktech plugin attaches it to publications; whether `build` runs it was not verified), 90
  Dokka runs are the largest memory and time cost. Keep them in publish and the rehearsal, not in `build`.
- `release-rehearsal.yml` (two full assembles, 40 to 50 minutes) is correctly on demand. Keep it that way.
- Minor: `discord.yml` (DaisyTracker) runs on every push to `main`, `master` and `dev`; trivial cost, but it means
  `dev` pushes always spawn one more run. Fine to keep.

### 1.4 Convention plugin duplication and hygiene

- `sculk.test-plugin.gradle.kts` and `sculk.test-proxy-plugin.gradle.kts` duplicate the `processResources`, `jar`
  classifier, `shadowJar` relocation and `verifyBytecodeLevel` blocks (lines 12-33 versus 10-30). Extract
  `sculk.test-plugin-base`. `sculk.example` and `sculk.proxy-example` are the same two files with a different parent.
  Effort S.
- 23 suite `build.gradle.kts` files repeat: dependencies (`compileOnly(libs.paper.api.floor)`, `bot-driver`),
  `(matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server -> ... port = N + index }`, and a
  `registerResultsVerification` with a path and a key list. Replace with a `sculk.server-suite` convention plugin and an
  extension: `serverSuite { targets = ALL; client = true; resultsPlugin = "SculkClient"; required = [...]; modules = [...] }`.
  Port allocation, the build-service limit and the log artifacts then live in one place. Effort M.
- The repository URL `https://github.com/SculkStudios/sculk-library` is a string literal in at least
  `sculk.publish-base.gradle.kts` (4 times), `sculk.publish-kotlin.gradle.kts:41`, `sculk.release.gradle.kts`,
  `UpstreamBuilds.kt`, `sculk-gradle-plugin/build.gradle.kts:41`, and 15 docs pages; `docs.sculk.studio` is another
  literal in three build files. One constant (`ProjectLinks`) in `build-logic` for the build files, and a docs
  `site.ts` constant for the pages. The remote and the checkout are named differently (`sculk-library` versus
  `sculk-studio`); decide which is canonical before the repo goes public. Effort S.
- `ServerMatrix.of` (`ServerMatrix.kt:131`) stores the matrix in the root project's `extraProperties` from any
  subproject, and `whenAllProjectsEvaluated` plus `rootProject.subprojects.filter` (consumers build, api-reference)
  read other projects. Both are fine for the configuration cache, but they make Isolated Projects impossible for this
  repo's own build. Not a problem today; note it so nobody enables Isolated Projects for the repo expecting a win.
  `-Psculk.servers=latest` also reaches the network at configuration time (`:137`), including from
  `sculk-gradle-plugin/build.gradle.kts` `generateDefaults`, so a canary run bakes unpinned builds into the plugin's
  defaults. Keep `generateDefaults` on the pinned matrix. Effort S.
- The repo's own build never enables the configuration cache (no `org.gradle.configuration-cache` anywhere in
  `gradle.properties` or CI); only the generated projects' `gradle.properties` and the plugin's TestKit builds do. With
  about 130 projects the configuration phase alone is large. Try `org.gradle.configuration-cache=true` locally; the
  custom tasks mostly use providers (`registerVerifiedDownload` and `registerResultsVerification` capture only
  providers and the logger), so the likely blockers are `whenAllProjectsEvaluated` and anything touching `project` in a
  `doLast`. Unverified; effort S to try, M to fix what it reports.
- ktlint is applied to `sculk.library` and the examples, but not to `build-logic`, `tooling/*`, the Gradle and Maven
  plugin sources (the plugins do apply `sculk.library`, so they are covered), `integration-tests/*` (10,000+ lines of
  Kotlin) or `build-logic` itself. Apply it to `integration-tests` and `build-logic` for consistency. Effort S.
- Dependency catalog hygiene is good: all 75 libraries and 53 versions are referenced (checked by script).

### 1.5 CLAUDE.md rule violations in build and tooling code

None found. No `!!` in `build-logic`, `tooling`, `sculk-tooling-core`, the two plugins, `integration-tests`, `examples`
or `benchmarks` (grep). `runBlocking` appears only in `integration-tests/valkey` tests, which the rule (runtime code)
does not cover. No `GlobalScope`, no `kotlin-reflect` (the one `kotlin.reflect.KClass` import in
`tooling/lincheck-support` is the standard-library type). One spot to watch: comments in the build files often narrate
(`ServerMatrix.kt:254-260`, `ci.yml` header comments are long); the rule allows one to three lines for an invariant or
upstream bug, and several are four to six lines. Low priority.

---

## 2. Tooling DX against the best

Compared from the code and ADR-0049 to 0051, 0060 and what the competitors document; I did not run live comparisons.

### 2.1 Gradle plugin (`sculk-gradle-plugin`)

What is already good: one `sculk { }` block; typed `flavour`, `packaging`, `modules`; BOM-aligned versions; library
loader or shading with relocations; pack build, typed assets, the compatibility report, Migrate, publishing, Doctor and
a generator, all proved with TestKit on two Gradle versions, the configuration cache and Isolated Projects. That
already beats plugin-yml plus run-paper plus shadow assembled by hand.

Gaps that would make it clearly nicer:

1. **No permissions, no commands and no `provides` in the metadata.** `PluginMetadata` (`PluginModel.kt:62-77`) has no
   permission model, and `grep -i permission` finds nothing in the plugin or tooling core outside the migrate table.
   plugin-yml's best feature is `permissions { register("x.admin") { default = OP; children = ... } }`. Sculk has
   runtime permission descriptors (`sculk-permissions`, ADR-0027) that register with Bukkit when the plugin starts, so
   LuckPerms' web editor and `/lp` autocomplete cannot see a Sculk plugin's permissions until it has run. A
   `sculk { permissions { ... } }` block, or better a task that extracts descriptors from the compiled classes (same ASM
   approach as the compatibility index), would make the Sculk model the single source. Also missing: `prefix`,
   `load: STARTUP/POSTWORLD`, `contributors`, `provides`, `loadBefore`/`softDepend` by name (only `pluginDependency`),
   and Paper's `has-open-classloader`. Effort M.
2. **`runServer` is run-paper with a different version, nothing more.** `SculkPlugin.configureRunTasks`
   (`:~340-357`) only sets Paper, Folia and Velocity builds. Missing versus run-paper: `downloadPlugins { modrinth(...);
   hangar(...); url(...) }` for LuckPerms, PlaceholderAPI, ViaVersion; Sculk-specific conveniences such as
   `sculk { run { plugins("luckperms") } }` using the pins in `servers.json` (the project already verifies them by
   SHA-256 for CI); a `--folia`/`--canvas`/`--version=` command-line switch; `-Dsculk.development=true` by default (the
   docs ask users to add it by hand, `first-plugin.mdx:~137`); and an auto-accepted EULA. Effort M.
3. **Run tasks and plugins are applied to every project regardless of flavour** (`apply`, `:~50`): a Paper plugin gets
   `runVelocity`, and a Velocity plugin gets `runServer` and `runFolia`. Register only the tasks that match
   `flavour`, lazily. Effort S.
4. **`afterEvaluate` (`SculkPlugin.kt:129`)** reads `shading(sculk).get()` after evaluation to decide excludes. It is
   the one non-lazy spot in a plugin that otherwise is lazy, it breaks if a build sets `sculk` late, and it is the
   place Isolated Projects or `--configuration-on-demand` would first bite. Use `shadeClasspath.withDependencies` or a
   dependency-substitution rule driven by the provider. Effort S.
5. **Defaults mismatch:** `PluginDependencySpec.load` defaults to `BEFORE` (`SculkExtension.kt`) but `PluginDependency`
   data class defaults to `OMIT` (`PluginModel.kt:44`). The DSL value wins, so users see no problem, but a second
   caller (the Maven plugin builds `PluginDependency` itself) can get a different default. Pick one. Effort S.
6. **paperweight-userdev is not needed for API-only plugins and Sculk is right to avoid it**, but a plugin author who
   later needs NMS should be able to apply it beside `studio.sculk`. Document that combination (and that Sculk's
   `libraries` loader and the reobf jar do not conflict), or ship a tested recipe. Effort S (docs plus one functional
   test).
7. **Publishing is on par with minotaur and hangar-publish-plugin** (changelog file, channel, game versions, dry run,
   token variable). To lead: default `gameVersions` and Hangar `platformVersions` from `apiVersion` and the pack's
   max format, take the changelog from `CHANGELOG.md` for the current version, and print the final request on
   `--dry-run`. Check that the first two exist before building them. Effort S to M.
8. **Gradle Plugin Portal URLs point at the wrong place.** `website = https://docs.sculk.studio/...` and
   `vcsUrl = .../sculk-library` (`build.gradle.kts:40-41`) must match the final repo and docs domain. Same constant
   problem as 1.4.
9. **First-run experience:** every guide still needs `publishToMavenLocal` (`new-project.mdx`, `installation.mdx`). That
   is a release dependency, not a bug, but make `sculkInit`'s error say exactly this when Sculk is not found, instead of
   a Gradle resolution failure. Unverified whether it already does. Effort S.

### 2.2 Maven plugin (`sculk-maven-plugin`)

Works (three Maven versions proved), but it is a smaller product than the Gradle one:

1. **No archetype.** `new-project.mdx` is Gradle only and `REBUILD.md` says a Maven template is "still open". An
   archetype (`studio.sculk:sculk-archetype`, generated from the same templates in `sculk-tooling-core`) is what Maven
   users expect from `mvn archetype:generate`. Effort M.
2. **Shading is "paste this XML".** `sculk:relocations` is "not bound" and prints a `maven-shade-plugin` block to copy
   (`maven-plugin.mdx` Goals table). The Gradle plugin configures Shadow itself. Either bind a goal that configures
   shade via its `Mojo` API, or ship a parent POM (`sculk-plugin-parent`) with the shade, enforcer and Java release
   already set. Effort M.
3. **No run goal.** Gradle has `runServer`; Maven has nothing. A `sculk:run` that downloads a pinned Paper from Fill and
   starts it with the built jar is the Maven equivalent users compare against run-paper's Gradle task. Effort M.
4. **No pack, compatibility, migrate or publish goals** (Gradle has all four). `sculk:compatibility` and `sculk:migrate`
   are cheap since the logic is in `sculk-tooling-core`. Effort S each.
5. **Same missing permissions model** as 2.1.1.
6. KSP is documented as unavailable (ADR-0010) and no annotation processing path exists; fine for 6.0, but say so on
   the plugin page.

### 2.3 Other tooling notes

- `sculk-tooling-core` is published but `@SculkInternal` except five enums, and has no API reference (MODULES.md:171).
  Fine; just ensure the Gradle plugin's own public types (`SculkExtension` and specs) do appear in Dokka, because that
  is what authors read.
- `tooling/compatibility`'s `scanPaperApi` runs in the canary on every pin change (see 1.3); it is the only place that
  downloads Paper API jars outside the build cache. Keep the output cached with the server-jar cache.

---

## 3. Documentation

### 3.1 Stale and contradictory statements (fix first)

| Where | Says | Reality |
| --- | --- | --- |
| `README.md:49` | "M6 and M7: in progress ... project generator and Doctor next" | `REBUILD.md` M6 row: generator done (ADR-0060), build-time and runtime Doctor done (ADR-0049, ADR-0052). |
| `README.md:48` | M5 includes "holograms" | There is no holograms module; MIGRATION table says holograms became scene nodes (`sculk-scenes`). |
| `README.md` (whole) | Platform versions only | No link to the docs site, no quick start, no module list; the CI badge and branch links use `sculk-library`. |
| `MODULES.md:171,172,174` | `sculk-tooling-core`, `sculk-gradle-plugin`, `sculk-maven-plugin` "in progress" | The same rows list everything built; `REBUILD.md` calls the Maven plugin "done". Rendered live by `ModuleRoadmap`, so the public roadmap shows them as incomplete. |
| `MODULES.md:36,162,173` | `sculk-velocity-runtime`, `sculk-internals-*`, `sculk-codegen-*` "planned" | `REBUILD.md` says nothing is deferred and a planned module missing is a release blocker (and ADR-0010 says KSP is Gradle-first). Either build them, or reword the blocker, or mark them as "post-6.0" in `REBUILD.md` and `MODULES.md` together. The current text cannot be true. |
| `docs/src/content/docs/reference/roadmap.mdx:30-35` | "M6 is in progress: ... the Maven plugin, the project generator and the runtime Doctor are not [built]" | All three are done. This is a published page. |
| `docs/src/content/docs/reference/contributing.mdx:52-54` | Compiled-snippet pipeline "is planned for milestone M6" | M6 is marked mostly done and the pipeline does not exist (see 3.4). |
| `DOCS_ARCHITECTURE.md:11-14` and throughout | "Astro Starlight (0.42.x)", ADR-0016 | ADR-0031 dropped Starlight and built a custom site. The manifest, snippet and versions pipelines described are not what exists (`docs/src/lib/nav.ts` is a hand-written sidebar). Rewrite to match, or mark it superseded. |
| `REBUILD.md` decisions table, "Documentation" row | "Custom portal, framework chosen after the spike"; "Navigation and badges are generated from a manifest; a hand-maintained sidebar is a defect" | The framework is chosen (Astro) and `nav.ts:20` is explicitly "the sidebar, in reading order. Every published page must appear here exactly once", i.e. hand maintained. Either build the manifest or change the principle. |
| `docs/README.md` | Starlight starter boilerplate, "Delete this file" | Replace with how to build, add a page and where `nav.ts` and `ModuleRoadmap` read from. |
| `docs/src/content/docs/guides/doctor.mdx:177` and `first-plugin.mdx:142`, `THREADING.md:173` | Development thread checker "planned" / "not built yet" | `REBUILD.md` M7 and `MODULES.md:24` still list it for M7. Consistent, but it is a release-blocker-adjacent promise (`developmentMode`); say in one place whether it ships in 6.0. |
| `MIGRATION_5_TO_6.md:6` | "Status: skeleton" | `REBUILD.md` release blocker: "the migration guide is incomplete". The `sculkMigrate` table exists; finish the guide or the blocker stays red. The docs migrate pages link to this file from `overview.mdx:71`. |
| `docs/src/content/docs/reference/compatibility.mdx` | A hand-copied summary of `COMPATIBILITY.md` | `checkServerMatrix` validates `COMPATIBILITY.md` only; the page can drift silently. Generate the page tables from `servers.json` (as `ModuleRoadmap` does from `MODULES.md`) or have the check include the `.mdx`. |

### 3.2 ADR index

- **ADR-0058 is missing** from the directory and the index (jump from 0057 to 0059). Either add a short "withdrawn"
  record or renumber and say so; a gap in an append-only log looks like a deleted decision.
- **29 ADRs (0032 to 0060) are `Proposed`** though the work is done and tested (REBUILD and README say so). The README's
  own meaning: "Proposed: written, not yet reviewed". Mark them `Accepted` once reviewed, or add a `Proposed (built)`
  state. It matters because `LICENSING`, `COMPATIBILITY` and the docs cite them as decisions.
- **Overlapping resource-pack ADRs** with no cross-links in the index: 0013 (Accepted, "architecture"), 0025 ("own model,
  shaped after creative", Accepted), 0043 (Proposed, stacks and delivery) and 0059 (neutral model). 0059's neutral model
  and 0043's "creative still has no release" restate and partly amend 0013 and 0025; add `Amended by` headers like the
  ones 0046 and 0047 already use. Likewise 0012 (superseded) is cited by 0039 for the packet decision.
- The index title for 0020 says "Two branches" and README (top level) says Sculk 5 on `main`; consistent, but
  `ADR-0018 Superseded by ADR-0020` covers the same ground twice. Fine, no change.

### 3.3 Structure and navigation: zero to working plugin

- `nav.ts` "Setup" order: Installation, Create a project, Gradle plugin, Maven plugin, Doctor, Publishing, Updates,
  Your first plugin, Folia, Canvas, Velocity. A newcomer hits publishing and update checks before writing a line. Split
  into **Start** (Why, Installation, Create a project, First plugin, Examples) and **Build tools** (Gradle plugin, Maven
  plugin, Doctor), **Platforms** (Folia, Canvas, Velocity) and **Release** (Publishing, Updates). Effort S.
- The home page links Install, Why and Examples but no "first plugin in five minutes". A single page that goes from
  `sculkInit` to a running server with `/hello` and a test would remove two clicks. `new-project.mdx` and
  `first-plugin.mdx` already hold the parts. Effort S.
- **Missing pages**, in value order:
  1. **Security model for plugin authors.** `SECURITY.md` is a good threat model, but nothing on the site (grep: only the
     contributing page mentions security). A guide "Writing safe plugins with Sculk": values versus templates, click
     actions, permissions, network trust, SQL, path handling, with links to the guides. Effort M.
  2. A **Folia guide** exists (`start/folia.mdx`) but sits in Setup; promote to a concept page next to Execution so
     people migrating find it.
  3. **Testing your plugin with `sculk-testkit`** exists as `concepts/testing.mdx` (235 lines); link it from the first
     plugin page and every example.
  4. **Troubleshooting / FAQ** (Doctor codes SD001 to SD008, SD101 to SD109 with fixes) as a reference table. The
     Doctor page may already hold them; make a lookup page keyed by code.
  5. **Upgrade and versioning policy for authors** (API stability markers) exists as `reference/api-stability.mdx`;
     fine.
  6. No page for **`sculk-velocity-runtime`**, as the module is not built (3.1).
- The Dokka API reference is generated and synced at deploy (`docs.yml`, `sculk.api-reference.gradle.kts`) but cannot be
  previewed in PRs; the guides link to it. Verify the links resolve after deploy (a link check step in `docs.yml`).
- `docs/PRODUCT.md` and `docs/DESIGN.md` are internal design notes at the docs root; keep them out of the public tree or
  say so in `docs/README.md`.

### 3.4 Snippets and examples in guides

- **Imports in all guides and examples resolve.** I extracted all 244 distinct `import studio.sculk.*` lines from
  `docs/`, `examples/` and `README.md` and checked them against the committed `.api` dumps: all but two are real classes or
  top-level functions. The two are `import studio.sculk.data.field` (a real extension used in `databases.mdx:159`; the
  dump lists `Field` and `like(Field,...)`, so it likely exists as a top-level `field`, not verified) and a trailing
  `import studio.sculk.registry.` fragment. Spot-checked signatures in `first-plugin.mdx`: `Sculk.attach(Plugin, Boolean,
  List)`, `SculkScope.repeating(periodTicks, context, initialDelayTicks, action)` and `ExecutionContext.Async` all
  match. Imports existing is not the same as the code compiling.
- **Nothing compiles the guide code.** `grep -c '```kotlin'` finds about 250 Kotlin fences across guides, none generated
  from compiled sources. `DOCS_ARCHITECTURE.md` describes a `snippet=path#region` remark plugin that is not in
  `docs/` (no such file under `docs/src/lib` or the Astro config). `REBUILD.md` release blockers say "an example or
  documentation snippet fails to compile" and M6's gate says "docs and snippets build in CI". Neither holds today.
  Options: (a) the planned region import from `examples/*` for the main flows, plus (b) a Gradle `verifyDocSnippets`
  task that extracts every fenced `kotlin` block marked `compile` into a scratch source set and compiles it against the
  module list (S per block to mark, M to build the task). The home page sample (`index.astro:12-22`) is also a literal
  string, outside any check.
- The migrate pages (`migrate/*.mdx`) show code against other libraries and Sculk side by side; they are the least
  likely to be correct and should be the first batch under the snippet check.

---

## 4. Examples

Five examples: `economy`, `hud`, `shop`, `staff` (Paper), `network` (Velocity). 1,515 lines in total, each with tests, and
all five run in the real-server suite with a real client. That is a strong base: thread ownership, placeholders as
values, testkit usage and Folia fallbacks are all demonstrated (`examples.mdx`).

Gaps:

1. **No example uses `studio.sculk`.** Every example applies `sculk.example` (an internal convention plugin) and ships a
   hand-written `plugin.yml` or `velocity-plugin.json` (`examples/*/src/main/resources`). The product's headline tool is
   never demonstrated, and a hand-written `plugin.yml` can drift from the code. Convert at least one Paper example and
   the Velocity one to `plugins { id("studio.sculk") }` with a `sculk { }` block (the repo can apply the plugin from the
   included build as `consumers` does) and delete the YAML. This also doubles as the "generated project builds" proof
   for the author flow. Effort M.
2. **Modules with no example** (no usage under `examples/`): `sculk-data` and the four drivers, `sculk-cache`, caffeine
   and valkey, `sculk-network` and its Paper side, `sculk-web`, `sculk-discord`, `sculk-npcs`, `sculk-scenes`,
   `sculk-effects`, `sculk-world`, `sculk-entity`, `sculk-resourcepack*`, `sculk-packets-*`, `sculk-recipes`,
   `sculk-loot`, `sculk-advancements`, `sculk-registry`, `sculk-chat`, `sculk-connection` (the Velocity example uses a
   login gate), `sculk-doctor`, `sculk-updates` and every integration (`luckperms`, `vault`, `placeholderapi`, ...).
   Priorities by what plugin authors most need: (1) a **data** example, a small homes or stats plugin with SQLite
   repositories, a migration, a cache and a testkit `FakeData` test, which is the most-asked-for module and the one the
   economy example fakes with a ledger file; (2) **discord** (webhook post and a Components V2 interaction); (3) a
   **showcase** (scenes, NPCs, effects) on a lobby; (4) **resource pack** with a glyph and an asset class from
   `generateSculkAssets`; (5) an **integrations** example behind capability checks (LuckPerms, Vault, PAPI). Each can be
   small, since the integration suites already run the APIs. Effort M each, S to extend an existing one.
3. **No Folia-specific or Canvas-specific example.** The guides cover them; one example that deliberately does a
   cross-region teleport (staff already does) is the right place to point from the Folia page. Mention it in the guide.
4. The `examples` integration suite (`integration-tests/examples`) lists four Paper examples by hand and the required keys
   by hand (`build.gradle.kts:14-40`). New examples need three edits (settings, suite, nav); generate the list from the
   `examples/*` projects. Effort S.

---

## 5. Smaller items worth batching

- `ci.yml` secrets job fetches the whole history each run; cheap, keep.
- `docs.yml` deploys only from `main`, while `README`/docs say 6 lives on `dev`: the docs site stays on 5.x content
  until 6.0 ships unless `main` is updated, or there is a staging deploy from `dev`. Decide whether `dev` deploys a
  preview (Cloudflare Workers preview or a `dev.` subdomain). Effort S.
- `integration-tests/*/src/main/resources/plugin.yml` are hand-written (3 seen) with the version expanded by
  `processResources` in `sculk.test-plugin.gradle.kts:14-16`; the generated-metadata task could produce them too.
  Low value.
- `ServerMatrixTasks.kt` `UpdateServerMatrix` rewrites `libs.versions.toml` with regexes for `canvas` and `velocity`
  only (`:~112`); the pinned Paper API snapshot version in `servers.json` for 1.21.x is a dated snapshot string
  (`1.21.4-R0.1-20250925.065901-231`), so reproducibility depends on Paper's repo keeping old snapshots. Mention in
  `COMPATIBILITY.md` what the fallback is if it disappears (a cached jar in the Gradle cache is not enough on a new
  runner).
- `renovate.json` has `dependencyDashboardApproval: true` but six PRs merged in sequence; check whether approvals are
  being clicked in bulk. Related to CI cost (1.3).

## 6. What I could not verify

- No Gradle run: configuration-cache behaviour, whether `build` triggers Dokka, actual memory use and the effect of
  `maxParallelUsages` are untested.
- No site build: `docs/node_modules` is absent, so nav, links, `ModuleRoadmap` rendering and MDX validity were not
  executed.
- Competitor feature lists (plugin-yml, run-paper, minotaur, hangar-publish-plugin, paperweight-userdev) are from
  documentation knowledge, not checked live in this session.
- Whether `sculkInit` produces a good error when Sculk is unpublished, whether publish defaults `gameVersions` from
  `apiVersion`, and whether a top-level `field` exists in `sculk-data` were not confirmed.
