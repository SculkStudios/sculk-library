# O5 — Developer demand and the competition

Research date: 2026-12-08. Method: repo facts (stars, last push, open issues, licence, archived) read from the GitHub API
on that date; Modrinth download and follower counts from `api.modrinth.com/v2`; README and docs text fetched directly.
Reddit (`old.reddit.com`) refused fetching, the CommandAPI docs host refused the connection, and search returned no
Reddit or Discord threads, so **community sentiment below is inferred from issue trackers, release notes and library
READMEs, and marked UNVERIFIED where it goes beyond that**. Sculk's side comes from `MODULES.md`, `README.md`,
`COMPATIBILITY.md`, `MIGRATION_5_TO_6.md`, `docs/research/a-*`, `i-*`, `k-*`, `m-*`.

Legend. Evidence: (P) primary data read today; (U) UNVERIFIED, from general knowledge or a secondary source.
Verdict: MUST / SHOULD / NICE / SKIP, for what Sculk 6.0 should ship or have.

## 0. Market snapshot (primary data)

| Area | Library | Stars | Last push | Open issues | Licence | Note |
| --- | --- | --- | --- | --- | --- | --- |
| Commands | CommandAPI | 648 | 2026-10-29 | 57 | MIT | Modrinth 99k downloads; open issues name 26.1 breakage |
| Commands | aikar/ACF | 628 | 2026-05-11 | 68 | MIT | six months idle; legacy default for many |
| Commands | Incendo/Cloud | 546 | 2026-12-02 | 43 | MIT | Cloud 2 docs page still says beta |
| Commands | Revxrsal/Lamp | 359 | 2026-10-31 | 7 | MIT | annotations, Bukkit/Velocity/JDA/Minestom |
| GUI | InvUI (NichtStudioCode) | 433 | 2026-12-01 | 4 | MIT | v2 is single-version per MC line (26.1.2, 26.2, 26.3); 1.49 for up to 1.21.11 |
| GUI | IF (stefvanschie) | 513 | 2026-11-05 | 9 | Unlicense | |
| GUI | Triumph GUI | 464 | 2026-04-14 | 17 | MIT | |
| GUI | AnvilGUI | 540 | 2026-10-12 | 9 | MIT | one purpose, still starred |
| Config | Configurate | 469 | 2026-12-02 | 50 | Apache-2.0 | |
| Config | ConfigLib (Exlll) | 242 | 2026-05-25 | 8 | MIT | |
| Config | okaeri-configs | 134 | 2026-04-27 | 5 | MIT | |
| Config | BoostedYAML | 127 | 2026-12-06 | 1 | Apache-2.0 | comment-preserving YAML |
| Scoreboard | FastBoard | 580 | 2026-10-22 | 0 | MIT | |
| Scoreboard | scoreboard-library (Megavex) | 237 | 2026-12-06 | 4 | MIT | packet level, per-viewer teams, Folia, `GlobalTranslator` |
| Tab/nametags | TAB | 1105 | 2026-12-07 | 4 | Apache-2.0 | Modrinth 1.42M downloads |
| Holograms | DecentHolograms | 275 | 2026-12-05 | 30 | GPL-3.0 | Modrinth 326k |
| Holograms/NPC | FancyHolograms / FancyNpcs | 104 / 144 | 2025-07-30 | 37 / 28 | MIT | **old repos archived**, work continues in `FancyInnovations/FancyPlugins` (94 stars); Modrinth 365k / 521k |
| NPCs | Citizens | 732 | 2026-12-07 | n/a | n/a | (U) a 2026 compatibility blog lists it among plugins with main-thread assumptions on Folia |
| NPCs | ZNPCsPlus | 171 | 2026-10-05 | 35 | GPL-3.0 | Modrinth 68k, last update 2024-12 |
| Packets | PacketEvents | 934 | 2026-12-07 | 139 | GPL-3.0 | Modrinth 978k |
| Packets | ProtocolLib | 1332 | 2026-11-26 | 15 | GPL-2.0 | one stable release for 26.x era (k-m5) |
| Packets | EntityLib | 154 | 2026-11-27 | 6 | GPL-3.0 | virtual entities over PacketEvents |
| Items | Item-NBT-API | 687 | 2026-12-06 | 4 | MIT | Modrinth 365k |
| Items | XSeries | 533 | 2026-11-01 | 5 | MIT | cross-version Material/Sound/Particle names |
| Data | Exposed | 9304 | 2026-12-04 | 198 | Apache-2.0 | the Kotlin default |
| Data | Jdbi | 2151 | 2026-11-10 | 147 | Apache-2.0 | |
| Folia | FoliaLib | 134 | 2026-05-03 | 3 | MIT | README: "frequent breaking changes", must relocate |
| Folia | UniversalScheduler | 62 | 2025-06-08 | 6 | MIT | |
| Kotlin | MCCoroutine | 272 | 2026-09-20 | 2 | NOASSERTION | suspend listeners/commands, Bukkit through Velocity |
| Kotlin | Kommand | 104 | 2024-05-26 | 5 | GPL-3.0 | **archived** |
| Build | plugin-yml (Minecrell) | 145 | 2024-09-21 | 7 | MIT | **archived** |
| Build | run-task (jpenilla) | 366 | 2026-11-28 | 25 | Apache-2.0 | |
| Build | resource-factory (jpenilla) | 47 | 2026-11-27 | 4 | Apache-2.0 | successor to plugin-yml for Paper (U on intent) |
| Build | Shadow | 4240 | 2026-12-07 | 12 | Apache-2.0 | |
| Build | hangar-publish-plugin | 17 | 2026-12-07 | 10 | Apache-2.0 | |
| Build | minotaur (Modrinth) | 137 | 2026-09-16 | 10 | LGPL-2.1 | |
| Testing | MockBukkit | 764 | 2026-12-08 | 73 | MIT | open issues on 26.1.2 and 26.3 (#1595, #1663) |
| Platform | Minestom | 3328 | 2026-12-07 | 174 | Apache-2.0 | the alternative to Paper for custom servers |
| Platform | Paper / Folia / LuckPerms | 12855 / 4813 / 2331 | 2026-12 | | | |
| Economy | Vault (legacy) | 585 | 2024-03-10 | 11 | LGPL-3.0 | dormant; Modrinth VaultUnlocked 209k |

Read-across: (1) the dependable cross-version layer is dying or splitting per Minecraft line (InvUI v2, PacketEvents
PRs per drop, MockBukkit issues per drop); (2) several once-standard tools are archived (plugin-yml, Kommand,
PaperLib, FancyHolograms/FancyNpcs repos); (3) GPL licensing blocks a proprietary bundle for the packet and hologram
tier (PacketEvents, EntityLib, DecentHolograms, ZNPCsPlus), which Sculk already handles with compileOnly adapters;
(4) tab, holograms, NPCs and packets are consumed as *plugins* (millions of downloads), not as libraries.

## 1. Top 25 things developers need from a framework

Ranking is by how many plugins need it and how much pain it saves. "Sculk" cites the module and whether it covers the
need today (Yes / Partial / No).

| # | Need | Evidence | Sculk | Verdict |
| --- | --- | --- | --- | --- |
| 1 | Commands with typed args, completion, permissions, cooldowns, subcommands, on Paper's native Brigadier | Four active frameworks (CommandAPI 648 stars, ACF 628, Cloud 546, Lamp 359) (P); Paper docs have a native Brigadier guide (P) | Yes: `sculk-commands`, `-paper`, `-velocity` | MUST (have) |
| 2 | Annotation or declarative command style for people coming from ACF/Lamp/Cloud annotations | Lamp and Cloud both lead with annotations (P, READMEs); ACF is annotation-only | Partial: DSL only; `sculk-codegen-*` planned | SHOULD |
| 3 | Folia-correct scheduling that does not need a wrapper library | FoliaLib (134 stars) and UniversalScheduler (62) exist only because of this; FoliaLib README warns of frequent breaking changes (P) | Yes: `sculk-coroutines` execution contexts, `sculk-paper`, THREADING.md | MUST (have; the headline win) |
| 4 | Menus/GUI: pagination, tabs, anvil/merchant/other inventory types, no event-cancel footguns | InvUI 433, IF 513, Triumph 464, AnvilGUI 540 (P); InvUI lists tab and scroll GUIs and 11 inventory types (P) | Partial: `sculk-inventory` (chest, hopper, dispenser, pagination, anvil prompts, trades). No tab/scroll GUI helpers, no furnace/smithing/grindstone/cartography/stonecutter views, no Bedrock form fallback | SHOULD (add tab, scroll, more views) |
| 5 | Typed config with comments preserved, reload, migrations, validation | Configurate 469, ConfigLib 242, okaeri 134, BoostedYAML 127 (P) | Yes: `sculk-config` (+ `sculk-config-admin` in-game editor, which no competitor has) | MUST (have) |
| 6 | MiniMessage-safe text, translations, per-player locale | scoreboard-library routes through `GlobalTranslator` per client locale (P); InvUI advertises first-class MiniMessage and localised items (P) | Yes: `sculk-text` (CLDR plurals, operator overrides) | MUST (have) |
| 7 | Database access: pool, migrations, async, multiple dialects | Exposed 9304 stars, Jdbi 2151 (P); HikariCP is universal | Yes: `sculk-data` + 4 dialects + `FakeDatabase`. No ORM-style relations or Exposed-style table DSL interop | MUST (have); NICE: Exposed bridge |
| 8 | Cache plus cross-server invalidation | Used by every network of 2+ servers (U) | Yes: `sculk-cache*`, `sculk-network-valkey` | SHOULD (have) |
| 9 | Kotlin coroutines on the right thread (suspend listeners, commands, tasks) | MCCoroutine 272 stars covers Bukkit to Velocity (P) | Yes: `sculk-coroutines`, `sculk-events` `observe` | MUST (have) |
| 10 | Test without a server, with fakes that refuse what they cannot model | MockBukkit 764 stars, but 73 open issues and open 26.x failures (#1595, #1663) (P); no Folia model (U) | Yes: `sculk-testkit`, `-paper`, fakes per module, real-server suites | MUST (have; strongest differentiator) |
| 11 | Scoreboard sidebar, tab list, nametags, per-viewer text, no flicker | FastBoard 580, scoreboard-library 237, TAB 1105 (P) | Yes: `sculk-presentation` (+ `-packets` for Folia) | MUST (have) |
| 12 | Holograms | DecentHolograms 275, FancyHolograms 365k Modrinth downloads (P) | Yes, as `sculk-scenes` display-entity text nodes; no `/holo`-style operator command or storage | SHOULD (ship an opt-in operator plugin or sample) |
| 13 | NPCs | FancyNpcs 521k, Citizens 732 stars, ZNPCsPlus 68k (P) | Yes: `sculk-npcs`, `-packets`. No pathing/dialogue/skin editor, no Citizens interop | SHOULD (Citizens interop NICE) |
| 14 | Packet access without GPL bundling | PacketEvents 934 stars, ProtocolLib 1332, EntityLib 154, all GPL (P) | Yes: `sculk-packets-api` + two backends compileOnly | MUST (have) |
| 15 | Item builder, data components, NBT/PDC, custom item plugins | Item-NBT-API 687 stars, XSeries 533 (P); Nexo/Oraxen/ItemsAdder/CraftEngine all in k-m5 | Yes: `sculk-items`, `-registry`, four item adapters. Item NBT API is unneeded on components; no legacy-name lookup like XSeries but aliases exist | MUST (have) |
| 16 | Dev loop: run server task, plugin metadata, shading/relocation | run-task 366, Shadow 4240, plugin-yml archived (P) | Partial: `sculk-gradle-plugin` (run tasks, metadata, Doctor), Maven plugin. Project generator still next | MUST (finish generator) |
| 17 | One-click publishing to Hangar and Modrinth from the build | hangar-publish-plugin 17 stars, minotaur 137 (P) | No: not in either build plugin | SHOULD |
| 18 | Hot reload / hotswap of plugin code in dev | Paper plugin template and community Gradle plugins promise hotswap (U; one Codeberg result "paperstream-api" advertises it) | No (M7 thread checker only) | NICE |
| 19 | Economy and permissions through the provider the server has | Vault legacy dormant since 2024-03, VaultUnlocked 209k (P); LuckPerms 2331 stars | Yes: `sculk-vault`, `sculk-permissions`, `sculk-luckperms` | MUST (have) |
| 20 | PlaceholderAPI / MiniPlaceholders bridge | PAPI 977 stars, 506k Modrinth (P); MiniPlaceholders 43k | Yes: `sculk-placeholders`, `-placeholderapi`, `-miniplaceholders` | MUST (have) |
| 21 | Bedrock support (Floodgate) including forms | Floodgate 581k Modrinth downloads (P) | Partial: `sculk-floodgate` detects and adapts; no Bedrock form API wrapper | SHOULD (forms behind `sculk-dialogs` fallback) |
| 22 | Metrics (bStats) and update checker | Nearly every published plugin includes both (U, general knowledge) | No: grep of `.kt`, `.md`, `.mdx` finds no bStats or update-check code | SHOULD (opt-in module, see §2) |
| 23 | Diagnostics: `/plugin doctor`, `/timings`-style, spark integration | spark integration exists; Doctor is build-time (m-m6 §7) | Partial: `sculk-spark`, build `sculkDoctor`; optional `/sculk doctor` planned | SHOULD |
| 24 | Dialogs / modern 1.21.6+ UI (Paper Dialog API) | Paper added the API (`ArgumentTypes`, dialogs; see b-paper-capability-map) | Yes: `sculk-dialogs` (typed answers, fallback) | MUST (have; ahead) |
| 25 | Discord bot / web endpoint from the same codebase | DiscordSRV 561k Modrinth (P); every network builds this | Yes: `sculk-discord*`, `sculk-web*` | NICE (have; unusual) |

Explicitly SKIP: Spigot/Bukkit-only support and anything below 1.21.4 (XSeries, FoliaLib, UniversalScheduler exist
to span 1.8 to 1.21; Sculk's floor is deliberate, ADR-0001/0002); legacy Vault-only economy as primary (kept as
fallback); an NBT API (data components replace it); a Skript-like scripting DSL (Skript 1358 stars, 483 open issues, a
separate audience); an ORM that competes with Exposed (offer a bridge, not a rewrite).

## 2. What competitors have that Sculk lacks

| Gap | Seen in | Proposed Sculk shape | Owning module | Priority |
| --- | --- | --- | --- | --- |
| Annotation command frontend | Lamp, Cloud annotations, ACF | `@Command("warp") fun warp(@Sender p: Player, @Arg name: String)` compiled by KSP into the existing `CommandSpec`; Java users get the annotation processor path. Keep DSL as the primary, tested form | `sculk-codegen-annotations`, `sculk-codegen-ksp` (planned) | SHOULD |
| Command help generation with a default, themable layout | Cloud minecraft-extras (U on name; README of Cloud lists help as extras) | Sculk already has help and usage; ship a styled default using `sculk-text` themes and paginated output through `sculk-inventory`-free chat | `sculk-commands` | NICE |
| Tab and scroll GUI types, more inventory views | InvUI (tab, scroll, 11 inventory types) | `TabMenu`, `ScrollMenu`, `AnvilMenu` already, add furnace, smithing, grindstone, cartography, stonecutter views and a gui-embeddable inventory slot with input filters | `sculk-inventory` | SHOULD |
| Drag-and-drop item editor menus | InvUI embeddable inventories | `InventorySlotSpec` with accept predicate and stack-size limit, as a spec so it tests in the fake | `sculk-inventory` | NICE |
| Bedrock forms | Floodgate, Geyser form APIs | `Dialogs` gains a Bedrock renderer that maps `DialogSpec` to Floodgate forms; `sculk-floodgate` already knows the player is Bedrock | `sculk-dialogs`, `sculk-floodgate` | SHOULD |
| Operator-facing hologram and NPC commands | FancyHolograms, FancyNpcs, DecentHolograms, Citizens | An optional `sculk-scenes-admin`/`sculk-npcs-admin` module: `/holo create|move|edit` and `/npc` generated from the existing specs, config-admin style dialogs, persistence through `sculk-data` | new `sculk-npcs-admin` (or inside `sculk-config-admin` pattern) | NICE |
| Citizens / Fancy interop | Citizens 732 stars | `sculk-citizens` read-only adapter exposing NPC click events as Sculk events; same adapter pattern as ADR-0040 | new adapter | NICE |
| bStats metrics | bStats everywhere (U) | `sculk-metrics`: opt-in, off unless the operator enables it, bStats-compatible service id, no reflection into other plugins. Do not bundle bStats' relocation trap; document relocation | new `sculk-metrics` | SHOULD |
| Update checker | Modrinth/Hangar/GitHub checkers (U) | `UpdateChecker` over `sculk-web` client with source `modrinth`, `hangar`, `github`, `spigot`; result is a typed `SculkResult`, shown in the Doctor and to permitted admins | new `sculk-updates` | SHOULD |
| Publishing tasks | hangar-publish-plugin, minotaur | `sculk { publish { hangar(); modrinth() } }` wrapping both plugins and reading the generated metadata, changelog and the Doctor's compatibility result | `sculk-gradle-plugin` | SHOULD |
| Hotswap dev loop | community Gradle hotswap (U) | `runServer` with JBR DCEVM flags and an in-plugin `/sculk dev reload` that closes the `ResourceScope`, reconstructs, and reports leaks; Sculk's scope model makes this unusually clean | `sculk-gradle-plugin`, `sculk-paper` | NICE |
| Structured scheduling UX for non-Kotlin users | FoliaLib's `getScheduler().runAtEntity(...)` callbacks | A Java-friendly facade over execution contexts (`Sculk.run(Context.entity(e), () -> ...)`) with `CompletableFuture` return; documented as the FoliaLib migration | `sculk-paper` | SHOULD |
| Table-DSL / Exposed bridge | Exposed 9304 stars | Don't rebuild: provide an adapter that lends Sculk's `DataSource` and transaction scope to Exposed so Exposed users keep their tables | new `sculk-data-exposed` | NICE |
| Conversation / chat-prompt API | Bukkit Conversations, many "type in chat" flows (U) | `ChatPrompt` that uses the Dialog API where available and the paper async chat event otherwise; typed answer via `SculkResult` | `sculk-dialogs` | NICE |
| Teleport warmups, cooldown stores, per-player persistent state | Essentials-style needs; ACF/Cloud only do cooldowns | Cooldowns exist in commands; add `PlayerStore<T>` on `sculk-data` + `sculk-cache` keyed by UUID with load-on-join and save-on-quit and Folia-safe timing | `sculk-data` | SHOULD |
| Region/claim queries (WorldGuard) | WorldGuard 1.08M Modrinth downloads (P) | `sculk-worldguard` read-only flag/region query adapter (same ADR-0040 pattern as worldedit) | new adapter | NICE |
| Chat formatting renderer | Paper's `AsyncChatEvent` renderers (U) | Typed chat format with placeholders, per-viewer rendering; avoid becoming a chat plugin | `sculk-text` | SKIP unless asked |
| ProtocolLib-style quick packet snippets | ProtocolLib 1332 stars | Already covered by typed packet model; do not widen to raw packets (ADR-0039) | `sculk-packets-api` | SKIP |

## 3. Complaints about existing libraries that Sculk can win on

1. **Version churn.** InvUI v2 is a different artifact per Minecraft line (v2.0 to 2.1 for 26.1.2, 2.2 to 2.3 for 26.2, 2.4+
   for 26.3; v1.49 stays on 1.21.11 and below) (P, README). PacketEvents ships a minor 6 to 8 days after every drop,
   with 26.4 in a PR opened 2026-12-06 (P, k-m5). CommandAPI has four open issues mentioning 26.1 (P). Sculk win: one API
   across 1.21.4 to 26.3 with capability reporting (README, COMPATIBILITY.md), adapters compiled against the newest
   anchor (ADR-0028), and a canary build on newest servers. Keep this loud in marketing.
2. **Folia as an afterthought.** FoliaLib asks you to relocate a wrapper and warns about frequent breaking changes (P);
   a 2026 compatibility blog says Citizens and WorldEdit rely on main-thread assumptions (U, secondary source).
   Folia rejects plugins without `folia-supported: true` and stubs `BukkitScheduler` (U, secondary). Sculk win: ownership
   contexts instead of scheduler calls, `BukkitScheduler` banned by the architecture check, every module tested on Folia
   and Canvas. Add a one-page "Folia in 5 minutes" and a Doctor check that flags raw `BukkitScheduler` use in the consumer.
3. **Testing is a pain.** MockBukkit lags each Paper drop (issues #1595 for 26.1.2 and #1663 for 26.3, both
   `NoClassDefFoundError`/provider failures) (P). Sculk win: fakes for every interface a consumer calls, real-server
   suites, and a published `sculk-testkit`. Show a three-line unit test of a command on the docs landing page.
4. **GPL contamination.** PacketEvents, ProtocolLib, EntityLib, DecentHolograms, ZNPCsPlus, PlaceholderAPI and
   WorldEdit are GPL (P). Anyone selling a plugin must check each. Sculk win: compileOnly adapters and `LICENSING.md`;
   add a licence table in the user docs ("what ends up in your jar") and a Doctor check that fails on GPL shading.
5. **Abandoned or archived tools.** plugin-yml, Kommand and PaperLib are archived; the Fancy repos moved (P). Sculk win:
   generated metadata in the Gradle and Maven plugins, plus a published support policy (API_POLICY.md) and a response time
   promise. Developers choose a framework they trust to still exist in two years.
6. **Docs and discoverability.** Cloud's docs landing page still reads as beta (P). Lamp docs live on GitBook and
   CommandAPI's host refused connection during this research (transient, U). `i-minecraft-docs-landscape.md` already
   audits this. Sculk win: a docs site with runnable examples per module, search, and versioned pages.
7. **Library plus plugin confusion.** Holograms, NPCs and tab are consumed as plugins (P downloads) while Sculk offers
   libraries. A plugin developer wanting a hologram wants five lines, not a plugin. Sculk win only if the five-line
   examples are on the front page.
8. **Shading and relocation traps.** FoliaLib's README makes relocation and `minimize` exclusions a user task (P). Sculk
   win: Gradle and Maven plugins already pick library loading or shading and run the Doctor; make "your first jar loads
   on Paper without Shadow" the default.
9. **Kotlin runtime duplication on Velocity.** Class loaders share across plugins (LICENSING.md). Sculk plans
   `sculk-velocity-runtime`; finish it, since Kotlin users on Velocity have no competitor providing this (U).
10. **Reflection-based adapters.** Sculk 5 integrations used reflection (a-audit); 6 resolves handles once. Keep as a
    reliability claim ("no reflection at call time").

## 4. First 10 minutes

What a new developer does, in order, and where Sculk stands today.

| Step | Expectation (from other ecosystems and the competitors above) | Sculk today | Gap and action |
| --- | --- | --- | --- |
| 1. Find it | A README with a 20-line hello plugin and a badge showing the supported MC versions | README has positioning and a platform table, no code | Add a hello-plugin block and a "why not X" table at the top (MUST) |
| 2. Create a project | `gradle init`-like generator or a GitHub template repo; Paper has a plugin template, run-task provides dev servers | `sculk-gradle-plugin` and `sculk-maven-plugin` exist; **project generator is not built** (M6 "next") | Ship a template repository first (a day), generator later (MUST) |
| 3. Add the dependency | One BOM line, version catalog | Done: BOM, catalog, `sculk-paper-all` (ADR-0048) | OK. Document the `sculk-paper-all` shortcut as "everything" for beginners |
| 4. Run a dev server | `./gradlew runServer` | Done (`runServer`, `runFolia`, `runVelocity`) | OK. Add `runCanvas` mention and a hot-reload note |
| 5. First command | Five lines, completes in game, tested | DSL exists, examples exist (`examples/economy`, `hud`, `network`, `shop`, `staff`) | Examples exist but are large; add per-feature snippets of under 15 lines in docs |
| 6. Config and messages | `config.yml` appears with comments, reload works | `sculk-config` with comments preserved | Add "config in 3 minutes" and `/sculk reload` default command (SHOULD) |
| 7. A menu | Click a chest GUI, paginated list | `sculk-inventory` | Provide a "paginated player list" copy-paste example |
| 8. Test it | `./gradlew test` with a fake | `sculk-testkit` | Docs landing page snippet (see §3 item 3) |
| 9. Migrate in | Guides from the library they use now | `MIGRATION_5_TO_6.md` is a skeleton and covers Sculk 5 only | Write migration guides from ACF/Cloud/Lamp/CommandAPI, FoliaLib/UniversalScheduler, InvUI/IF/Triumph, FastBoard, Configurate/BoostedYAML, FancyHolograms/DecentHolograms API users (SHOULD) |
| 10. Publish | Hangar and Modrinth upload in the build, bStats id, update-check | Not present (see §2) | Publishing task, optional `sculk-metrics` and `sculk-updates` |
| 11. Problems | `sculkDoctor` output with the fix | Doctor exists in both tools | Keep messages copy-pasteable; link to docs anchors per check |
| 12. Ask for help | Discord, GitHub Discussions (InvUI uses both) (P) | Repo is private since 2026-12-07 (memory note) | A public repo and a Discord or Discussions before 6.0 (MUST for adoption) |

Further gaps: an IDE experience (live templates, a Kotlin plugin inspection for wrong-context calls), a Paper
`paper-plugin.yml` explainer (Paper's own docs push Paper plugins; Sculk generates them), Java usage docs (every
competitor except MCCoroutine and Kommand targets Java too), and a `/sculk` diagnostic command (version, contexts,
capability report).

## 5. Priorities for 6.0

Order by effort versus effect:

1. Project template repo and generator (step 2), README hello plugin, FoliaLib/ACF/Cloud/InvUI migration pages.
2. `sculk-updates`, `sculk-metrics` (opt-in), and Hangar/Modrinth publishing tasks. These are small modules everyone ships by hand.
3. Annotation frontend through KSP and a Java facade for scheduling and menus (Java developers are the majority of the ecosystem, U).
4. `sculk-inventory`: tab, scroll, and the missing inventory views; Bedrock form rendering for dialogs.
5. Operator-facing hologram/NPC commands as an optional module.
6. Public repo, Discord/Discussions, and a published licence table.

## 6. Sources

Primary, fetched 2026-12-08 (GitHub REST API `repos/<owner>/<repo>` and README raw text; Modrinth API):
- https://github.com/Incendo/cloud, https://github.com/CommandAPI/CommandAPI, https://github.com/Revxrsal/Lamp, https://github.com/aikar/commands
- https://github.com/NichtStudioCode/InvUI, https://github.com/stefvanschie/IF, https://github.com/TriumphTeam/triumph-gui, https://github.com/WesJD/AnvilGUI
- https://github.com/SpongePowered/Configurate, https://github.com/Exlll/ConfigLib, https://github.com/dejvokep/boosted-yaml, https://github.com/OkaeriPoland/okaeri-configs
- https://github.com/MrMicky-FR/FastBoard, https://github.com/megavexnetwork/scoreboard-library, https://github.com/NEZNAMY/TAB
- https://github.com/DecentSoftware-eu/DecentHolograms, https://github.com/FancyInnovations/FancyPlugins, https://github.com/FancyMcPlugins/FancyHolograms, https://github.com/FancyMcPlugins/FancyNpcs, https://github.com/CitizensDev/Citizens2, https://github.com/Pyrbu/ZNPCsPlus
- https://github.com/retrooper/packetevents, https://github.com/dmulloy2/ProtocolLib, https://github.com/Tofaa2/EntityLib
- https://github.com/tr7zw/Item-NBT-API, https://github.com/CryptoMorin/XSeries
- https://github.com/JetBrains/Exposed, https://github.com/jdbi/jdbi
- https://github.com/TechnicallyCoded/FoliaLib, https://github.com/Anon8281/UniversalScheduler, https://github.com/Shynixn/MCCoroutine, https://github.com/monun/kommand
- https://github.com/Minecrell/plugin-yml, https://github.com/jpenilla/run-task, https://github.com/jpenilla/resource-factory, https://github.com/GradleUp/shadow, https://github.com/PaperMC/hangar-publish-plugin, https://github.com/modrinth/minotaur
- https://github.com/MockBukkit/MockBukkit (issues https://github.com/MockBukkit/MockBukkit/issues/1595 and /1663), https://github.com/Minestom/Minestom, https://github.com/PaperMC/Paper, https://github.com/PaperMC/Folia, https://github.com/LuckPerms/LuckPerms, https://github.com/MilkBowl/Vault
- https://github.com/PaperMC/Paper/discussions/10561 (Paper Plugin Future Planning)
- Modrinth API: https://api.modrinth.com/v2/project/{slug} for commandapi, fancyholograms, fancynpcs, tab-was-taken, packetevents, placeholderapi, luckperms, decentholograms, znpcsplus, vaultunlocked, worldedit, fastasyncworldedit, skript, miniplaceholders, floodgate, viaversion; library ranking via https://api.modrinth.com/v2/search (top library-category plugins: common-network, worldguard, packetevents, multiverse-core, grimac, coreprotect, discordsrv, fancynpcs, nbtapi)
- https://cloud.incendo.org/ (platform and annotation summary), https://docs.papermc.io/paper/dev/getting-started/paper-plugins/

Secondary or unverified (marked U in the text):
- https://space-node.net/blog/folia-plugins-compatibility-guide-2026 (Folia compatibility blog; Citizens and WorldEdit claims)
- https://forums.papermc.io/threads/make-compatible-with-folia.938 and https://github.com/NEZNAMY/TAB/issues/919 (Folia migration notes)
- https://codeberg.org/LucasTHCR/paperstream-api (hotswap-oriented Gradle plugin; maturity unknown)
- Reddit r/admincraft and r/MinecraftPlugins, Paper Discord, SpigotMC and Hangar listing pages: **not reachable in this session**; all sentiment claims about them are not verified. Recommended follow-up: a manual read of the top 50 Hangar library pages and the Paper Discord `#plugin-dev` pinned threads.
