# R6: newcomer walkthrough of Sculk 6

Read-only audit at `dev` 08e5ed98 (2026-12-08). Two imagined newcomers followed only what the repository
holds: the README, `docs/src/content/docs/**` in the order of `docs/src/lib/nav.ts`, the generator
(`sculk-gradle-plugin/.../SculkInit.kt`, `sculk-tooling-core/.../init/ProjectGenerator.kt` and its templates),
the Gradle and Maven plugin pages, and `examples/`. Nothing was built or run; snippets were checked by reading
them against the `<module>/api/*.api` dumps and, where a dump hides an inline function, the Kotlin source.

- **Ana**: an experienced Paper developer. Writes Java, knows Kotlin a little.
- **Ben**: a beginner. Has built one Bukkit plugin from a tutorial, has never used Gradle on its own.

Line numbers are for the tree at 08e5ed98. "Fix" blocks are the replacement text or the exact change.

## Verdict

The reference documentation is better than most plugin libraries: no filler vocabulary (a search for
seamless, powerful, robust, leverage, elevate, unlock, effortless and similar found nothing), no emoji, honest
"not published yet" and "experimental" markers, and the snippets I checked against the API dumps for commands,
menus, config, data, HUD, testing and Folia match them. The problems are not wrong prose. They are:

1. **There is no path.** Each guide is a reference page with its own invented globals (`balances`, `listings`,
   `accounts`, `homes`). Nothing takes a newcomer from `sculkInit` to a plugin that has a command, a menu, a
   config, a scoreboard and saved data. "Your first plugin" ends with a logger line.
2. **The first ten minutes cost the most.** Sculk is unpublished, so the newcomer clones a 90-module repository,
   needs JDK 21 and 25, builds everything into `~/.m2`, and needs a global Gradle 9.7 just to run the generator.
3. **Java is silently out of scope.** Ana cannot tell from any page whether she may use Sculk from Java. The
   answer in `REBUILD.md:16` is "No Java-parity distortion", and the API (suspend-only entry points, value-class
   name mangling, `KSerializer` parameters) bears it out, but no user-facing page says so.
4. **The README is a status report, not a landing page.** Its hook is good, but it has no 10-second example,
   a milestone table that is internal project management, a wrong docs domain, and a Quick start whose code
   contradicts the generator it just ran.

## Journey, step by step

### 1. Finding Sculk

- Ana lands on the GitHub README. The tagline (`README.md:3`) is clear. The first screenful then says nothing
  works yet (`README.md:8-9`) and points at `docs.daisy.cat` (`README.md:11`). The docs site declares itself
  `https://docs.sculk.studio` (`docs/astro.config.mjs:10`) and the generator's README template links
  `https://docs.sculk.studio` (`templates/README.md.tmpl:3`). Two domains for one site.
- The three badges that matter to a visitor are absent: published version, supported platforms, docs. The CI
  badge (`README.md:5`) points at a private repository (memory note: private since 2026-12-07), so a visitor sees
  a broken image.
- The docs home (`docs/src/pages/index.astro:43-53`) has a real hook and a real sample, which the README lacks.
  Its primary button goes to `/start/installation/` (`index.astro:46`), the manual route, not the generator.
- Jargon met before any code: "ownership", "execution context", "capability", "Brigadier", "MiniMessage",
  "Canvas" (never defined on the README or `why-sculk.mdx`; first explained as "a Folia fork" in
  `start/canvas.mdx`), and version labels such as "26.1.2" with no note that Minecraft moved to year-based
  versions.

### 2. Installing

- `installation.mdx:8-14` is honest about the unpublished state. The consequence is `installation.mdx:27-49`:
  clone, switch to `dev`, `./gradlew publishToMavenLocal` for every module. No time estimate, no disk or JDK
  warning at this step (JDK 25 and 21 appear only in the requirements table, `installation.mdx:22`).
- The page then offers six routes (catalog, BOM, `sculk-paper-all`, Maven, shading, library loader) before the
  reader has built anything. A beginner has to choose between them with no recommendation. The generated
  project uses none of them: it uses the `studio.sculk` Gradle plugin, which the page mentions only in an Aside
  at `installation.mdx:210-215`.
- The sidebar order (`nav.ts:28-37`) is Install, Create a project, Your first plugin. A newcomer who follows it
  installs by hand, then is told a generator does it all. The order should be reversed.
- The same "not published, use mavenLocal" caution is repeated in six places (README, installation, new-project,
  gradle-plugin, maven-plugin, velocity). It will rot six times.

### 3. Generating a project

- Needs a global Gradle 9.7+ (`new-project.mdx:8-11`). No page says how to get one (SDKMAN, Scoop, Homebrew,
  or "download the zip"). Ben has only ever used the IDE's wizard. The generator itself writes the wrapper, so
  the only need for a global Gradle is this one command.
- `settings.gradle.kts` hand-written first, then `gradle sculkInit` replaces it (`new-project.mdx:21-42`).
  Workable, but it looks like magic and is not mentioned in the README as such.
- Output is Kotlin only. There is no `--language java`. A Java developer gets a Kotlin project and no hint that
  Kotlin is the only choice (`ProjectGenerator.kt:189-191` always writes `.kt`).
- The generated plugin (`PaperPlugin.kt.tmpl`) extends `SculkPaperPlugin`. The README (`README.md:90`) and
  `first-plugin.mdx:13` describe `Sculk.attach` on a plain `JavaPlugin` as "the primary entry point". The first
  thing a newcomer sees in generated code contradicts the first thing the README told them.
- The generated project is good: a command, a unit test that runs it with `FakeCommandSource`, CI, a README. It
  is the best teaching artefact in the repository and the docs do not build on it.

### 4. A first plugin: command, menu, config, scoreboard

- **Command.** `commands.mdx` is complete and its snippets match `CommandBuilder` in `sculk-commands.api`. What
  is missing: the one-line import that makes `sculk.commands()` resolve (`studio.sculk.command.paper.commands`,
  shown only in the generator template), and the fact that Paper commands must be registered before the tree is
  built, which is stated at `commands.mdx:191-192` but not tied to `start()` until `:195`.
- **Menu.** `menus.mdx:28-50` is correct against `MenuSpec`/`Menus`. A newcomer cannot run it: it uses
  `Material` without importing it, creates `Menus(sculk)` "once, in start()" with no scaffold, and never shows
  the obvious next step, opening the menu from the command written one page earlier.
- **Config.** `config.mdx:34-60` is correct. `loadSettings(dataFolder: Path)` returns `null` and prints to
  `System.err`, which teaches the opposite of the rule on the next paragraph that failures are values. It never
  says what to do with the null (disable the plugin?). Compare `EconomyPlugin.kt`, which does
  `.getOrThrow()` and lets `SculkPaperPlugin` disable the plugin. The page uses `dataFolder.toPath()`
  elsewhere; the example plugin uses `dataPath`.
- **Scoreboard.** The word "scoreboard" does not appear on `hud.mdx` until the title (`hud.mdx:2`); the
  sidebar is `sidebar(...)` (`hud.mdx:41`). `docs/src/content/docs/migrate/scoreboards.mdx` is titled for
  FastBoard users. A newcomer searching the sidebar for "Scoreboard" finds "Player UI > Scoreboards and HUD",
  fine, but the snippet at `hud.mdx:27-45` refers to `<economy_balance>`, `<event_left>`, `<server_online>`,
  `<player_rank>` which are never registered in the page, and `event.progress()` which does not exist. It cannot
  be pasted and run.
- **Experimental surface.** `Audience.send`/`mm` (`text.mdx:41`) are `@SculkExperimental` (a warning-level
  opt-in, `Stability.kt:12`). The docs home sample (`index.astro:14-26`) uses `send` without saying so, and the
  whole of `sculk-data` is experimental (`databases.mdx:39-42`). A newcomer meets compiler warnings in the
  flagship example.

### 5. Data storage

- `databases.mdx` is accurate and thorough. `Database.open` and `Database.repository` are `suspend`
  (`sculk-data.api:24,29,34-35`) and the snippets use `return` and `getOrThrow()` as if in a function. The page
  never says "call this from `start()`", where `suspend` is legal. Ben will paste it at class level.
- No guidance for the common small case: per-player data that needs no SQL (a YAML file through `sculk-config`,
  or PDC). A beginner who wants "remember each player's home" is sent to JDBC pooling, drivers and licences
  first (`databases.mdx:27-37`).
- The MariaDB/PostgreSQL driver instructions say "list the driver in paper-plugin.yml libraries or in your
  plugin loader" (`databases.mdx:27-28`); the Gradle plugin page has the actual mechanism (`sculkLibrary`,
  `gradle-plugin.mdx:89-95`). No cross-link.

### 6. Folia

- `folia.mdx` is clear and short. Its `plugin.yml` example (`folia.mdx:28-35`) does not match the generated
  `paper-plugin.yml`. `--platform folia` (`new-project.mdx:53`) is the easy path, and the page does not mention
  the flag.
- It says to declare support "once no part of your plugin uses the Bukkit scheduler or touches the world from a
  thread that does not own it" (`folia.mdx:24-25`). No tool checks that. The Doctor's eight rules
  (`gradle-plugin.mdx:126-135`) include no Folia-unsafe API rule. Ana will want one.
- The snippet at `folia.mdx:49-55` has no imports. `withEntity` exists twice: `studio.sculk.execution.withEntity`
  for an `EntityRef` and `studio.sculk.paper.withEntity` for a Bukkit `Entity`
  (`sculk-coroutines.api:115`, `sculk-paper.api:37`). Only `execution.mdx:49-51` shows which to import. On a
  wrong import the code compiles against the wrong receiver or not at all.
- The tip at `folia.mdx:79-83` is correct against `FakeRuntime`, but a newcomer cannot use a Bukkit `Player` in
  a unit test, so "run your tests against Folia" only applies to code written against `SculkScope` and
  `EntityRef`.

### 7. Testing

- `testing.mdx` covers the fakes well. It states that Bukkit code needs a real server (`testing.mdx:28-33`),
  and there it stops. Menus have no unit-test route: `MenuSpec` exposes only `layout` and `allowPlayerInventory`
  (`sculk-inventory.api:70-73`), so a menu's `render` cannot be exercised without a server; `Huds` "still needs a
  server for its scheduler" (`hud.mdx:247-248`). The rule in `CLAUDE.md` is that every consumer-called interface
  ships a fake; `Menus` and `Huds` are final classes with none. A newcomer asks the obvious question, "how do I
  test my menu?", and no page answers it, including with "you cannot yet".
- The dependency block (`testing.mdx:12-23`) duplicates what the generator already wrote; fine, but it hard-codes
  `junit-bom:6.1.3` where a reader of a snapshot-era page should be told it tracks `gradle/libs.versions.toml`.

### 8. Publishing

- `publishing.mdx` covers Modrinth and Hangar well and keeps tokens out of files.
- `publishing.mdx:77` shows `./gradlew publishModrinth --dry-run`. Gradle has a built-in `--dry-run` (`-m`)
  that lists tasks without running them. The task declares its own `--dry-run` option
  (`SculkPublish.kt:180`) but the functional test only uses `-Psculk.publish.dryRun=true`
  (`PublishFunctionalTest.kt:158`). Unless Gradle resolves the task option first, the documented command prints
  the task graph and uploads nothing, for the wrong reason, and the "builds the jar and writes the report" claim
  (`publishing.mdx:81-82`) is false. Needs a test or the `-P` form only.
- Missing: what to do before the first release (run `./gradlew build` so the Doctor passes, check
  `sculkCompatibility`, set `apiVersion`), a release workflow (the generated `build.yml` only builds), and
  other marketplaces (SpigotMC, BuiltByBit, Hangar-only, GitHub Releases). One sentence that the first upload
  must be watched is there (`publishing.mdx:84-87`); a checklist is not.

### 9. Java developer (Ana), across the whole journey

Searching docs, README and the migration guide for "Java" interop, `@JvmStatic`, `@JvmOverloads` or "from Java"
returns nothing. What would happen if she tried, read from the API dumps:

- `Sculk.attach(plugin, developmentMode, extensions)` is on an object without `@JvmStatic` or `@JvmOverloads`
  (`sculk-paper.api:90-96`): from Java it is `Sculk.INSTANCE.attach(this, false, List.of())`, all three arguments
  required.
- `SculkPaperPlugin.start` is `protected abstract suspend` (`sculk-paper.api:104`): a Java subclass cannot
  sensibly implement it. `Sculk.attach` is the only usable entry point.
- Durations are Kotlin value classes, so the Java names are mangled: `confirm-LRDsOJo(long)`,
  `cooldown-LRDsOJo(long)` (`sculk-commands.api:134-135`), `watch-dWUq8MI` on `ConfigFile`, `file-SxA4cEA` on
  `Sqlite`.
- Config, data and the whole `kotlinx.serialization` surface take `KSerializer` and need the Kotlin compiler
  plugin to produce one. A Java class cannot be a `@Serializable` config.
- Builders are `Function1<Builder, Unit>`, so every Java lambda ends in `return Unit.INSTANCE`.

So: Java is supported for the runtime handle and nothing else, and that is a deliberate decision (ADR-level
statement in `REBUILD.md:16`). The user-facing fix is to say it, and to say what Ana should do: write the
plugin in Kotlin (a few hundred lines of Kotlin next to existing Java is fine in one Gradle module) or use only
`Sculk.attach` plus Paper API.

## Issues

Severity: **Blocker** (a newcomer cannot proceed or is misled), **High** (large friction or misleading),
**Medium**, **Low**. File:line is where to edit.

### README and landing

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| R1 | High | `README.md:11,111,112` | Docs links go to `docs.daisy.cat`; the site and the generator use `docs.sculk.studio` (`docs/astro.config.mjs:10`, `README.md.tmpl:3`). | Pick one (the site's own config wins) and replace all four. If `docs.daisy.cat` is the real host, change `astro.config.mjs:10` and `README.md.tmpl:3` instead. |
| R2 | High | `README.md:41-55` | The M0-M7 milestone table is project management and fills a third of the page. A visitor cannot act on "M5 ... each tested on real servers". | Delete from the README. Keep it in `REBUILD.md` and `docs/.../roadmap.mdx`. Replace with one line: "Sculk 6 is in development. X of N modules are done. See the roadmap." (docs home already generates this count from `MODULES.md`, `index.astro:9-13`). |
| R3 | High | `README.md:88-109` | Quick start code contradicts the generator: README says Sculk "attaches to a plain `JavaPlugin`"; `sculkInit` writes `SculkPaperPlugin` (`PaperPlugin.kt.tmpl`). The snippet's only behaviour is a log line once a minute and it omits five imports. | Show the file the generator wrote. See the draft README below. |
| R4 | High | `README.md` (absent) | No 10-second example showing what Sculk does that Paper does not. | Add the command plus join-greeting example (draft below). The docs home already has the second half (`index.astro:14-26`). |
| R5 | Medium | `README.md:5-6` | CI badge on a private repository renders broken. No version, platform, Java, docs or Discord badge. | Remove the CI badge until public; add `Paper | Folia | Canvas | Velocity`, `Java 21 / 25`, `Docs`, `MIT`. Add a Maven Central badge the day 6.0 ships. |
| R6 | Medium | `README.md:63` | The only way in is "publish every module to your local repository", with no time, disk or JDK note. | Add: "Needs JDK 25 and JDK 21; the first run downloads them. Takes N minutes." (measure it). Better, see I1. |
| R7 | Medium | `README.md:13-27` | Bullets lead with jargon ("Threading by ownership", "Specs as data"). A bullet's first words should be what the developer gets. | Rewrite, see draft. |
| R8 | Medium | `README.md:29-39` | Platform table: "Canvas" undefined, "26.x" unexplained, six Paper versions in a cell. | Add a legend line: "Canvas is a Folia fork. Minecraft 26.x is the year-based numbering after 1.21." |
| R9 | Low | `README.md:114-120` | "Building Sculk" is for contributors and sits above the licence. | Move to `CONTRIBUTING.md` (it already exists) and link. |
| R10 | Low | `README.md:3` | "The Kotlin platform for Paper, Folia, Canvas and Velocity plugins." says what, not why. | "Write a Paper, Folia, Canvas or Velocity plugin once; Sculk runs each task on the thread that owns what it touches." (the docs home lede, `index.astro:44`, is better; reuse it). |

### Install and generate

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| I1 | Blocker | `docs/.../start/installation.mdx:8-14,27-49` | Install means building ~90 modules locally. Unavoidable while unpublished, but nothing softens it. | Publish snapshots now to a public snapshot repository (Central Portal snapshots or a GitHub Packages Maven repo) so the newcomer adds one repository line. Until then, add a prebuilt-zip option or a `./gradlew publishToMavenLocal -p ...` subset: `-p sculk-paper` and the modules a generated project uses. Document the actual time. |
| I2 | High | `start/new-project.mdx:8-11` | Needs global Gradle 9.7+; never says how to get it. | Add: "Install Gradle 9.7 or newer (`sdk install gradle`, `scoop install gradle`, `brew install gradle`, or the zip from gradle.org). You need it only for this command; the project gets its own wrapper." |
| I3 | High | `start/installation.mdx` vs `nav.ts:28-37` | Manual install is the first page of "Start"; the generator is second. | In `nav.ts` order `start/new-project`, `start/first-plugin`, `start/installation`; retitle installation "Add Sculk to an existing project". Change `index.astro:46` to `/start/new-project/`. |
| I4 | High | `start/installation.mdx:53-66` | Three equal options with no recommendation. | Add one sentence at the top: "Generated projects and the Gradle plugin need none of this. Use the catalog for an existing Gradle build, the BOM for Maven." |
| I5 | Medium | `start/new-project.mdx:42` | "It replaces the settings file with the project's own" reads as destructive. | "`sculkInit` overwrites this `settings.gradle.kts` with the generated one; it refuses to run if the directory already has a build or `src`." (matches `SculkInit.kt:122-125`). |
| I6 | High | `ProjectGenerator.kt:189-191`, `new-project.mdx:46-57` | No Java option and no statement that there is none. | State "Generated projects are Kotlin" in the lead paragraph. See J1. |
| I7 | Medium | `start/new-project.mdx:83-86` | The "three SD008 warnings on a new project" aside tells a beginner that a fresh project warns. Explaining a warning is worse than not emitting it. | Suppress the generated loader's SD008 in the generated `build.gradle.kts` (the compatibility `ignore(...)` block exists, `gradle-plugin.mdx:217-224`) and delete the aside. |
| I8 | Low | `ProjectGenerator.kt:178-182`, `README.md.tmpl:3` | Generated README links the wrong domain (see R1) and the CI file only builds. | Fix the domain; add an optional `release.yml` calling `sculkPublish`. |
| I9 | Medium | `start/gradle-plugin.mdx:3`, `new-project.mdx:3` | Meta descriptions run 330+ and 200 characters; search results cut at 160. | Shorten to one sentence each. |

### First plugin and the missing tutorial

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| F1 | Blocker | `nav.ts`, `docs/.../start/` | There is no tutorial that builds one plugin through command, menu, config, scoreboard, data. Each guide uses invented globals. | Add `start/tutorial.mdx` ("Build a warps plugin"): `/warp <name>` command, a menu listing warps, `warps.yml` through `sculk-config`, a sidebar with the player's warp count, and SQLite behind an interface at the end. Every step compiles; the finished project lives in `examples/` and is copied by `sculkInit --template`. Place it after "Your first plugin". |
| F2 | High | `start/first-plugin.mdx:8-16` | Opens with a choice between two styles before the reader has a plugin. | Start with the generated plugin (`SculkPaperPlugin`). Move "attach to your own plugin" to a section "Adding Sculk to an existing plugin", which is the migration route Ana needs. |
| F3 | High | `start/first-plugin.mdx:20-46` | "Your first plugin" only logs a line each minute. | Replace with the generated `/hello` plugin plus a join listener. The log-line sample is for `attach`. |
| F4 | Medium | `start/first-plugin.mdx:109-127` | The runtime table (`regionShift`, `services`, `messaging`, `clock`, `diagnostics()`) is reference material shown at minute five. | Cut to `scope`, `events`, `commands()`, `permissions`, `platform`. Link "all members" to the API reference. |
| F5 | Medium | `start/first-plugin.mdx:16` | "Neither needs a different `plugin.yml`" while the Gradle plugin generates the file. | "You never write `plugin.yml` by hand; the `studio.sculk` plugin writes it from the `sculk { }` block." |
| F6 | Medium | `start/first-plugin.mdx:138-141` | Development mode is described by what it will do once built ("is not built yet"). | Cut to one line and put the rest in `THREADING.md`. |
| F7 | High | `guides/menus.mdx:28-50`, `hud.mdx:27-45` | Snippets cannot run: `Material` and `PlayerJoinEvent`/`Title` unimported, undefined `event.progress()`, unregistered `<economy_balance>` and others, `click` at `menus.mdx:94`. | Make each page's first snippet a complete file (imports, a `start()` body, a registered placeholder) taken from a test or example, as `commands.mdx:28` claims for its own. A CI check that compiles fenced Kotlin is already listed as open in `README.md:50` ("compiled documentation snippets"); this is the evidence for finishing it. |
| F8 | Medium | `guides/menus.mdx:44` | `player.sendMessage("...")` with a plain `String` is the legacy overload, while `text.mdx` teaches `send`. | `player.send("You counted to <count>.", "count" to state.count)`. |
| F9 | Medium | `guides/config.mdx:52-59` | Returns null and prints to `System.err`. | Use `getOrThrow()` inside `start()` and say a thrown failure disables the plugin with the message in the log (`first-plugin.mdx:88-90`). |
| F10 | Medium | `guides/databases.mdx:46-54,79,111,187` | `return` and `getOrThrow()` outside a function; never says `open` and `repository` are `suspend`. | Wrap the first snippet in `override suspend fun start()` and add "These calls suspend, so they run in `start()` or a coroutine." |
| F11 | Medium | `guides/databases.mdx:27-37` | A small-plugin newcomer meets drivers and licences before the first line of code. | Open with "Do you need a database? One server and under ~10k players: a YAML file through `sculk-config` is enough." then the SQL material. |
| F12 | Medium | `start/examples.mdx:31`, `examples/*/build.gradle.kts` | Examples build only inside the Sculk repo (`id("sculk.example")`, `project(":sculk-paper")`, `libs.paper.api.floor`). A newcomer cannot copy one out. | Make `sculkInit --template economy|hud|shop|staff|network` write the example as a standalone project, or publish each as a template repository. |
| F13 | Low | `start/examples.mdx:6-10` | Says the examples "run on every server in the integration matrix" (a claim about CI) before saying what a reader does with them. | Lead with "Copy one and run it: `sculkInit --template economy`." |

### Platform, testing and publishing

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| P1 | Medium | `start/folia.mdx:28-35` | Shows `plugin.yml`; the generated plugin is `paper-plugin.yml`. No mention of `--platform folia`. | Lead with `sculkInit --platform folia` / `foliaSupported = true`; keep the YAML as the "by hand" form and note it works in both files. |
| P2 | High | `start/folia.mdx:49-55`, `index.astro:14-26` | Snippets omit imports; two `withEntity`/`withRegion` overloads in different packages. | Add the imports (`studio.sculk.execution.withAsync`, `studio.sculk.paper.withEntity`) as `execution.mdx:49-51` does, and add one sentence on why there are two. Consider renaming one. |
| P3 | Medium | `start/folia.mdx:24-26`, Doctor | "Declare support once nothing uses the Bukkit scheduler" is unchecked. | Add a Doctor rule (SD009 `folia-unsafe-api`) that flags `Bukkit.getScheduler()`, `BukkitScheduler` and `BukkitRunnable` in classes when `foliaSupported = true`. Until then say plainly: "Nothing checks this for you." |
| P4 | High | `concepts/testing.mdx:28-33`, `hud.mdx:247-248`, `sculk-inventory.api:70-73` | No unit-test route for menus and HUDs; not even a "not yet". | Ship `FakeMenus`/a `MenuSpec.render(state)` probe and a fake `Huds`, as the "every interface ships a fake" rule requires, and add a "What cannot be unit tested yet" section naming menus and HUDs, pointing at the integration-test harness. |
| P5 | High | `guides/publishing.mdx:77`, `SculkPublish.kt:180` | `--dry-run` collides with Gradle's built-in option; only the `-P` form is tested. | Add a functional test for `publishModrinth --dry-run`; if it prints the task graph, drop that line from the docs and keep `-Psculk.publish.dryRun=true`. |
| P6 | Medium | `guides/publishing.mdx` (absent) | No pre-release checklist, release workflow, or non-Modrinth marketplaces. | Add "Before the first release": `./gradlew build` passes the Doctor, `sculkCompatibility` clean, `apiVersion` set, changelog file, tag; then a `release.yml` that runs `sculkPublish` on a tag; and a short "Other places" paragraph (SpigotMC, BuiltByBit upload by hand). |

### Java developers

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| J1 | Blocker | `start/why-sculk.mdx:6-8`, `README.md` | Nothing says whether Java works. Ana spends an hour finding out. | Add to `why-sculk.mdx` and the README: "Sculk is written for Kotlin. You can use `Sculk.attach` from a Java plugin to get the runtime, but commands, config, data and menus rely on Kotlin lambdas, suspend functions and kotlinx.serialization, and have no Java-friendly API. Mixed Java and Kotlin in one module works." Text below. |
| J2 | High | `start/first-plugin.mdx` | No Java page even for the one thing that does work. | Add a "From Java" section: `Sculk.INSTANCE.attach(this, false, List.of())`, closing in `onDisable`, and a note that `start` cannot be overridden from Java. |
| J3 | Medium | `sculk-paper.api:90-96` | `attach` needs all three arguments from Java. | Add `@JvmOverloads` to `Sculk.attach` and `@JvmStatic` on the object method, an ABI-compatible change. |
| J4 | Medium | all DSL pages | A Java developer never learns what `suspend`, `data class`, `lateinit`, receivers (`command("x") { ... }`) or `@Serializable` mean. | Add `start/kotlin-for-java-developers.mdx`, one page, nine constructs, each with the Java equivalent. Link it from `first-plugin.mdx` and the README. |
| J5 | Low | `guides/databases.mdx:195` | `findBy<Account, String, String?>("nickname", null)` shows explicit generics a Java developer will read as a syntax error. | Add a comment `// type arguments are only needed to find a null` or offer a `findByNull("nickname")`. |

### Beginner jargon and prose

| # | Sev | Where | Problem | Fix |
| --- | --- | --- | --- | --- |
| B1 | High | `concepts/*.mdx`, `why-sculk.mdx:13-40` | First use of Folia, Canvas, region, capability, scope, `SculkResult`, Brigadier, MiniMessage, BOM, shading, relocation, Doctor is undefined. | Add `start/glossary.mdx` (one line per term, link to the concept page) and link each term's first use per page. |
| B2 | Medium | `why-sculk.mdx:44-52` | The principles table is design rationale (value classes, "composition before inheritance"). | Cut to the two a user feels, ownership and results, or move below the fold under "How it is built". |
| B3 | Medium | `why-sculk.mdx:6-8` | "aims to be the one dependency a Kotlin developer starts with" is a goal statement. | "Commands, menus, configs, scoreboards and data for Paper, Folia, Canvas and Velocity, written once." |
| B4 | Low | `why-sculk.mdx:54-55,57-64` | Links to `REBUILD.md` (a charter) and a "what Sculk is not" list help maintainers, not newcomers. | Keep "what it is not" (useful), move the charter link to Reference. |
| B5 | Low | `guides/*.mdx` | Every page's first code block is a build-file dependency with `6.0.0-SNAPSHOT` hard-coded. | Say once on `installation.mdx` "The BOM sets every Sculk version" and show dependencies without versions after that, as `installation.mdx:96-99` already does. |
| B6 | Low | `start/gradle-plugin.mdx:39` | `authors.add("Daisy")` in a public sample. | `authors.add("You")` or a neutral name. |

### Filler and tone

No generic marketing filler was found in the README or in any page I read; the docs avoid em dashes and emoji.
Two sentences are generic by construction:

- `README.md:15-16` "The infrastructure most serious plugins end up building for themselves, built once and
  tested on real servers" is true but could open any framework. Replace with the concrete first bullet.
- `start/why-sculk.mdx:6` (see B3).

## Stale and mismatched snippets

I found few snippets that are wrong against the API dumps; most checks passed. Listed with the correction.

| # | File:line | What is wrong | Corrected |
| --- | --- | --- | --- |
| S1 | `README.md:90-109` | Says the generated project "attaches to a plain `JavaPlugin`"; it generates `SculkPaperPlugin`. Missing imports. | Show the generated class: `class MyPlugin : SculkPaperPlugin() { override suspend fun start() { sculk.commands().register(Commands.hello) } }` with `import studio.sculk.command.paper.commands` and `import studio.sculk.paper.SculkPaperPlugin`. |
| S2 | `guides/publishing.mdx:77` | `--dry-run` may be Gradle's own flag; the claim that it writes the report is untested. | `./gradlew sculkPublish -Psculk.publish.dryRun=true` only, until P5 is resolved. |
| S3 | `index.astro:14-26` | `send` is `@SculkExperimental`; `readVisits` and imports missing; `withEntity` is `studio.sculk.paper.withEntity`. | Add `import studio.sculk.execution.withAsync`, `import studio.sculk.paper.withEntity`, `import studio.sculk.text.send` and an `@OptIn(SculkExperimental::class)` line, or use stable `Text.DEFAULT.render` and `player.sendMessage`. |
| S4 | `guides/hud.mdx:37-44` | `event.progress()`, `<economy_balance>`, `<event_left>`, `<server_online>`, `<player_rank>` are not defined; `Title`/`PlayerJoinEvent` unimported. | Add `placeholders.global("server:online") { Bukkit.getOnlinePlayers().size }` (use the real registration call from `placeholders.mdx`) and replace `event.progress()` with a `() -> Float`. |
| S5 | `guides/menus.mdx:28-50` | `Material` unimported; `player.sendMessage(String)`. | Add `import org.bukkit.Material`; use `player.send(...)` (F8). |
| S6 | `guides/menus.mdx:94` | `player.playSound(click)` with `click` undefined. | Define `val click = Sound.sound(Key.key("ui.button.click"), Sound.Source.UI, 1f, 1f)` above the snippet. |
| S7 | `start/folia.mdx:49-55` | No imports; `homes` undefined. | Add imports (P2) and `val homes: Homes` as a constructor parameter in a one-line header. |
| S8 | `guides/databases.mdx:46-54,69-80,101-112` | `return` outside a function, suspend calls outside a coroutine. | Wrap in `override suspend fun start() { ... }` (F10). |
| S9 | `guides/config.mdx:52-59` | Returns `ConfigFile<Settings>?` and logs to `System.err`. | `SculkConfig.load<Settings>(dataPath.resolve("config.yml")).getOrThrow()` in `start()`. |
| S10 | `start/folia.mdx:28-35` | `plugin.yml` form only; generator writes `paper-plugin.yml`. | Show both, noting the key is the same. |
| S11 | `start/first-plugin.mdx:109-127` | Not stale; `PaperRuntime`/`SculkRuntime` members match the dump. Listed so the next reader does not recheck. | None. |

Checked and found correct against the dumps: every `command { }` snippet and the argument functions on
`commands.mdx`; `Menus`, `menu`, `slot`, `title`, `paginate`, `scroll`, `scrollButtons`, `textPrompt`,
`tradeMenu` on `menus.mdx`; `SculkConfig.load`, `ConfigFile` members and `ConfigOptions` on `config.mdx`;
`Database.open`, `repository`, `findBy`, `Sqlite.file`; `FakeRuntime` and `FakeExecutor` on `testing.mdx`;
`Sculk.attach`, `SculkPaperPlugin`, `repeating`, `withAsync`/`withGlobal`/`withEntity`/`withRegion`; generator
versions (`kotlin 2.4.21`, `shadow 9.6.1`, `junit 6.1.3`) against `gradle/libs.versions.toml`.

The API changed heavily today, so recheck after the next wave. Until the compiled-snippet check (README:50)
exists, only a script can catch this. A cheap interim script: extract every fenced `kotlin` block and compile
the ones marked with a `// compiles` comment against the published testkit.

## Does the generated project work as a first experience?

Good: one command builds a plugin with a tested command and CI. Gaps:

- It prints "Created ... Next: ./gradlew build" (`SculkInit.kt:133`) and nothing about opening an IDE,
  `runServer`'s first-run download size, or accepting the Minecraft EULA. Add `eula.txt` guidance to the
  generated README.
- `runServer` and the Doctor are explained; `sculk { modules(...) }` is never explained to someone who wants to
  add `menus`. The generated `build.gradle.kts` should carry a comment line: "Add Sculk modules here:
  `modules("paper", "commands-paper", "inventory")`."
- The generated `README.md.tmpl` is itself a newcomer page and says "run `/hello`". It should also say what to
  edit next: `Commands.kt`.

## README as a landing page

Compared from general knowledge of the READMEs of Bun, Astro, Ktor, InvUI and Cloud (not re-fetched; confirm
before quoting). The patterns they share:

| Element | Bun / Astro / Ktor / InvUI / Cloud | Sculk README |
| --- | --- | --- |
| One-line hook | A claim you can check (speed, "build faster websites", "connected applications in Kotlin", "inventory GUIs", "command framework") | Present (`:3`), a category not a claim |
| 10-second example | Every one has a block of 3 to 10 lines before the first heading break | Absent; the first code is 57 lines down and is a log line |
| Why this | Two or three sentences or a comparison table | Six jargon bullets |
| Platform matrix | Short (versions only) | Present and accurate, long and unexplained |
| Install | One copy-paste block per build tool | `publishToMavenLocal` first, then a generator |
| Badges | Version, build, docs, chat, licence | CI (broken) and licence |
| Links | Docs, examples, chat, contributing, licence in one row | One docs link, wrong domain |
| Status | One line | Eight-row table |

### Proposed README outline

1. Title, one-sentence hook, badge row.
2. The 10-second example.
3. Why Sculk: four bullets that state what the developer gets.
4. Platforms: one table plus a legend line.
5. Get started: generator first, existing project second, snapshot note.
6. Modules at a glance: eight rows linking to guides.
7. Java: the honest paragraph.
8. Status and roadmap: one line.
9. Links, contributing, licence.

### Draft copy

````markdown
# Sculk Studio

**Write a Paper, Folia, Canvas or Velocity plugin once in Kotlin. Sculk runs every task on the thread that
owns what it touches.**

[![Docs](https://img.shields.io/badge/docs-docs.sculk.studio-111?style=flat)](https://docs.sculk.studio)
[![Platforms](https://img.shields.io/badge/Paper%20%C2%B7%20Folia%20%C2%B7%20Canvas%20%C2%B7%20Velocity-supported-2ea44f)](COMPATIBILITY.md)
[![Java](https://img.shields.io/badge/Java-21%20%C2%B7%2025-orange)](COMPATIBILITY.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

```kotlin
class WarpsPlugin : SculkPaperPlugin() {
    override suspend fun start() {
        sculk.commands().register(command("pay") {
            val target = word("player")
            val amount = double("amount", min = 0.01)
            player { reply("<success>Sent <amount> coins to <target>.", "amount" to this[amount], "target" to this[target]) }
        })
        sculk.events.observe<PlayerJoinEvent> { event ->
            val visits = withAsync { visits.read(event.player.uniqueId) }
            withEntity(event.player) { event.player.send("Welcome back, visit <visits>.", "visits" to visits) }
        }
    }
}
```

That command is a Brigadier tree on Paper and on Velocity. The database read runs off every game thread. The
message runs on the player's own thread, which on Folia is their region. A player named `<red>` is printed, not
obeyed. The code does not change between servers.

## Why Sculk

- **One plugin for four platforms.** Paper 1.21.4 to 26.3, Folia, Canvas and Velocity, from one code base.
- **No thread bugs on Folia.** You name what work touches (a player, a chunk, nothing) and Sculk picks the thread.
  Tests run on a fake that behaves like Folia.
- **Commands the client understands.** Typed arguments compile to the server's native command tree.
- **Safe text.** Values enter MiniMessage as placeholders and are never parsed as tags.
- **Take only what you use.** Menus, configs, scoreboards, dialogs, databases and more are separate modules.

## Get started

```
gradle sculkInit --name=MyPlugin --group=com.example
./gradlew build
./gradlew runServer
```

[Create your first plugin](https://docs.sculk.studio/start/new-project/) (needs Gradle 9.7 and JDK 21 or 25).
Adding Sculk to an existing plugin: [install guide](https://docs.sculk.studio/start/installation/).

Sculk 6 is not on Maven Central yet. Until it is, [publish it to your local repository](https://docs.sculk.studio/start/installation/)
first; the guide has the three commands.

## Platforms

| Platform | Versions | Java |
| --- | --- | --- |
| Paper | 1.21.4 to 26.3 | 21 for 1.21.x, 25 for 26.x |
| Folia | 1.21.4 to 26.3 | as Paper |
| Canvas (a Folia fork) | 1.21.8 to 26.3 | 25 |
| Velocity | 4.3.1 | 25 |

Minecraft 26.x is the year-based numbering that follows 1.21. One plugin jar runs on both Java generations.

## Java

Sculk is written for Kotlin. A Java plugin can call `Sculk.INSTANCE.attach(...)` to get the runtime, but
commands, config, data and menus are built on Kotlin lambdas, suspend functions and kotlinx.serialization and
have no Java-friendly API. Kotlin and Java files can share one Gradle module. See
[Kotlin for Java developers](https://docs.sculk.studio/start/kotlin-for-java-developers/).

## Status

Sculk 6 is in development on this branch; 5.x lives on [`main`](https://github.com/SculkStudios/sculk-library/tree/main).
See the [roadmap](https://docs.sculk.studio/reference/roadmap/).

[Docs](https://docs.sculk.studio) · [Examples](examples) · [Compatibility](COMPATIBILITY.md) ·
[Contributing](CONTRIBUTING.md) · [MIT licence](LICENSE)
````

Notes on the draft: the first example mixes `observe` with `withAsync`/`withEntity` (verified against the dump:
`sculk.events.observe`, `withAsync`, `studio.sculk.paper.withEntity`, `Audience.send` experimental) and a
`command { }` block (verified: `word`, `double`, `player`, `reply`). `visits.read` is a stand-in; use a real
named function in the final text. Mark `send` as experimental or swap for `Text.DEFAULT.render`. Measure the
install time before committing the "Get started" sentence.

## Top 20, in order

1. J1: Nothing says whether Java works (`why-sculk.mdx:6`, README).
2. F1: No end-to-end tutorial; every guide uses invented globals.
3. I1: Install is "build 90 modules locally"; publish snapshots publicly.
4. R4: README has no 10-second example.
5. R2: README is half milestone table.
6. R3 / S1: README Quick start contradicts what `sculkInit` generates.
7. R1: Docs domain differs between README and site.
8. I3: Install page precedes the generator; docs home CTA goes to manual install.
9. I2: Global Gradle 9.7 required, unexplained.
10. F7: Menu and HUD snippets cannot run (imports, undefined placeholders).
11. P4: No way to unit-test menus or HUDs, and no page says so.
12. P5 / S2: `--dry-run` may be Gradle's built-in; untested.
13. F10 / S8: Data snippets use `suspend` calls outside a coroutine, unexplained.
14. P2 / S7: Two `withEntity` overloads in two packages, imports missing in `folia.mdx` and the docs home.
15. P3: Folia-safety is "declare it once nothing uses the Bukkit scheduler" with no checker.
16. B1: No glossary; Folia, Canvas, region, capability, scope, BOM undefined on first use.
17. F12: Examples cannot be copied out of the repository.
18. F2 / F3: "Your first plugin" does nothing useful and opens with a choice.
19. J2 / J3: No Java page, and `Sculk.attach` needs all three arguments from Java.
20. S3 / F8: The docs home and menu samples use experimental or legacy overloads without saying so.
