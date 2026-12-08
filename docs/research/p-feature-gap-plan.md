# Feature gap plan (2026-12-08)

Synthesis of `o1`–`o6` (feature research) with `o7` (exploit classes). Each workstream owns a disjoint set of modules so
workstreams can run in parallel; order is priority. Ratings and evidence live in the source documents; claims marked
UNVERIFIED there stay unverified until a workstream proves them against a real server.

Corrections to the research: `o3` item 9 is wrong — `sculk-nexo`, `sculk-itemsadder`, `sculk-oraxen` and `sculk-craftengine`
exist (M5). Verified in code on 2026-12-08: no chat handling anywhere; `Recipes.kt` uses `PotionMix`/`potionBrewer`
(deprecated for removal in 26.3); `Teleport.kt:71` relies on `RETAIN_PASSENGERS` (a no-op since 1.21.10); no transfer,
cookie or server-link API.

## Before any feature: exploit hardening

The audit fixes (dupes, force-op, crashes; `o7` design rules R1–R17) land first and own `sculk-inventory`, `sculk-data`,
`sculk-commands*`, `sculk-dialogs` click routing and the packet click guards while they run. The `integration-tests/exploits`
suite (raw serverbound packets from the test client, a global item-conservation check) gates every later workstream that
touches those modules.

## Workstreams

| # | Workstream | Modules | Source | Contents |
| --- | --- | --- | --- | --- |
| W1 | Items: full component coverage | `sculk-items` | o3 1–4, o2 4 | consumable, food, use cooldown/remainder, equippable (incl. vanilla `model` reuse), tool rules, attribute modifiers, death protection, damage resistance, repairable, enchantable, profile heads, potion contents, books, container/bundle, tooltip style and full `TooltipDisplay`, a typed raw `component(type, value)` escape hatch, `ItemSpec.from(stack)` read side; 1.21.4 renames (`ShownInTooltip`, `SWING_ANIMATION`→`ATTACK_ANIMATION`, `MAP_COLOR`). **Done 2026-12-08** (ADR-0053): all of these plus custom name, glider, charged projectiles, writable books and `ItemComponents`; proven by `integration-tests/items` on Paper 1.21.4, 1.21.11 and 26.3 |
| W2 | Chat | new `sculk-chat`, `sculk-text` | o1 1–2, o2 1 | `ChatRenderer`-based formats per viewer, channels, mentions with sound/highlight, filters and moderation hooks, signed-message deletion; `TextActions` click/hover helpers with scope-owned callbacks (Adventure 4 and 5). **Done 2026-12-08** (ADR-0054): `sculk-chat` and `TextActions`/`ClickCallbacks` in `sculk-text`; proven by `integration-tests/chat` on Paper 1.21.4, 26.3 and Folia 26.3; signed-message deletion unverified with a real signing client |
| W3 | Connection | new `sculk-connection` (Paper), `sculk-velocity` | o2 2–3, o6 6, o1 9 | login gate replacing `PlayerLoginEvent`, configuration-phase steps, spawn location, cookies, transfers (26.4 properties), server links, client info and brand, server-list/MOTD rendering; Velocity routing, kicks, transfers, cookies, MOTD and Velocity fakes. **Done 2026-12-08** (ADR-0055): `sculk-connection`, `-paper` and `-velocity` with fakes in `sculk-testkit`; proven by `integration-tests/connection` on Paper 1.21.4 and 26.3 and by `verifyVelocity` on Velocity 4.3.1; 26.4 transfer properties wait for stable artifacts |
| W4 | Dialogs and UI completion | `sculk-dialogs`, `sculk-presentation` | o1 3–4, 7–8 | `dialog_list`, `server_links`, item body, pause/after-action/external title, `open_url`/`copy_to_clipboard`/`show_dialog` with a back-stack; tab list entries (names, order, listed per viewer); toasts; sign input prompt and books. **Done 2026-12-08** (ADR-0056): all of these; per-viewer list names and toasts through `sculk-presentation-packets` over PacketEvents; the sign prompt in `sculk-inventory`, refused on 1.21.4; proven with real clients by `integration-tests/dialogs`, `menus`, `hud` and `packets` on Paper 26.3 and 1.21.4, and Folia 26.3 for menus and hud |
| W5 | Registry content | `sculk-registry`, `sculk-recipes` | o3 5–6, 8, o2 5–7, 9 | typed specs for enchantments, damage types, jukebox songs, instruments, trims; tag registration through `LifecycleEvents.TAGS`; loot tables; advancements; brewing moved to data-driven `BrewingRecipe` with the 1.21.4 path kept; custom-ingredient guards. **Done 2026-12-08** (ADR-0057): typed specs and `registerTags` in `sculk-registry`, new `sculk-loot` and `sculk-advancements`, brewing and forgeable-ingredient guard in `sculk-recipes`; proven by `integration-tests/registry` and `integration-tests/recipes` on Paper 1.21.4, 1.21.11 (registry), 26.3 and Folia 26.3. Mob variants have no spec (use `composeRegistry`); loot tables have no writable registry, so datapacks |
| W6 | Entities and world | `sculk-entity`, `sculk-world`, `sculk-scenes`, `sculk-effects` | o4 1–9, o2 10 | riding, seats and passengers (replace `RETAIN_PASSENGERS`), damage sources and kill credit, scope-owned attribute modifiers, block entities in batches, entity variants/poses/leashes, display shadow/glow/teleport duration, typed particle options, entity-following sound, game events and vibrations. **Done 2026-12-08** (no ADR): seats, mount/stack/dismount, passengers carried by remounting on every platform, `Damage` and `damageInfo`, `Entities.modify`, block entity edits in batches, `emitGameEvent`/`onGameEvent`/`onVibration`, variants, poses, leashes, display shadow and glow (teleport duration was already `teleportTicks`), trail/vibration/shriek/sculk charge particle data; proven with a real client by `integration-tests/entity`, `world`, `scenes` and `effects` on Paper 26.3, 1.21.4 and Folia 26.3 |
| W7 | Pack builder | `sculk-resourcepack`, then `sculk-gradle-plugin` | o6 3–5, o3 7, o1 5 | item model definitions, atlases, fonts and a `<glyph>`/`<shift>` registry in `sculk-text`, equipment models, sounds, language files, validator rules for 26.x, generated `PackFormatTable`; starts after the Gradle plugin step 3 merges. **Done 2026-12-08** (ADR-0059): new neutral `sculk-resourcepack-model` (typed item model definitions, models, textures, atlases, fonts, equipment, sounds, language files, `PackBuilder`, `PackMerger` with conflict reports, `PackRules` PR001 to PR014, `PackFormatTable` from data with 26.4 as 104.0 not anchored), `Glyphs` with `<glyph>`/`<shift>` in `sculk-text`, `glyph(...)` and `shiftFont` in `sculk { resourcePack }` with `Assets.GlyphTags` and a glyph manifest in the jar; a built pack served, downloaded and reported loaded by the test client on Paper 1.21.4 and 26.3 (`integration-tests/resourcepacks`). Not done: a typed Gradle DSL for item models, sounds and equipment (authors write the JSON or build packs in code), Velocity-side merging, shader rules beyond the overlay warning |
| W8 | Developer experience | tooling, docs | o5 1–4, 9–10 | project generator (M6), migration guides from ACF/Cloud/Lamp/CommandAPI/InvUI/IF/FastBoard/Configurate/FoliaLib, opt-in metrics and update checker, Hangar/Modrinth publishing, InvUI-style tab and scroll menus. **In progress (2026-12-08, ADR-0060):** generator done for Gradle (`sculkInit`, four templates proved by `verifyGeneratedProjects`; Maven template open), Modrinth and Hangar publishing done, `sculk-updates` done, metrics documented as bStats shaded by the author (no module, no dependency); migration guides and tab and scroll menus not started |

Later or skipped: Bedrock forms (needs the Floodgate API licence check), annotation commands (`sculk-codegen-*`, already
planned), operator commands for holograms and NPCs, Leaf parallel world ticking (best effort, boot-tested only until a
threading run), `unnamed/creative` as a dependency (skip: no release since 2024-07).

## 26.4

Minecraft 26.4 releases on 2026-12-08. Paper is at `26.4-rc-2`, Velocity 26.4 support is in `4.3.2-SNAPSHOT` (build 54),
Folia and Canvas have no 26.4 build. When stable artifacts exist: `scanPaperApi`, pack format 104 / data pack 129, the
Paper config file merge (#14304) against the threading tests and the Doctor, the Velocity login rework, then the
Velocity suite.
