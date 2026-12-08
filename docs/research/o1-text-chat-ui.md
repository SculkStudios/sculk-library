# O1. Text, chat and UI: what Minecraft, Adventure and Paper offer, and what Sculk still lacks

Research date 2026-12-08. Scope: `sculk-text`, `sculk-placeholders`, `sculk-dialogs`, `sculk-presentation`, `sculk-inventory` (anvil), `sculk-scenes` (text displays). Anything not confirmed from a primary source is marked **UNVERIFIED**. Gap ratings: MUST (a mainstream plugin cannot be built well without it), SHOULD (frequently needed, cheap to do right), NICE (polish), SKIP (not worth owning). Known material in `b-paper-capability-map.md`, `e2-...`, `k-m5-upstreams.md` is not repeated except where it changes a rating.

## 0. What Sculk has today (read from source)

- `sculk-text`: `Text.render` (trusted templates, values as unparsed or component placeholders), `Theme` (`ThemeStyle.Solid` hex plus decorations, `Gradient`), translations on Adventure's `GlobalTranslator` with CLDR plurals (ADR-0024), `GlyphWidths` (width, wrap, centre), `Text.supportsObjects` and `<sprite>`/`<head>` stripped to nothing where Adventure has no `ObjectComponent` (`Text.kt`, `ObjectTagsTest.kt`).
- `sculk-dialogs`: `DialogSpec` = title, plain-text body, inputs (Text, Toggle, Number, Amount, Choice), 1/2/n buttons mapped to notice/confirmation/multiAction (`PaperDialogAdapter.kt:121-123`), `canCloseWithEscape`, explicit `fallback`, registered dialogs with `PAUSE_SCREEN` and `QUICK_ACTIONS` placements (`RegisteredDialogs.kt`).
- `sculk-presentation`: `Surface` = ActionBar, Bar (boss bar: color, overlay, progress), TabList (header, footer only), Sidebar (blank/fixed number format, `Huds.kt:379,549`), Nametag, BelowName, plus `Huds.title`.
- `sculk-inventory`: anvil text prompts (`Menus.kt:59`). `sculk-scenes`: text display nodes (hologram role).
- Confirmed absent by grep over `sculk-*/src/main`: any use of `AsyncChatEvent`/`ChatRenderer`/`SignedMessage`, `ClickEvent`/`HoverEvent`/`ClickCallback`, `openSign`/`openVirtualSign`/`sendSignChange`, `openBook`, `ShadowColor`, toasts, player-list order/listed, `ServerLinks`, MOTD handling.

## 1. Feature table

Versions: MC = Minecraft Java; "Paper" = first Paper line with API; Adv = Adventure.

| Feature | Added (MC / Paper / Adv) | Sculk today | Gap | Reason |
| --- | --- | --- | --- | --- |
| Chat formatting (`AsyncChatEvent`, `ChatRenderer`, per-viewer render) | Paper 1.19+, all anchors | none | MUST | Chat formatting is the single most common text plugin; Sculk has no chat module |
| Signed chat: keep signatures, `deleteMessage`, system vs player messages | MC 1.19.1 (22w24a to RC3); Adv 5 removed `Identity` `sendMessage` overloads, `MessageType` | none | MUST | Wrong rendering breaks "Not Secure" and message deletion; fold into chat module |
| Chat type registry / vanilla chat renderer | MC 1.19 (22w18a); Paper PR #12592 "Vanilla Chat Rendering API" CLOSED | none | SKIP | No Paper API; `ChatRenderer` is the supported route |
| Click events typed (open_url, run_command, suggest, copy, change_page, custom, show_dialog) | MC 1.21.5 (rename, 25w02a), 1.21.6 (`custom`, `show_dialog`); Adv 4.22 / Paper 1.21.7; Adv 5 typed `ClickEvent`, `value()` to `payload()` (Paper 26.2) | MiniMessage pass-through only | MUST | Adv 4/5 binary split is a compile trap; plugins need one safe helper including callbacks |
| `ClickCallback` (run code on click, uses, lifetime) | Adv 4.13 | none | MUST | Callback leaks are a known Paper issue (#13236); Sculk should own lifetimes via `ResourceScope` |
| Hover events (`show_text`, `show_item` with components, `show_entity`) | MC 1.21.5 (25w02a/03a restructure) | MiniMessage pass-through | SHOULD | Part of the same helper; legacy NBT hover restored in MiniMessage 5.1.0 |
| Object components: atlas sprite, player head | MC 1.21.9 (25w32a-35a); Adv 4.25.0 (sprite/head tags); Paper 1.21.11 ships Adv 4.26.1 | `<sprite>`, `<head>` via MiniMessage; stripped on 1.21.4 (`Text.kt`) | SHOULD | Works but untyped; no `fallback` (MC 26.1 pre1), no atlas constants, no `ofNames` safety, head names validated only from Adv 5.1.0 |
| Object `fallback` field | MC 26.1 (pre1); player-head objects replaced in MOTD | none | SHOULD | Needed for logs, narration, MOTD; add to typed builder |
| Shadow colour (`shadow_color`) | MC 1.21.4 (24w44a); MiniMessage `<shadow:color[:alpha]>` (Adv version **UNVERIFIED**) | pass-through only; `ThemeStyle` cannot carry it | SHOULD | Cheap, visible premium effect; native on the floor; add to `ThemeStyle` |
| `font` component, custom font | MC 1.16 (20w17a) | pass-through; `GlyphWidths` from packs (`sculk-resourcepack`) | SHOULD | No named glyph or shift registry; see Glyphs below |
| Font images / glyph icons (Nexo, ItemsAdder, Oraxen style), negative-space shifts | pack-level, MC 1.16+ | `GlyphWidths` only; item providers exist but expose no glyphs (**UNVERIFIED**) | SHOULD | High demand (custom GUI titles, HUD icons); needs `<glyph:name>` and `<shift:n>` |
| Dialog types: notice, confirmation, multi_action | MC 1.21.6; Paper API 1.21.7 | done | covered | `PaperDialogAdapter.kt` |
| Dialog types: `dialog_list`, `server_links` | MC 1.21.6; Paper `DialogType.dialogList/serverLinks` | none | MUST | Menus of dialogs and the server-links screen are core UX; link back-navigation too |
| Dialog body `item`, body widths | MC 1.21.6; Paper `DialogBody.item` | plain text only | MUST | Item previews are the headline body type; guard Paper #13555 (item body crash) |
| Dialog base: `pause`, `after_action` (close/none/wait_for_response), `external_title` | MC 1.21.6 pre1 | only `canCloseWithEscape` | SHOULD | `wait_for_response` and non-pausing dialogs enable HUD-like dialogs and multi-step flows |
| Dialog actions: `open_url`, `copy_to_clipboard`, `show_dialog`, `suggest_command`, static `run_command` | MC 1.21.6 | only custom-click callbacks | SHOULD | Link and copy buttons are common; `show_dialog` gives wizards |
| Dialog dynamic commands (macro template) | MC 1.21.6; Paper issue #14212 (command longer than chat limit disconnects) | not used (callbacks) | SKIP | Callbacks avoid macro injection and the length bug; keep it that way |
| Dialog number range slider (`label_format`, step, width) | MC 1.21.6 | `DialogInput.Number`/`Amount` (check label format and width) **UNVERIFIED** | SHOULD | Confirm `labelFormat`, `width` are exposed |
| Per-player quick-actions and pause-menu dialogs | Paper PR #13917 (open, "likelihood slim" per author) | registered once at bootstrap | NICE | Not mergeable yet; revisit if merged |
| Dialog in configuration phase (blocking confirm) | Paper 1.21.7, `AsyncPlayerConnectionConfigureEvent` | none | NICE | Rules or consent screens; needs future-based await in `sculk-dialogs` |
| Dialog email-input warning | MC 26.4 snapshot | n/a | SKIP | Client-only; no server impact |
| `menu.custom_options` / `menu.custom_screen_info` resource keys protected | MC 26.4 (resource pack 104.0) | `PAUSE_SCREEN` placement | NICE | Do not rely on packs overriding those translation keys; use `external_title` |
| Server links | MC 1.21 (1.20.5 feature); Paper `ServerLinks` | none | SHOULD | One-line config for pause-screen links; pairs with `server_links` dialog |
| Titles, subtitle, times | all | `Huds.title` | covered | |
| Action bar | all | `Surface.ActionBar` | covered | No layering of several writers (NICE) |
| Boss bars: colour, overlay, progress | all | `Surface.Bar` | covered | Adv 5 removed `percent`; Sculk already uses progress |
| Boss bar flags (darken sky, play music, fog) | `BossBar.Flag` all | not exposed | NICE | Trivial add to `Surface.Bar` |
| Tab list header/footer | all | `Surface.TabList` | covered | |
| Tab list names, list order, listed/unlisted per viewer | MC 1.21.2 list order; Paper `playerListName`, `getPlayerListOrder`, `listPlayer/unlistPlayer` (setter and exact version **UNVERIFIED**) | none | SHOULD | Core of TAB-style plugins; per-viewer via placeholders |
| Tab list hat layer / skin parts | `ClientOption.SKIN_PARTS` | none | NICE | API surface for forcing hat **UNVERIFIED** |
| Scoreboard number format blank/fixed | MC 1.20.3; Paper 1.20.3+ | blank, fixed | covered | `Huds.kt:379,549` |
| Scoreboard number format `styled`, per-entry display name | MC 1.20.3 (23w46a) | not used | NICE | Styled numbers (colour, bold) for sidebars |
| `below_name_distance`, tab score hidden when no objective | MC 26.2 snapshots | n/a | NICE | Mention in docs; datapack/gamerule side |
| Sidebar team slots (`sidebar.team.<color>`) | MC 1.13 | none | SKIP | Per-viewer sidebars cover it |
| Toasts (advancement-based, custom icon/frame/title) | vanilla advancement toast | none; Paper has no toast API | SHOULD | Very common "achievement popup" feature; implement via packets or temporary advancement (**UNVERIFIED** safest path) |
| Books: open written book, BookLike | `Audience.openBook` all; Adv 5.0.0 `BookLike`; Paper 26.2 `BookMeta` no longer extends `Book` | none | SHOULD | Rules/tutorial books; the Adv 5 break justifies a helper |
| Signs: edit by player (`openVirtualSign(Position, Side)`), fake text (`sendSignChange`), both sides, glowing, waxed | MC 1.20 two-sided; Paper API names from javadoc 26.3 (version added **UNVERIFIED**) | none (anvil only) | SHOULD | Sign input is the classic number/text prompt; sign component bugs (#10643, #9121) need tests |
| Sign click events no longer run by default | MC 26.3 snapshot 4 (`allow_op_features`) | n/a | NICE | Warn in docs if Sculk writes clickable sign text |
| Sign text as item components `sign_text_front/back` | MC 26.3 | none | NICE | Tooltip shows sign text; Paper accessor **UNVERIFIED** |
| Tooltip `split_lines` field | MC 26.4 (`tooltip_display`) | none | NICE | Opt out of wrapping for lore; Paper component **UNVERIFIED** |
| Selector, score, nbt, keybind components | MC 1.8-1.20.3; MiniMessage tags Adv 4.11/4.13 | pass-through | SKIP | Server-resolved; keep templates trusted only (see security) |
| Insertion | MC 1.8; `<insert>` | pass-through | SKIP | |
| Translatable fallback (`lang_or`) | MC 1.19.4 | pass-through | SKIP | Works through `GlobalTranslator`; Paper docs say it is not applied to items, verify `sculk-items` |
| Server-side translations | Adv `GlobalTranslator`, Adv 5 `TranslationStore` | done, ADR-0024 | covered | |
| MiniMessage presets, `MiniMessageContext`, tag type hints, gradient colour space | Adv 5.0.0 presets; PRs #1437, #1444, #1434 open | none | SKIP | 5.x only or unmerged; Sculk compiles against 4.20 and 5.2 |
| Pride, transition, rainbow, gradient tags | Adv 4.18 (pride) | pass-through, `Gradient` style | covered | |
| MOTD / server list ping | Paper events; object heads banned in MOTD, depth limit 16 (MC 26.1) | none | SHOULD | MOTD plugins are popular; reuse `GlyphWidths.centre` |
| Chat tab-completion injection | Paper `addCustomChatCompletions` | none | NICE | Mentions, emoji names |
| Hologram text displays | MC 1.19.4 | `sculk-scenes` text nodes | covered | Check parity: background, shadow, see-through, line width, sprite/head |
| Code of conduct event | MC 1.21.9; Paper 26.2 | not in this area | SKIP | Handled elsewhere |
| Chat drafts, Friends toasts, reporting redesign | MC 1.21.9, 26.2, 26.4 | n/a | SKIP | Client features |
| Text shaders `core/text`, `IS_GUI` defines | MC 26.2 (replaces `rendertype_text`) | `sculk-resourcepack` ships packs, not shaders | NICE | Pack authors using custom text shaders need updating; document only |

## 2. Proposed API sketches (MUST and SHOULD)

Style: explicit constructors and functions, `SculkResult` for fallible calls, values only as placeholders, templates trusted. Names are proposals.

### 2.1 Chat (MUST): new `sculk-chat` (Paper-bound; depends on text, placeholders, events, permissions)

```kotlin
@SculkExperimental
public class ChatFormat(
    public val template: String,                 // "<muted>[<rank>]</muted> <name><primary>:</primary> <message>"
    public val placeholders: PlaceholderRegistry,
)

public class Chat(plugin: Plugin, text: Text = Text()) {
    public fun format(id: String, format: ChatFormat, audience: ChatAudience = ChatAudience.Everyone): ChatHandle
    public fun channel(name: String, permission: PermissionKey, format: ChatFormat, range: ChatRange = ChatRange.Global): ChatChannel
    public fun mentions(resolver: (String) -> Player?, style: String = "mention"): MentionPolicy
    public fun filter(rule: ChatFilter): ChatHandle
    public fun delete(player: Player, message: SignedMessage.Signature)   // wraps Audience.deleteMessage
}
```

Rules: render inside `ChatRenderer` so the message `Component` and signature survive; player text enters as an unparsed placeholder (`<message>`) unless the sender holds a `ChatPermissions.FORMAT` permission, then only an allow-list of MiniMessage tags (colour, decoration, click only for `open_url` with https). Rendering runs on Paper's async chat thread, so placeholders must be the cached async-safe kind; per-viewer render uses `ChatRenderer.viewerUnaware` when no relational placeholder is present (Paper issue #13738 shows signed messages have no chat type format in the console: test console output explicitly). Testkit: `FakeChat` that feeds a message through the renderer.

### 2.2 Text events (MUST): `sculk-text` (`studio.sculk.text.event`), platform-neutral over Adventure

```kotlin
public object TextActions {
    public fun openUrl(url: String): TextAction                 // https/http only, checked
    public fun copy(value: String): TextAction
    public fun suggest(command: String): TextAction
    public fun run(command: String): TextAction                 // template-authored only, never from values
    public fun showDialog(key: Key): TextAction                 // MC 1.21.6+, Unavailable below
    public fun callback(options: CallbackOptions = CallbackOptions(uses = 1, lifetime = 5.minutes), run: (Audience) -> Unit): TextAction
    public fun custom(key: Key, payload: CompoundBinaryTag? = null): TextAction
}
public fun Component.onClick(action: TextAction): Component
public fun Component.onHover(hover: TextHover): Component       // TextHover.text(...), item(...), entity(...)
```

Implementation hides `ClickEvent.Action` (Adv 4 enum vs Adv 5 typed interface) behind factory calls; callbacks bind to a `ResourceScope` so they end with the plugin (answers Paper #13236). Also register a MiniMessage tag `<action:name>` resolved from a map so templates in configuration can reference code callbacks by name without values entering the template. Where a click kind is missing on the server (`showDialog` below 1.21.7), the action returns `UnsupportedCapability` at build time rather than producing a dead link.

### 2.3 Dialog parity (MUST for types/body, SHOULD for the rest): `sculk-dialogs`

```kotlin
dialog("<primary>Pick a kit") {
    afterAction = DialogAfter.WaitForResponse        // close | none | waitForResponse
    pause = false
    externalTitle = "<primary>Kits"
    itemBody(item, description = "<muted>Preview", width = 24, height = 24, showTooltip = true)
    body("Choose one.")
    linkButton("Open the wiki", url = "https://example.net/wiki")      // open_url
    copyButton("Copy IP", value = "play.example.net")                    // copy_to_clipboard
    dialogButton("Next", dialogKey)                                      // show_dialog, with back-stack
    serverLinks(columns = 2, buttonWidth = 150, exit = button("Back"))   // type serverLinks
}
public fun dialogList(title: String, dialogs: List<Key>, columns: Int = 2, exit: DialogButton? = null): DialogSpec
```

Notes: keep callbacks (not macro commands) for submitted values. Add a `DialogStack` so `showDialog` buttons pop back to the previous dialog (`Audience.closeDialog` returns to the previous screen per Paper docs; Paper #13708 shows it fails after `open_url` in configuration, so test that). Bound command-length input before any macro use. Tested with a real client as today. Fallback remains explicit.

### 2.4 Glyphs and shifts (SHOULD): `sculk-text`, fed by `sculk-resourcepack` and item providers

```kotlin
public class Glyphs { 
    public fun register(name: String, glyph: Glyph): SculkResult<Unit>   // Glyph(char, font: Key, width)
    public fun resolver(): TagResolver                                     // <glyph:name>, <shift:-8>, <space:4>
}
```

`<shift:n>` emits characters from a space font (offsets as `minecraft:space` provider advances), so custom GUI titles and HUD offsets need no hand-written escapes. Glyphs fall back to an optional `fallback` text when the viewer's pack state is not Loaded. Width comes from the existing `GlyphWidths`. Item providers (Nexo, ItemsAdder, Oraxen, CraftEngine) may feed glyphs into the registry; whether their APIs expose glyphs is **UNVERIFIED** and each is paid (compile-only per ADR-0040).

### 2.5 Shadow colour (SHOULD): `ThemeStyle`

```kotlin
public class Solid(hex: String, decorations: List<String> = emptyList(), public val shadow: Shadow? = null) : ThemeStyle
public class Shadow(public val hex: String, public val alpha: Float = 0.25f)   // <shadow:#hex:alpha>
```

Open tag becomes `<#hex><shadow:#hex:alpha>`. On servers whose Adventure lacks it, expansion drops the shadow part (`Text` already probes Adventure classes for objects; add the same probe).

### 2.6 Object components typed (SHOULD): `sculk-text`

```kotlin
public object Icons {
    public fun sprite(atlas: Key = Key.key("blocks"), sprite: Key, fallback: String = ""): ComponentLike
    public fun head(profile: HeadProfile, outerLayer: Boolean = true, fallback: String = ""): ComponentLike
}
```

Returns an empty component with the fallback text where `Text.supportsObjects` is false. Head names validated (Adv 5.1.0 adds validation, so validate in Sculk for 4.x). On 26.1+ clients the `fallback` field is sent through Adventure where the serializer supports it (Adv 5.2.0 "easier object creation", exact API **UNVERIFIED**).

### 2.7 Tab list entries (SHOULD): `sculk-presentation` (per-viewer through relational placeholders; packet-drawn on Folia only if the API cannot do it)

```kotlin
tabEntries(
    name = "<rank_prefix><name>",
    order = Order.byPlaceholder("<rank_weight>"),   // MC 1.21.2 list order, Int
    listed = { viewer, target -> viewer.canSee(target) },
)
```

Uses `Player.playerListName`, `getPlayerListOrder` and its setter, `listPlayer/unlistPlayer` (Paper 26.3 javadoc visible names; setter name and Folia behaviour **UNVERIFIED**). Reports `Unavailable` where the probe fails, as the sidebar does.

### 2.8 Toasts (SHOULD): `sculk-presentation` (`Toasts`)

```kotlin
public fun Toasts.show(player: Player, title: String, icon: ItemSpec, frame: ToastFrame = ToastFrame.Task, values: Map<String, Any?> = emptyMap())
```

Two strategies behind a capability: packet send of an advancement update when `sculk-packets-api` can (preferred, no server state), else a temporary advancement granted and removed (Paper `UnsafeValues.loadAdvancement`: availability and deprecation status **UNVERIFIED**). Rate-limit per player; title rendered through `Text`.

### 2.9 Books (SHOULD): `sculk-presentation` (`Books`)

```kotlin
public fun Books.open(player: Player, title: String, author: String, pages: List<String>, values: Map<String, Any?> = emptyMap())
```

Paginates a long template using `GlyphWidths.wrap` (page width in glyph units), renders each page through `Text`, and uses `BookLike`/`Book` under the Adv 5 split. `BookMeta` builder for written-book items stays in `sculk-items`.

### 2.10 Sign prompt (SHOULD): `sculk-inventory` next to the anvil prompt

```kotlin
public suspend fun Prompts.sign(player: Player, lines: List<String> = emptyList(), side: Side = Side.FRONT): SculkResult<List<String>>
```

Uses `openVirtualSign(Position, Side)` where present (no block placed), else `sendSignChange` plus `openSign` on a client block (Degraded). Results come back on the player's thread; cancels on quit or close. Sign line width is 90 pixels per line: validate with `GlyphWidths`. Add tests for `TranslatableComponent` and score components on signs (Paper #10643, #9121).

### 2.11 Server list (SHOULD): `sculk-presentation` (`ServerList`)

```kotlin
public class ServerListPing(text: Text) { public fun motd(lines: List<String>, centre: Boolean = true); public fun versionText(template: String) }
```

Renders through `Text`, centres with `GlyphWidths.centre`, strips objects and head sprites (MC 26.1 rules), enforces depth ≤ 16 and returns a plain fallback otherwise. Server links belong beside it: `ServerLinksSpec` from configuration.

## 3. Version fallback notes (floor 1.21.4)

| Feature | Paper 1.21.4 (Adv 4.20, client 1.21.4) | State |
| --- | --- | --- |
| Object components | Adv 4.20 has no `ObjectComponent` (added 4.25); client ignores it below 1.21.9 anyway | `<sprite>`, `<head>` render as nothing; `Icons.*` returns the fallback text. Emulate with glyph icons where a pack exists |
| `fallback` object field | needs client 26.1 | Unavailable below, no emulation |
| Shadow colour | client 1.21.4 supports it; Adventure support from Adv version **UNVERIFIED** (probe class `net.kyori.adventure.text.format.ShadowColor`) | Native on 1.21.4 if the class loads; else shadow dropped |
| Click `show_dialog`, `custom`, dialog actions | none; clients before 1.21.6 cannot render | Unavailable; `callback` Emulated by `ClickCallback` (run-command shim, Adv 4.13) |
| Dialog items, types, base fields | whole dialog API starts at Paper 1.21.7 | Unavailable; explicit `fallback`; no silent substitute (existing rule) |
| Typed `ClickEvent` (Adv 5) | Adv 4 `Action` enum | Hidden behind `TextActions`; no `Action` switch in Sculk code |
| Chat `ChatRenderer` | present | Native; Adv 5 removed `Identity` `sendMessage` overloads, so use `SignedMessage` or system messages only |
| Signs `openVirtualSign` | method presence **UNVERIFIED** on 1.21.4 | Probe; Degraded via `sendSignChange` + `openSign` |
| Tab list order | client feature since 1.21.2; Paper API **UNVERIFIED** | Probe; Unavailable means default order |
| Scoreboard number formats | 1.20.3+ | Native on every anchor |
| Book API | `Book` vs `BookMeta` split at 26.2 | One helper, two code paths |
| Toast via advancement | client and server independent | Native on every anchor if the temporary-advancement route works (**UNVERIFIED**); packet route per backend |
| Dialog in configuration phase | Paper 1.21.7+ | Unavailable on 1.21.4 |
| Server links | Paper API exists on 1.21.4 (**UNVERIFIED**: class in jar scan) | Native; dialog `server_links` type Unavailable below 1.21.7 |
| MOTD object limits | client MC 26.1 rules | Server strips objects regardless of version |

## 4. What developers ask for (evidence, not just spec)

- Hologram plugins: FancyHolograms 364.6K and DecentHolograms 326.1K downloads on Modrinth (text/item/block displays, per-player, placeholders). Sculk's `sculk-scenes` covers the mechanism; check feature parity and offer a plain "hologram" spec (Modrinth search, 2026-12-08).
- TAB (NEZNAMY, 1.1k GitHub stars, compiles with JDK 25): tab list, nametags, bossbar, scoreboard, per-player layout. Sculk covers header/footer, nametag, sidebar, bar; list names, order and listed are the gap.
- MiniPlaceholders (Apache-2.0; Paper 1.21+, Velocity 3.5+, Fabric 26.1+): audience, global, tag-based placeholders. Sculk already integrates (`sculk-integrations`, M5 notes); nothing to add here.
- Paper open issues showing pain points: #13555 dialog item body crashes server; #14212 dialog action commands longer than the chat limit disconnect the player; #13236 callback API leaks; #13708 dialog back-navigation breaks after `open_url`; #13738 signed messages have no chat type format in console; #10643 and #9121 translatable/score components not rendered on signs; #10943 signed book loses styling. Sculk's design (callbacks bound to scopes, checked inputs, tested with a real client) should make each of these a regression test rather than a user report.
- Paper PR #13917 (per-player quick-actions dialogs) shows demand; the author expects it to be refused.
- Chat formatting and glyph/font-image plugins (Nexo, ItemsAdder, Oraxen) dominate "text" resources; I could not retrieve ranked download lists for these from SpigotMC or Hangar in this session (**UNVERIFIED**; Modrinth's chat category returned mostly unrelated mods).

## 5. Paper 26.4 (in development)

- MC 26.4 final release is listed as 2026-12-08 on the wiki; Paper `dev/26.4` published `26.4-rc-1` builds on 2026-12-06 and the latest commit is "Update to rc-2" on 2026-12-07 (GitHub commits API). No `ver/26.4` branch yet.
- Visible Paper changes in the last 40 commits: merged Spigot/Bukkit/Paper config files, new block type interfaces, `Iceball` renamed `IceBall`, SoundGroup defaults. No text, chat, dialog, sign or scoreboard API change is visible there. The 26.3 post only states the config merge is planned for 26.4 (https://papermc.io/news/26-3).
- MC 26.4 text/UI items (wiki, snapshot not attributed): dialog email-input warning, `tooltip_display.split_lines`, resource pack format 104.0 protects `menu.custom_options*` and `menu.custom_screen_info*` keys, data pack format 129.0, friends-only chat prompt, Social Interactions replaced by Other Players, `pattern` command argument type, new `status-contact-details` property. Wax-on sound changes (sign page note). Impact on Sculk: dialogs and pause-screen keys (see table), nothing breaking found.
- Adventure: no 5.3 release yet; open PRs include gradient colour space (#1434), waypoint API (#1377), BossBarViewer removal (#1370/#1425, relevant to `Surface.Bar`), locale-specific translation unregistering (#1441). Milestone 6.0.0 removes `BuildableComponent` and the 4.x bridge methods (5.2.0 notes).

## 6. Security and correctness notes for the proposals

- Click `run_command` and `custom` must come only from templates or code, never from values; a value can never carry a click tag (existing rule, extend tests to callbacks and `<action:>`).
- Server-resolved tags (`selector`, `score`, `nbt`) in a template run with the sender's context on Paper; keep configuration templates admin-only and document it; do not let player chat use those tags.
- Chat tags allowed to players: allow-list, `open_url` https only; Mojang blocks signed-argument commands from clicks since 1.19.1 (docs).
- Resolve placeholders off the main thread only if declared async-safe (chat thread).

## 7. Priority order

1. `sculk-chat` renderer with signature-safe formatting, channels, mentions, filters (MUST).
2. `TextActions`/`onClick`/`onHover` with scoped callbacks, hiding the Adventure 4/5 split (MUST).
3. Dialog parity: item body, dialog list, server links, base fields, link/copy/show_dialog buttons (MUST then SHOULD).
4. Glyphs and shifts, typed `Icons`, `Shadow` on `ThemeStyle` (SHOULD, small).
5. Tab list entries, toasts, books, sign prompt, server list (SHOULD).
6. Boss bar flags, styled number formats, item sign/tooltip components (NICE).

## 8. Sources

- Text component format history: https://minecraft.wiki/w/Text_component_format
- Dialog format: https://minecraft.wiki/w/Dialog ; https://www.minecraft.net/article/minecraft-java-edition-1-21-6
- Chat history: https://minecraft.wiki/w/Chat
- Scoreboard display features: https://minecraft.wiki/w/Scoreboard
- Sign page (allow_op_features, click events): https://minecraft.wiki/w/Sign
- Java Edition 26.3 / 26.2 / 26.1 / 26.4 / 1.21.11 wiki pages: https://minecraft.wiki/w/Java_Edition_26.3 , https://minecraft.wiki/w/Java_Edition_26.2 , https://minecraft.wiki/w/Java_Edition_26.1 , https://minecraft.wiki/w/Java_Edition_26.4 , https://minecraft.wiki/w/Java_Edition_1.21.11 (all truncated at 100-200k characters when read; later sections not read, so absence of an item is not proof)
- 26.3 snapshot 4 (search summary only, page itself timed out): https://minecraft.net/en-us/article/minecraft-26-3-snapshot-4
- Paper news: https://papermc.io/news , https://papermc.io/news/26-3 , https://papermc.io/news/26-2
- Paper docs: https://docs.papermc.io/paper/dev/dialogs/ , https://docs.papermc.io/paper/dev/component-api/introduction/ , https://docs.papermc.io/adventure/localization/ , https://docs.papermc.io/adventure/minimessage/ , https://docs.papermc.io/adventure/minimessage/format/ , https://docs.papermc.io/adventure/migration/adventure-4.x/
- Paper javadoc `Player` 26.3: https://jd.papermc.io/paper/26.3/org/bukkit/entity/Player.html (first 100k characters only)
- Paper repo (read with `gh`): branches and `dev/26.4` commits https://github.com/PaperMC/Paper/commits/dev/26.4 ; PR https://github.com/PaperMC/Paper/pull/12592 ; PR https://github.com/PaperMC/Paper/pull/13917 ; PR https://github.com/PaperMC/Paper/pull/13825 ; issues #13555, #14212, #13236, #13708, #13738, #10643, #9121, #10943 under https://github.com/PaperMC/Paper/issues
- Adventure releases and PRs: https://github.com/KyoriPowered/adventure/releases , https://github.com/KyoriPowered/adventure/releases/tag/v5.2.0 , open PRs https://github.com/KyoriPowered/adventure/pulls
- Plugins: https://github.com/NEZNAMY/TAB , https://github.com/MiniPlaceholders/MiniPlaceholders , https://modrinth.com/plugins?q=hologram (FancyHolograms page 404 on GitHub path tried: `ArcanePlugins/FancyHolograms`, so its feature list was not read: UNVERIFIED)
- Repo files read: `MODULES.md`, `COMPATIBILITY.md`, `docs/research/b-paper-capability-map.md`, `sculk-text/.../Text.kt`, `Theme.kt`, `sculk-dialogs/.../DialogSpec.kt`, `RegisteredDialogs.kt`, `PaperDialogAdapter.kt`, `sculk-presentation/.../HudLayout.kt`, `Huds.kt`
