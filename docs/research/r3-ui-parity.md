# R3: UI parity against the best of the field

Base: `dev` at 08e5ed98. Read-only research, nothing built or run. Sculk side comes from reading
`sculk-inventory`, `sculk-dialogs`, `sculk-presentation(-packets)`, `sculk-scenes(-packets)`,
`sculk-npcs(-packets)`, `sculk-chat`, `sculk-text`, `sculk-floodgate`, `sculk-miniplaceholders`, the guides
and the q2 review. Competitor side comes from README, release pages, Paper docs and search results in
December 2026. Where a source did not load or I could not confirm a claim, it says "verify". Sentiment
("what users love or complain about") is mostly inferred from release notes, issue-tracker themes and
vendor pages; I found no independent review threads, so treat that column as informed opinion.

Not repeated here: everything in `q2-review-ui-world-packets.md` (thread-hop helper, entry-point shape,
packet engine caching, dialog global state, fakes for menus and dialogs, coroutine `ask`, pattern
layouts, `huds.default`, persistence of specs, chat whisper/ignore, `PlayerScope`). Where this report
builds on a q2 item it cites it as "q2 5.1" and adds only what is new. Since q2, `Menus(runtime)` and
`Huds(runtime, ...)` already take the runtime (`Menus.kt:40`, `Huds.kt:51`), so q2 1.2 is partly done.

## 1. What the field looks like now (December 2026)

| Library | Current | What people love | What people complain about |
| --- | --- | --- | --- |
| InvUI (xenondevs, now `NichtStudioCode/InvUI`) | 2.x line, one release range per Minecraft version (2.4.0 to 2.5.x for 26.3; 1.49 for 1.14 to 1.21.11); 2.0 needs Java 25; MIT | structure strings with ingredients, paged/scroll/tab GUIs, embedded inventories with pre-update events (restrict input by item type, per-slot max stack), windows for anvil, cartography, crafter, furnace, grindstone, merchant, smithing, stonecutter, brewer, animations, MiniMessage, `invui-kotlin` with an experimental reactive API | 2.0 broke the API (sealed/final classes, `ControlItem` replaced by `BoundItem`, new `Item.builder()`), a hard version-per-Minecraft split, and "no final 2.0.0 changelog" noise; Java 25 floor |
| triumph-gui | MIT; 295 commits, no releases listed on the repo page | tiny API, `Gui.paginated/scrolling/storage`, easy to learn | thin feature set, manual `update()`, no native window types (anvil/etc.), slow-moving |
| IF (stefvanschie) | 0.12.2, Unlicense, MC 1.16.5 to 26 | pane model, XML GUIs, anvil/furnace/beacon/etc. GUIs | XML plus panes feels heavy, pre-26 Paper needs mapping-namespace tweak, no Gradle `libraries:` loading, version-per-NMS adapters |
| SmartInvs | no live source found | provider-per-slot model | effectively abandoned; the idea ("inventory provider with `update` each tick") survives in InvUI animations |
| AnvilGUI (WesJD) | 1.10.13-SNAPSHOT, MIT | the default for "type a string"; no per-version code | shading breaks the wrappers, repo moved to `mvn.wesjd.net`, snapshot-only releases, one use case only |
| Paper Dialog API | since 1.21.7, still "experimental" in Javadoc | no NMS, inputs (bool, single option, text, number range), bodies (plain message, item), `customClick(callback, uses, lifetime)`, registry dialogs, config-phase dialogs | raw builders are verbose; no typed answer reading beyond `getFloat/getText`; `adventure-nbt` must be added by hand; `closeInventory()` as "dialog close" is hacky; Java players on 1.21.6+ only |
| Paper `MenuType` API | stable since 1.21.1 | typed views (`AnvilView`, etc.), `builder().title().build(player)` | per-type quirks (anvil result vs input slots), still need your own click policy |
| FastBoard | (not re-fetched) | one class, no deps | per-player manual `updateLines`, 1.13+ line limits, no Folia story, legacy strings |
| MegavexNetwork scoreboard-library | MIT, Paper/Spigot 1.7.10 to 26.3 | packet-level sidebars, teams visible per player, score display names and number formats (1.20.4+), Folia notes, per-locale `TranslatableComponent`s, ViaVersion-aware long lines | sidebars and team managers not thread-safe on Folia: you synchronise |
| TAB (NEZNAMY) | 6.2.1 (Bukkit/Fabric/NeoForge/Forge 26.3) | everything config-driven: header/footer, per-group and per-world layouts, display conditions, layout (fixed-slot player list), bossbar, scoreboard with toggles, belowname, playerlist objective, sorting, nested placeholders, MiniMessage with `<head_texture>`/`<mineskin>`, Bedrock fixes, a small API | not a library: configuration YAML, no code-first model; belowname broken by a Mojang change in 26.1; condition-parsing rewrites in 6.1.3 show how fragile the expression language is |
| MiniPlaceholders | 3.x (3.2.0 reported, Java 25, Minestom) | Adventure-native, audience (per-viewer) and global placeholders, tags not strings, PlaceholderAPI bridge | v3 changed how audience is passed; relational placeholders are thin |
| FancyHolograms | 2.10.1.192 (June 2026), 3.0.0 snapshots break the data format | display-entity holograms, in-game editor commands, per-player visibility, text/item/block, Folia | v3 snapshots cannot roll back to v2; "holograms disappear" bug class (2.10.1 fix) |
| FancyNpcs | 2.10.0 (Java 25, 26.1.2, drops 1.21 to 1.21.3) | skins from name/UUID/URL/file, any entity type, glow, equipment, an actions system (commands, messages, `need_item`), Citizens converter, Kite scripts | Java 25 split build; not a library API |
| DecentHolograms | Folia only via third-party fork | pages, animations, click actions, huge install base | no official Folia, legacy entity model |
| Citizens / ZNPCs | not re-fetched (no data found) | traits, pathing, huge ecosystem | heavy; pathfinding and traits are plugin features |
| Minecraft dialog plugins | FancyDialogs, DialogRules, SkDialogs | rules-accept on join (config phase), confirmation for dangerous actions, first-join welcome | feature plugins, not frameworks; nobody offers typed answers or Bedrock fallback |

Read-across: the GUI field is split between InvUI (feature-complete, now with Java 25 and a breaking 2.x)
and thin layers (triumph, IF). Dialogs are brand new and every plugin is hand-rolling them. HUD is split
between config plugins (TAB) and thin packet libraries (FastBoard, scoreboard-library). Nobody pairs a
coroutine-first model with locked-down click safety, which is the opening Sculk already holds.

## 2. Parity matrix

Importance: 5 = authors will call it a blocker, 1 = nice to have. "Sculk" is file:line on `dev` or "missing".

### Menus and windows

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Chest/hopper/dispenser menu with state and diffed redraw | InvUI (`notifyWindows`), Sculk is nicer | `MenuSpec.kt:15,369,425`; `Menus.kt:155` | 5 | done |
| Structure/pattern layouts | InvUI structure strings | missing (q2 5.1) | 5 | `pattern("#########", "#..a..#") { ch -> ... }` |
| Paged GUI | InvUI, triumph | `MenuSpec.kt:164,189` (`paginate`, `pager`) | 5 | done |
| Scroll GUI over live list | InvUI `ScrollGui` | `MenuSpec.kt:213,255`, stale-entry guard | 5 | done, better |
| Tab GUI | InvUI `TabGui` | `TabMenus.kt:177,213` with permission/visibility per tab | 4 | done |
| Input slots (player puts items in) | InvUI embedded `VirtualInventory` with pre-update events; triumph storage GUI | missing; `InteractionPolicy.kt:35-45` forbids every item entering the menu | 5 | `input(slot, accepts = { it.type == EMERALD }, max = 16) { items -> }` |
| Virtual / persistent inventories | InvUI `VirtualInventory` (serialisable) | missing | 3 | `val bank = VirtualInventory(54)`, `bank.toBytes()` |
| Anvil text prompt | AnvilGUI | `NativeViews.kt:36,94` with validation `check`, answered once | 5 | done |
| Anvil with items (result/inputs as a GUI) | InvUI anvil window, IF anvil GUI | missing; only the text prompt exists | 3 | `anvilMenu { left(...); right(...); result { } }` |
| Trade (merchant) menu | InvUI merchant window | `NativeViews.kt:118,167` | 3 | done |
| Cartography, grindstone, smithing, stonecutter, furnace, brewer, crafter, loom, enchanting windows | InvUI (all of them), IF (several) | missing; `MenuLayout` knows chest, hopper, dispenser (`MenuSpec.kt:15-37`); `PaperCapabilities.MENU_TYPES` exists (`PaperPlatform.kt:94`) | 3 | `menu(MenuLayout.of(MenuType.STONECUTTER)) { ... }` (buttons-as-recipes), at least stonecutter and smithing since they are good button grids |
| Player-inventory rendering (slots in the bottom inventory) | InvUI windows with both inventories | missing | 3 | `render { hotbar(...) ; inventory { } }` |
| Sign prompt | none (Sculk is ahead) | `SignPrompts.kt`, `Menus.kt:134` | 3 | done |
| Dupe-proof click policy | InvUI, partial | `InteractionPolicy.kt` plus MONITOR re-cancel | 5 | done, best in class |
| Click sounds, cooldown, confirm | triumph `setDefaultClickAction` only | missing (q2 5.1.4) | 3 | `slot(..) { sound(CLICK); cooldown(500.ms); confirm("Click again") }` |
| Navigation stack (back, breadcrumb) | none polished (everyone hand-rolls) | `MenuClick.open` only (`MenuSpec.kt:66`), dialogs have `backButton` (`DialogSpec.kt:452`) | 4 | `menus.push(player, menu, state)`, `back()`; `MenuSpec.parent` |
| Confirm / yes-no preset | none | missing; dialogs have it by shape | 4 | `menus.confirm(player, "Delete island?") { yes {} no {} }` |
| Ticking / animated items and menus | InvUI animations, SmartInvs `update(tick)` | missing in menus (HUD has `Update.Every`, `HudLayout.kt:22`; scenes have tracks) | 4 | `every(ticks = 10) { frame -> ... }`, `animated(listOf(a, b, c), every = 5)` |
| Opening animation | InvUI `Animation` (slot-by-slot reveal) | missing | 2 | `onOpen { reveal(Reveal.Spiral) }` |
| Auto-refresh on placeholder change | none | missing for menus; HUD does it by recorded dependency | 4 | `Update.OnChange` on menus (see section 4) |
| Menu from config file | DeluxeMenus (plugin) | missing | 4 | `menus.load(file)` to a `MenuSpec` with `Template`s and `ItemRef` |
| Bedrock fallback | none | `sculk-floodgate` detects only (`BedrockPlayers.kt:17-40`) | 4 | menu or dialog spec renders as a Cumulus form |
| Testing | none | tests use an internal `FakeServer` only (q2 3.4) | 4 | `FakeMenus` (q2) |

### Dialogs

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Inputs: text, toggle, number, choice | Paper API | `DialogSpec.kt:16-90`, plus `Amount` (money, `BigDecimal`), a Sculk extra | 5 | done |
| Typed validated answers | none (Paper gives raw `getFloat`) | `DialogResponse` (`DialogSpec.kt:107-150`) | 5 | done, ahead |
| Buttons: command, copy, link, show-next, back, suggest | Paper API | `DialogSpec.kt:424-508` | 5 | done |
| List dialogs, server links, registered dialogs | Paper | `DialogSpec.kt:496-508`, `RegisteredDialogs.kt` | 4 | done |
| Config-phase dialogs (rules accept before join) | Paper docs example, DialogRules plugin | via `Configuration.kt:49` in `sculk-connection` ("dialogs") | 4 | done (verify an accept-once helper) |
| Old-server fallback | none | `DialogSpec.kt:513`, `fallback { }` | 4 | done |
| Rules/consent flow as a one-liner | DialogRules, SkDialogs | missing | 3 | `connections.requireAccept(rules) { remember = 30.days }` |
| Suspend `ask` | none | missing (q2 5.1) | 5 | `val form = dialogs.ask(player, spec)` |
| Bedrock fallback | none | missing | 4 | Cumulus form from `DialogSpec` |
| Multi-step wizard with state | none (hand-rolled) | partial: `showButton(next)` chains but no carried state | 3 | `wizard<State> { step("name") {...}; step("price") {...} }` |
| Item bodies and rich text | Paper | `DialogSpec.kt:374` (`item`), `paragraph` `:368` | 3 | done |

### HUD, scoreboard, tab list

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Sidebar, action bar, boss bar, tab header/footer | TAB | `HudLayout.kt:48-119` | 5 | done |
| Recorded-dependency redraw | none | `HudLayout.kt:12-39` (`OnChange`), `HudEngine.kt` | 5 | done, ahead |
| Per-viewer lines | TAB, scoreboard-library | `HudBoards.kt:34` relational placeholders | 4 | done |
| Nametag prefix/suffix, belowname | TAB | `HudLayout.kt:106-119`, packets on Folia | 4 | done |
| Tab list entries (name, order, listed) per viewer | TAB | `ClientScreens.kt:27-50` | 4 | done |
| Fixed-slot tab layout (4x20 grid, heads) | TAB "layout" | missing | 3 | `tabGrid { slot(0, 0, head(player)) }` |
| Playerlist objective (ping/health numbers next to names) | TAB | missing | 2 | `playerListObjective { value(player) }` |
| Per-group, per-world, per-condition layouts | TAB | per-surface `showWhen` only (`HudLayout.kt:48`) | 4 | `huds.rules { world("nether") { sidebar(...) }; permission("vip") {...} }` priority-ordered |
| Auto-show on join, toggle command, persistence of the toggle | TAB (`/tab scoreboard toggle`) | missing (q2 5.2) | 4 | `huds.default(layout, showWhen) { toggle("sidebar") }` |
| Animated text (gradient/rainbow/frames) | TAB animations | missing; `sculk-text` has MiniMessage only | 3 | `<animate:frames=a,b,c:5>` tag or `Animated("..", every = 5)` |
| Sidebar line widths and number formats | scoreboard-library (score formats) | missing; `Sidebar(lines)` vararg strings (`HudLayout.kt:80`) | 3 | `sidebar { line("..") ; line("..", number = hidden) }`, uses `GlyphWidths` to align |
| Merge several plugins' sidebar contributions | none | partial: guide section "the sidebar and other plugins' boards" (`hud.mdx:122`) | 4 | `huds.contribute("economy", priority = 10) { lines }` |
| Per-locale translated components | scoreboard-library | `Text` + `Translations` (verify HUD uses viewer locale) | 3 | verify |
| Books: open with pages | none beyond Paper | `ClientScreens.kt:75-89` (`Books.open`) | 3 | done; lacks pagination and click pages |
| Toasts / advancement popups | none polished | `ClientScreens.kt:116-132` | 3 | done |
| Titles | everyone | `Huds.kt:141-163` | 3 | done |

### Holograms, NPCs, displays

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Text, item, block display nodes | FancyHolograms | `SceneSpec.kt:76-166` | 5 | done |
| Multi-line / stacked hologram helper | DecentHolograms (lines, pages) | missing; one `TextNode` with newlines | 3 | `hologram { line(..); line(item) }` stacks nodes |
| Pages / rotating content | DecentHolograms | missing | 3 | `pages(every = 3.seconds) { page { } }` using `SceneSpec.with` |
| Click actions | DecentHolograms, FancyNpcs | `InteractionNode` (`SceneSpec.kt:166`), `ClickGate.kt` | 4 | done, rate-limited |
| Animation (translate/scale/rotate) | none beyond interpolation | `SceneAnimation.kt:18` with `Track` and `Easing` | 4 | done, ahead |
| Per-viewer text | FancyHolograms (partial) | `perViewer`, `ViewerTexts.kt` | 4 | done |
| Follow an entity / anchor | FancyHolograms (no), Citizens (traits) | `Anchor.kt:11-40` follow with region hops | 4 | done, ahead |
| Persistence and in-game editing | FancyHolograms, DecentHolograms | missing (q2 5.3) | 5 | `@Serializable SceneSpec`, `scenes.store(file)` |
| Placeholder-driven refresh interval on a text node | FancyHolograms `update interval` | verify (no `Every` on `TextNode`; text re-rendered by `with`) | 4 | `text(id, "..", update = Update.OnChange)` reusing the HUD engine |
| NPC: player-type with skin, equipment, pose, look-at | FancyNpcs, Citizens | `NpcSpec.kt:121-165`, `Skin.kt:13`, `LookAt` `NpcSpec.kt:68` | 5 | done |
| NPC: any entity type | FancyNpcs (Type: Cow, Zombie...) | missing; player/mannequin only | 3 | `npc { type = EntityType.VILLAGER }` through packets |
| NPC: glow, scale, attributes, mirror viewer skin | FancyNpcs | glow/scale missing; `Skin.OfPlayer` fixed UUID | 3 | `Skin.Viewer` (per-viewer packets) |
| NPC action pipeline (commands, messages, sound, connect to server, delays, item requirements) | FancyNpcs actions, Citizens | handlers only (`NpcSpec.kt:245-255`) | 4 | `actions { message(..); delay(1.s); transfer("lobby"); requireItem(..) }` data-driven, serialisable |
| NPC pathing, traits | Citizens, ZNPCs | missing, out of scope (q2 5.3) | 2 | say so in docs |
| Convert from Citizens / DecentHolograms | FancyNpcs converter | missing | 3 | `sculk migrate citizens` in tooling |
| Mannequin on 1.21.9+ with packet fallback | none | `Npcs.kt:54-86` | 4 | done, ahead |

### Chat, books, prompts

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Formats, channels, filters, mentions, relay | VentureChat, ChatControl | `Chat.kt:29-110`, `ChatFilters.kt` | 4 | done |
| Click callbacks without commands | Paper `customClick` | `sculk-text` `CallbackRegistry`, `PaperClickCallbacks` | 5 | done |
| Ask for a line in chat (with timeout and cancel word) | Conversations API, many plugins | missing | 4 | `chatPrompt(player) { prompt("Name?"); timeout(30.s); cancelWord("cancel") }` |
| Pagination for lists (`/help`-style, clickable arrows) | ChatControl, hand-rolled everywhere | missing | 4 | `Pages.of(entries, perPage = 8).render(page) { entry -> ... }` with `GlyphWidths` |
| Whisper, reply, ignore | VentureChat | missing (q2 5.4) | 3 | q2 |
| Hover/click builders for items and commands | Adventure | `TextActions.kt` | 3 | done |
| Hard-coded English in `AntiSpam` | | `ChatFilters.kt:111` (q2 3.3) | 2 | q2 |

### Placeholders

| Feature | Best competitor | Sculk | Imp | API sketch |
| --- | --- | --- | --- | --- |
| Adventure-native audience placeholders | MiniPlaceholders | `sculk-miniplaceholders` bridge (`MiniPlaceholdersBridge.kt`, `ImportedTags.kt`) | 4 | done |
| Relational placeholders with bounded cache | none | `sculk-placeholders` (commit 059df380) | 4 | done, ahead |
| PlaceholderAPI bridge | PlaceholderAPI | `sculk-placeholderapi` | 4 | done |

## 3. Top 15 gaps, ranked

Ranking is value for authors times how soon they will notice, then effort. S/M/L effort; "add" means no
break. Items already named by q2 are marked and only extended.

1. **Item input slots in menus** (5, M, add). The most common request after buttons: deposit slots,
   auction listing, a sell menu, a crafting-style recipe editor. Sculk's policy closes every route in
   (`InteractionPolicy.kt:35-45`), and that is right as a default, but there is no opt-in lane, so
   authors fall back to hand-rolled listeners and lose the safety. InvUI's embedded inventories with
   pre-update events are the model. Sketch:

   ```kotlin
   val deposit = input(slot = 13, accepts = { it.type == Material.EMERALD }, max = 64) { change ->
       update { it.copy(offered = change.items) }   // change.reject(...) to refuse
   }
   onClose { state, player -> returnItems(player, deposit.items) }
   ```

   The policy needs exactly one extra verdict (`INPUT`) for a declared slot, with shift-click, number
   keys, double-click collect and drag all routed through the same `accepts` predicate and the item
   count re-validated after the tick, so the dupe-proof story (the product's best asset) stays intact.
   Returned-on-close is mandatory by default, so a crash or quit cannot eat items.
2. **Coroutine handlers and `ask`** (5, L, add; q2 5.1). Still zero `suspend`/`launch` in the UI modules.
   Extend q2 with a rule: `launch` inside a click handler is a child of the session scope and
   `update {}` hops back; cancellation exceptions must pass through (q2 3.3).
3. **Pattern layouts** (5, S, add; q2 5.1.2). InvUI's structure strings are the thing users quote when
   they pick it. Add `pattern` plus named ingredients, and a typed `Slots` helper for the border/inner
   regions (`inner`, `row(2)`, `column(0)`).
4. **One adaptive "ask" and "choose"** (5, M, add). A single call that picks the best surface the
   player and server can show, falling back down the chain: Paper dialog (1.21.7+), anvil prompt, sign
   prompt, chat prompt. Today an author writes the capability branches (`DialogSpec.kt:513` fallback, the
   anvil/sign split). Sketch:

   ```kotlin
   val name = prompts.text(player, "Island name") { check(::validName); maxLength = 24 }   // suspend
   val ok = prompts.confirm(player, "Delete island?") { danger = true }                    // suspend, Boolean?
   ```

   Chat prompt is the only missing rung (gap 9). No competitor has this; AnvilGUI covers one rung.
5. **Persistence and config binding for `SceneSpec`, `NpcSpec`, `MenuSpec`** (5, M to L, add; q2 5.3).
   Extend q2 to menus: a file format that maps to a menu, with state-bound placeholders and `ItemRef`,
   is the DeluxeMenus use case from the library side. This is what premium plugin authors (the Sculk
   audience) actually ship: server owners edit YAML. See innovation 3.
6. **HUD rules: per-world, per-permission, per-condition layouts with priority, auto-show and toggles**
   (4, M, add; q2 5.2 covers auto-show only). TAB's headline value is that rules compose without code.
   `showWhen` exists per surface, but there is no ordering, no group inheritance, no persisted toggle,
   no merge of two plugins' contributions. Sketch: `huds.rules { whenWorld("nether") {...}; whenPermission("vip", priority = 10) {...} }`,
   `huds.contribute(id, priority) { lines }` so several plugins fill one sidebar (nobody does this).
7. **Menu navigation stack and presets** (4, S, add). `back()` with a remembered stack, `confirm`,
   `pickOne`, `pickAmount` (a +/- amount selector everyone rewrites). Dialogs already have `backButton`;
   menus have nothing.
8. **Native windows beyond chest** (4, M, add). InvUI's windows are a selling point (anvil, stonecutter,
   smithing, cartography, grindstone, merchant, crafter...). The Paper `MenuType` builder is stable
   since 1.21.1 and Sculk already probes it (`PaperPlatform.kt:94`). Priority order by usefulness as
   button grids or special input: stonecutter (scrollable button list with a result slot), smithing and
   anvil (real item processing windows), then the rest. `Menus.prompt` and `Menus.trade` already use two
   types; generalise `MenuLayout` over `MenuType`. Items 1 and 8 together unlock "crafting station"
   plugins.
9. **Chat input prompt and chat pagination** (4, S). Two small modules-worth that every plugin rewrites:
   `chatPrompt` (timeout, cancel word, validate, mute other chat while waiting, restore on quit) and
   `Pages` for clickable list output using `GlyphWidths` (already in `sculk-text`). Feeds gap 4.
10. **Bedrock rendering of menus and dialogs** (4, M). `sculk-floodgate` only tells you who is Bedrock
    (`BedrockPlayers.kt:17-40`). A `DialogSpec` maps almost one to one onto Cumulus `CustomForm`
    (text, toggle, dropdown, slider, input) and a `MenuSpec` of buttons onto `SimpleForm`. Geyser
    dialog support is unconfirmed (my search found nothing), so verify before claiming the fallback is
    needed on current Geyser. Value: Bedrock players otherwise see broken chests on Floodgate servers.
11. **Menu ticking, animated items and auto-refresh on dependency change** (4, M, add). Menus that
    show live data (a timer, a balance, a queue) today need a scheduler and `refresh()`. Reuse the HUD's
    recorded-dependency idea so a menu redraws when a placeholder it read changes, plus `every(ticks)`
    and frame lists for items. InvUI animations and SmartInvs ticks are the baseline; dependency redraw
    would be a first.
12. **Scene content helpers: stacked lines, pages, per-node refresh** (4, S to M, add). FancyHolograms
    and DecentHolograms win on "I just want three lines and a rotating page". Provide `hologram { }`
    over `scene { }`, `pages(every)`, and `Update.OnChange` on a `TextNode` fed by the same engine as
    the HUD (verify what happens today when a placeholder inside a node's text changes).
13. **NPC action pipeline and Citizens/FancyNpcs conversion** (4, M, add). Handlers exist; FancyNpcs'
    value is data-driven actions that server owners edit (message, command, sound, delay, transfer,
    item requirement). A serialisable `Action` list that compiles to handlers, using
    `sculk-connection` for the transfer step. Add a `sculk migrate` tooling command for the two big
    formats (Citizens, FancyNpcs) since the Maven plugin/tooling already exist (M6).
14. **Fakes and golden tests for all UI** (4, M; q2 3.4). Raise to include `FakeMenus.click`,
    `FakeDialogs.press`, plus **render snapshots** (innovation 4).
15. **HUD text polish: animated text, sidebar builder with number formats and width alignment,
    fixed-slot tab layout** (3, M). TAB users expect animations and the 4x20 layout; scoreboard-library
    exposes score display names and number formats (1.20.4+). Cheap to add on top of the packet
    boards that already exist (`PacketBoards.kt`, `BoardEngine.kt`); Paper-only players still get the
    plain sidebar.

Close behind (importance 3): per-viewer NPC skin and entity types, click sound/cooldown helpers,
virtual inventories that serialise, opening animations, wizard flows for dialogs, consent flow helper.

## 4. Ideas no competitor has

1. **Surface-adaptive prompts** (gap 4). One `ask`/`choose`/`confirm` that resolves to dialog, anvil,
   sign, chat or Bedrock form by capability and viewer. Authors state intent; Sculk picks the surface.
   Built entirely from parts that exist, plus the chat prompt.
2. **One spec, many renderers.** A neutral `Form` (fields, buttons, text) that renders as a Paper
   dialog, a chest menu, a Bedrock form or a book. `DialogSpec` is already the richest of these; the
   conversion goes from it outward. Config-phase "rules accept" then works on every client.
3. **Menus as data plus code.** `menus.load(file)` returns a `MenuSpec` where layout, icons, titles and
   actions come from YAML (`ItemRef`, `Template`, click actions as named handlers the plugin
   registers), and a Kotlin `render {}` block can still draw dynamic parts. Server owners edit,
   authors keep type safety. DeluxeMenus is a plugin; nobody ships it as a typed library.
4. **Render snapshots.** `FakeMenus.render(spec, state)` returns a text grid and, in the docs build, a
   Minecraft-style PNG. Use them as golden files in tests and as live previews in the docs site
   (the custom Astro stack in `docs/` can embed generated images). Authors get visual regression tests
   for GUIs; no competitor has a test story at all.
5. **Dependency-driven menus.** Reuse the HUD's recorded-dependency engine so menu icons and titles
   redraw only when a placeholder they read changes (gap 11). Cuts redraw cost and removes manual
   `refresh()` calls.
6. **Layered HUD arbitration.** A shared registry where several plugins contribute sidebar sections,
   boss bars and action bar text with priorities and a visible owner, so two Sculk plugins never fight
   over the sidebar (`huds.contribute`). TAB takes over the whole surface; scoreboard-library leaves it
   to you.
7. **Safe item input as a product feature.** Publish the fuzz harness behind `InteractionPolicy` as
   `MenuFuzz` in the testkit: random click/drag/shift/number-key sequences against an author's menu with
   an item-conservation invariant. "Your menu cannot dupe" becomes checkable by every author.
8. **Two-step destructive clicks.** `slot(..) { confirm(2.seconds) }`: first click turns the icon into a
   "click again" state, second inside the window runs the handler. Trivial, but nobody ships it and
   every shop and delete menu wants it.
9. **Cutscene timeline.** Scenes already animate transforms with `Track`/`Easing`. A `Timeline` that
   cues a scene track, a title, a sound and an NPC action on one clock gives quest and tutorial
   authors a cutscene API from parts that exist (`sculk-effects`, `sculk-scenes`, `sculk-presentation`).
10. **Pack-aware menu backgrounds.** `Glyphs` already carries a `shiftFont` (`Glyphs.kt:61`) and
    `sculk-resourcepack` knows pack contents. A `background(glyph)` on a menu that applies the
    negative-space shift and falls back to a plain title when the pack is not loaded (resource pack
    status) gives ItemsAdder-style custom GUIs without an ItemsAdder dependency.
11. **Viewer-aware language everywhere.** Verify and then promise that menus, dialogs, HUD lines and
    NPC text render with the viewer's locale through `Text` + `Translations`; scoreboard-library does it
    only for sidebars.

## 5. What Sculk already does better

- **Click safety.** `InteractionPolicy.kt` closes shift-click, double-click collect, number keys,
  offhand key and cross-inventory drags, re-cancels at MONITOR, and has double-click protection.
  InvUI and triumph make you opt into most of this.
- **State-driven, diffed rendering** (`MenuSpec.kt:428` `diff`), with `scroll` that refuses a stale
  entry (`MenuSpec.kt:213-250`). InvUI needs `notifyWindows()`; triumph needs `update()`.
- **HUD that redraws by recorded dependency** (`HudLayout.kt:12-39`) with per-surface conditions and
  packet fallbacks on Folia. FastBoard is manual; TAB is config only.
- **Typed, validated dialog answers** with `Amount` as a `BigDecimal` money input and a fallback for
  1.21.4 (`DialogSpec.kt:62-150, 513`). Paper hands you raw floats and strings.
- **Folia and Canvas first.** Every surface states its execution context; anchors follow entities
  across regions (`Anchor.kt`); presentation modules have packet twins. FancyHolograms and DecentHolograms
  document Folia support unevenly; FastBoard and scoreboard-library leave synchronisation to you.
- **Scenes as immutable specs with diffed updates, interpolation and `Track` animations**
  (`SceneAnimation.kt`) and per-viewer text with a clean refusal when it cannot be honoured.
- **Mannequin-based NPCs with a packet fallback** (`Npcs.kt:54-86`): no entity-type NMS to maintain.
- **One refusal vocabulary** (`UnsupportedCapability`, `SculkResult`) across modules.
- **Everything ends with its scope**: no stray listeners after plugin disable (modulo q2 3.1).
- **Chat that is signed-message safe**, with per-viewer formats and an actual relay seam.
- **Licence and sellability.** All Sculk UI code is first party; InvUI, triumph and AnvilGUI are MIT, IF is
  Unlicense, scoreboard-library is MIT, so nothing here forces a proprietary product to take a copyleft
  dependency. FancyHolograms/FancyNpcs/TAB are plugins, not libraries; their licences were not checked
  and none should be bundled or depended on (verify before any interop beyond reading).

## 6. Risks and verify list

- InvUI 2.x requires Java 25 and ties each release to a Minecraft version; users on mixed servers
  complain, and Sculk's `-Xjdk-release=21` bytecode (CLAUDE.md) is a genuine advantage to state in docs.
- I could not read InvUI's docs site (host did not resolve) or its Kotlin reactive API, so "reactive
  API" claims are from release notes. Read it before designing gap 11.
- Geyser/Floodgate dialog behaviour is unconfirmed; do not build the Bedrock dialog fallback until a
  Bedrock client has been tried against a plain `Dialog` first.
- Whether a `TextNode` re-renders when a placeholder inside it changes, and whether HUD lines honour
  the viewer's locale, were not confirmed by reading code; marked "verify" in the matrix.
- Paper's Dialog API is still marked experimental in Javadoc; `sculk-dialogs` adapters isolate it
  (`PaperDialogAdapter.kt`), which is the right place for any future break.
- Citizens, ZNPCs and SmartInvs yielded no usable data from search; the matrix rows for them are
  background knowledge, not freshly confirmed.

## Sources

- InvUI repository and README: https://github.com/NichtStudioCode/InvUI (release notes via mirrors; no
  official 2.0.0 changelog found)
- triumph-gui: https://github.com/TriumphTeam/triumph-gui
- IF: https://github.com/stefvanschie/IF
- AnvilGUI: https://github.com/WesJD/AnvilGUI
- Paper Dialog API: https://docs.papermc.io/paper/dev/dialogs/
- Paper MenuType API: https://docs.papermc.io/paper/dev/menu-type-api/
- TAB releases: https://github.com/NEZNAMY/TAB/releases
- scoreboard-library: https://github.com/MegavexNetwork/scoreboard-library
- MiniPlaceholders docs: https://miniplaceholders.github.io/docs/user-guide/Placeholders
- FancyNpcs and FancyHolograms release notes: Modrinth and Hangar pages for each project
- Dialog plugins: DialogRules, SkDialogs, FancyDialogs (Modrinth)
