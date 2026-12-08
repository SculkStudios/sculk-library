# O6 — Resource packs, proxy and platform churn

Research date: 2026-12-08. Scope: what Sculk 6 should cover for resource packs and assets, Velocity,
Folia, Canvas and other forks, and what Minecraft and Paper 26.4 will break. Coverage was grepped in
`sculk-*/src/main` only. Ratings: **MUST** (a modern plugin cannot ship without it, or it breaks us),
**SHOULD** (clear value, build in 6.0), **NICE** (after 6.0, or a doc page), **SKIP** (deliberately out).

Tags: **[P]** primary source read today (a repo, an API, a changelog), **[W]** minecraft.wiki as
fetched today (secondary), **UNVERIFIED** from memory or a search snippet, not read at the source. The
other agent building pack building and typed assets in `sculk-gradle-plugin` owns the Gradle task side;
this document says what that work should generate and validate, and which runtime types it should share
with `sculk-resourcepack` (never a second pack model).

**Headline.** Minecraft 26.4 releases today (2026-12-08, per the wiki's own reference [W]). It changes
the login handshake, so **Velocity 4.3.1, our pin, cannot proxy a 26.4 client**; Velocity `dev` has
26.4 support merged (2026-12-07) and `4.3.2-SNAPSHOT` is the next release [P]. Paper has `26.4-rc-1` and
`26.4-rc-2` on Fill [P]; Folia and Canvas have no 26.4 build yet [P]. The first thing to schedule is the
26.4 anchor bump, not a feature.

## 1. Coverage tables

### 1a. Resource packs and assets

Pack formats from the wiki [W]: 46 (1.21.4), 55 (1.21.5), 63 (1.21.6), 64 (1.21.7-8), 69.0 (1.21.9-10),
75.0 (1.21.11), 84.0 (26.1), 88.0 (26.2), 97.1 (26.3), and 26.4 snapshots 98.0 → 103.0, **104.0 at
26.4-rc-2**. Every format change below is one a validator can key on.

What exists in `sculk-resourcepack`: `PackFormat` (major.minor, read from the server's `version.json`),
`PackFormatRange`, `PackOverlay`, `PackMeta.toJson` (writes `min_format`/`max_format` and the legacy
`pack_format`/`supported_formats`/overlay `formats` together), `PackFiles` (zip, reproducible, safe-path
checks, 1 GiB cap), `FontScanner` (bitmap, space, reference; ttf/unihex/legacy skipped with a note),
`PackHost` and `EmbeddedPackHost`, per-player `PackStack` state machine, `VelocityPacks`. Nothing reads or
writes any asset JSON other than fonts.

| Feature | Version | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| `pack.mcmeta` `min_format`/`max_format`, overlays, legacy fields | 25w31a / 1.21.9+ [W] | `PackMeta` complete; formats from `version.json` | Done. Gap: `description` is a plain string, but the field is a text component. SHOULD: accept a `Component`. |
| Pack format number per Minecraft version | 46 → 104.0 | `PackFormat.ofServer` only; no table | MUST add a generated table (same scanner idea as `paper-api.json`) so the Gradle plugin can name a format for a target version off-server. Sculk can only read the running server today. |
| Item model definitions `assets/<ns>/items/<id>.json` | 1.21.4 [W] | none. `sculk-items` sets the `item_model` and `custom_model_data` components but nothing describes the model | **MUST**. This is how every custom item is drawn on 1.21.4+; types `model`, `composite`, `condition`, `select`, `range_dispatch`, `empty`, `special`, `bundle/selected_item` [W]. |
| Item model fields: `hand_animation_on_swap` (1.21.4), `oversized_in_gui` (1.21.6), `swap_animation_scale` (1.21.11), `transformation` (26.1) [W] | | none | MUST, with the types above. Fields are version-gated: an overlay is needed for packs spanning 1.21.4 → 26.x. |
| Item model property churn: `component` condition/select (1.21.5), `display_context: on_shelf` (1.21.9), tint `map_color` removed (26.3), `bed`/`standing_sign`/`hanging_sign` special models removed (26.2) [W] | | none | MUST validate: a removed type or tint source is a silent pink-black model. |
| `custom_model_data` strings/floats/flags/colors → select/range_dispatch/condition | 1.21.4 | `sculk-items` writes the component | SHOULD: one `ModelRef` shared by `ItemSpec` and the pack builder so the component and the model file cannot drift. |
| Equipment models `assets/<ns>/equipment/*.json` (`equippable.asset_id`) | 1.21.2+ [W: UNVERIFIED path details] | none; grep finds no `equippable` in `sculk-items` | SHOULD. Custom armour and elytra textures need it; `ItemSpec` has no equippable asset. |
| Font providers: bitmap, space, reference, ttf, unihex | all | `FontScanner` measures bitmap/space/reference; ttf and unihex noted, not measured | Done for what plugins draw. SHOULD: `unihex` and `ttf` need only a bounded fallback; `legacy_unicode` is not needed on 26.x. NICE: filter providers (`filter: { os: ... }`) are unmodelled. |
| Font in text components, `shadow_color` | `font` 1.16, `shadow_color` 1.21.4 [W] | `sculk-text` has glyph metrics; no `shadow_color` or per-component font in the text DSL (grep) | SHOULD: expose in `sculk-text` styles; both are plain Adventure fields. |
| Object components `{object:atlas}` / `{object:player}` (sprites, heads, 8x8, `fallback` 26.1-pre1) [W] | 1.21.9 | `sculk-text` probes `<sprite>` and `<head>` support (`Text.kt:94`) | Partial. MUST for the pack side: the builder must know which atlas a sprite lives in, because 1.21.11 split a separate **items atlas** and 26.2 removed the `beds` atlas [W]. SHOULD: sprite-checked `Text.sprite(atlas, sprite)`. |
| Atlases `assets/<ns>/atlases/*.json` (directory, single, filter, unstitch, palette sources) | 1.19.3+; reorganised 1.21.11 | none | SHOULD: generate and validate the `blocks`/`items` source lists, since custom item textures that no atlas picks up fail silently. |
| Texture folder reorganisation, `mipmap_strategy` replaces `darkened_cutout_mipmap` | 1.21.11 [W] | none | MUST as a validator rule: a pack built for 1.21.4 paths needs an overlay for 75.0+. |
| Palettes moved to `textures/palettes/`, `base_palette` field, trim override change | 26.3 [W] | none | SHOULD (validator only; affects colour-mapped textures and trims). |
| Core shaders and post effects (`shaders/core`, `post_effect/*.json`) | uniform blocks 1.21.6; item shaders split 26.1; text shaders replaced 26.2; **26.4: OIT defines renamed, `screenquad.vsh` → `screentriangle.vsh`, `terrain.vsh` reads a texel buffer, `blit_depth.fsh` removed** [W] | `sculk-effects` triggers post effects on 26.3 (API, not assets); no shader files | SHOULD (validator): any shader in a pack must be in an overlay bounded to the formats it was written for; otherwise warn. Do not generate shaders. |
| `sounds.json` (events, `replace`, streaming, subtitles) | all; **26.4 removes `minecraft:intentionally_empty`, adds ice and `block_sound_set` events** [W] | none | SHOULD: typed generator plus validation that every `sounds` entry has an `.ogg` and mono for positional use (rule from vanilla docs, UNVERIFIED). `sculk-effects` plays sounds by key, so a `SoundId` shared with the pack is the useful part. |
| Language files `assets/<ns>/lang/<locale>.json` | all; **26.4: packs cannot replace `menu.custom_options*` or `menu.custom_screen_info*`** [W] | `sculk-text` translations live on the server (Adventure stores), separate from the client pack | SHOULD: validator for the 26.4 reserved prefixes; NICE: emit client lang from the same `MessageKey` catalogue so key and text cannot diverge. |
| Texture `.mcmeta` (animation, `blur`/`clamp`, `scaling`) | blur applied consistently 1.21.6 [W] | none | NICE (validator only). |
| `pack.png`, per-pack size and hash limits | all | `PackFiles` caps entries and bytes; `ExternalPackHost` caps download at 250 MiB | Done. SHOULD: warn above the vanilla client limit (UNVERIFIED value; the client downloads up to 250 MiB, a number from memory) and on uncompressed PNG bloat. |
| Merge several packs with priorities (a library pack + a plugin pack) | | none; stack is per player, not file merge | SHOULD: `PackFiles.merge(base, overlay)` with conflict report for JSON that is mergeable (fonts' `providers`, atlas `sources`, `sounds.json`, lang) and an error otherwise. Needed because players otherwise get 3 plugin packs in a vanilla stack. |
| Hosting, SHA-1, content-addressed URL | | `EmbeddedPackHost`, `ExternalPackHost`, `HostedPack` | Done. NICE: a Cloudflare R2/S3 `PackHost` is a recipe, not a module. |
| Per-player stacks, configuration phase, required policies, proxy packs | 1.21.7+ | done and live-tested (ADR-0043) | Done. |
| `PackFormat` future-proofing for 26.4 (104.0) and later minors | | reads `resource_major`/`resource_minor` | Verify on a 26.4 server jar: shape of `version.json` is UNVERIFIED for 26.4. |

External tools (all UNVERIFIED unless stated). These are what a Sculk builder must interoperate with, not
reimplement:

| Tool | State | What Sculk should do |
| --- | --- | --- |
| `team.unnamed:creative` (MIT) | v1.7.3 is the last tag (2024-07-02); the repo is still maintained: `pushed_at` 2026-11-27, MIT, last commit about `oversized_in_gui` in 2025 and reproducible directory order in 2026-07 [P gh]. It models packs in Java and has no 26.x asset types we saw. | SKIP as a dependency (stale releases, wide surface). Model only what we validate. Use it as a reference for the JSON shapes. |
| ItemsAdder, Nexo, Oraxen, CraftEngine | generate and host their own packs (paid except CraftEngine's free build) | Adapters exist (`sculk-itemsadder`, `-nexo`, `-oraxen`, `-craftengine`). SHOULD: expose **their pack's SHA-1 and URL** so `PackStack` can tell a player already holds it; do not re-merge their pack. |
| PackSquash (AGPL-3.0, UNVERIFIED), Polymer (Fabric only per `l-` doc) | optimiser / Fabric framework | SKIP bundling (licence). NICE: the Gradle plugin may *invoke* a user-installed PackSquash binary behind a task. |
| Blockbench, ModelEngine, BetterModel | authoring tools and a model-animation plugin | SKIP. Out of scope; an `items/*.json` generator plus a Blockbench-export validator (NICE) is as far as it goes. |

### 1b. Velocity and the proxy

Pin: 4.3.1 (2026-10-27) [P]. Fill lists `4.3.0`, `4.3.1` and `4.3.2-SNAPSHOT` [P]. COMPATIBILITY.md and
`d-velocity.md` still say 4.2 in places; `d-` is a historical document.

`sculk-velocity` today: `SculkVelocityPlugin`, `VelocityRuntime` (events, permissions, messaging),
`VelocityExecutor`. Beyond those, `sculk-commands-velocity`, `sculk-resourcepack-velocity`,
`sculk-network` (plugin messaging) exist. `runtime.proxy` exposes the raw API, so every feature below
is reachable, but nothing is typed, faked or documented. No module models a player connection, a server,
a transfer, a cookie, a server link, a ping, or the connection phase.

| Feature | Version | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| **26.4 protocol** (login encryption via `ApplyOptions`/`OptionsApplied`, X25519 key exchange, compression switch, `transfer` properties, 1024-char host with `_o`/`_id` params, `mod_list`, `add_entity_motion`, argument-type renumbering) | Velocity PR #1913, merged 2026-12-07 [P]; in 4.3.2-SNAPSHOT | pin 4.3.1 | **MUST**: bump the Velocity anchor on release, run `integration-tests/velocity` with a 26.4 client. Until then 26.4 clients cannot join. |
| `transferToHost`, `PreTransferEvent`, handshake intent `TRANSFER` | 1.20.5+; API since 3.3 (`@Experimental`) [d- §9] | none (grep: only unrelated `transfer`) | **MUST**. Transfers are how hubs move players without a reconnect and the 26.4 `properties` field (target sees it in the intent) makes them useful. |
| Cookies: `storeCookie`, `requestCookie`, `CookieStoreEvent`/`RequestEvent`/`ReceiveEvent` | 1.20.5+ | none | **MUST** (typed, HMAC-signed): cross-transfer identity, "return to lobby X" and anti-spoof tokens. Needs `Key`-namespaced typed value codec plus fakes. |
| Server links `Player.setServerLinks` (`ServerLink.Type`) | 1.21 | none | SHOULD: a small `ServerLinks` spec fed from config; same on Paper (`Server#getServerLinks`). Docs and "report a bug" buttons are what servers actually ship. |
| Configuration-phase hold `PlayerConfigurationEvent`, `PlayerEnterConfiguration…` | 1.20.2+ | used inside `VelocityPacks` only | SHOULD: a `ConnectionPhase` hook (`onConfiguration { hold { ... } }`) for plugins other than packs (cookies, links, login-time data). |
| Player login events: `PreLoginEvent`, `LoginEvent`, `GameProfileRequestEvent`, `PostLoginEvent`, `PermissionsSetupEvent` | | `events.listen` works for any class; no typing, no timeouts | SHOULD: awaited login events get a framework timeout (d- §11 promised 5 s) and a `SculkResult` mapping. |
| Server routing: `PlayerChooseInitialServerEvent`, `ServerPreConnectEvent`, `KickedFromServerEvent`, `ConnectionRequestBuilder` | | none | **MUST** for the proxy side of "lobby/hub/queue/fallback" plugins: a `Servers` service (`connect`, `fallbackTo`, `onKick`). |
| `ServerResourcePackSendEvent`/`RemoveEvent`, proxy `sendResourcePackOffer` | | `VelocityPacks` (offer, status, removal, id separation) | Done; SHOULD add a policy hook to rewrite or drop a backend pack (the event exists; `l-` lists it). |
| Player info forwarding: none / legacy / bungeeguard / modern (`velocity.toml`, `forwarding.secret`) | | `sculk-network` signs frames with its own HMAC; d- §7 suggested reusing the forwarding secret | SHOULD: a Doctor-style runtime check on Paper (`proxies.velocity.enabled`, `online-mode=false`, secret present) so a mis-set forwarding mode is reported once at boot. `ProxyConfig` does not expose the mode (d- §6) so Velocity itself cannot report it. |
| Plugin messaging (`PluginMessageEvent`, channel registration, size limits, origin gate) | | `PluginMessagingTransport` and `VelocityMessaging` with relay, HMAC, 32 KiB floor | Done. Velocity 4.3.1 changed "buffer handling for legacy plugin messages and rejected packets" [P]: re-run the network proof in the next anchor bump. |
| Brigadier on the proxy (`BrigadierCommand`, `PlayerAvailableCommandsEvent`) | | `sculk-commands-velocity`: primitive arguments only | Done. Velocity statically pins `velocity-brigadier` since 2026-11-10 [P]; **26.4 renumbers argument-type ids and moves suggestion providers to registry ids** (PR #1913): proxy-internal, but re-run the command suite on a 26.4 client. |
| Pings and MOTD: `ProxyPingEvent`, ping passthrough options (4.1.2), 26.4 `status-contact-details` | | none | SHOULD: `Motd` service (MiniMessage template, per-virtual-host, per-player-count; fed from `sculk-text`). This is what MiniMOTD (UNVERIFIED) is used for. |
| Player facts: `PlayerSettingsChangedEvent` (locale, view distance), `getEffectiveLocale`, client brand, `ModInfo`/26.4 `mod_list` (stored per player by Velocity [P]) | | none | SHOULD: expose locale to `sculk-text` on Velocity (`setEffectiveLocale` feeds `GlobalTranslator`); NICE: mod list for anti-cheat style plugins. |
| `PlayerClientLoadedWorldEvent`, `ServerConnection.isClientLoaded` | 4.0.x `@Beta` (#1541, 2026-07-31) [P] | none | NICE (a wait for "client finished loading" before showing a dialog or title). |
| Shutdown ordering: `ProxyPreShutdownEvent`; 4.3.0 keeps DNS alive during it (#1904) [P] | | d- §11 specifies `Draining`; verify in `VelocityRuntime` | SHOULD verify: transfer-all-on-shutdown is a common ask. |
| Session id: `getSessionId`, 4.2.x [P] | | none | NICE (log correlation in `Diagnostics`). |
| Guice/DI, `velocity-plugin.json`, provider plugin `sculk-velocity-runtime` | | metadata in Gradle/Maven plugins; runtime module **planned** (`MODULES.md`) | **MUST** before 6.0: without a shared Kotlin provider, two Sculk plugins on one proxy collide (d- §10). |
| Fakes: `FakeProxyServer`, `FakeEventBus`, `FakePlayer`, … | | `sculk-testkit` has fakes for platform-api; none for Velocity connection/server types | **MUST** (project rule: every interface a consumer calls ships a fake). |

Proxy-side plugins people expect to interoperate with (all UNVERIFIED, from memory):

| Plugin | Sculk position |
| --- | --- |
| LuckPerms-Velocity | `sculk-luckperms` is neutral and already targets the API; verify it on a Velocity proxy, not only Paper (CI matrix runs it on Paper and Folia). SHOULD. |
| LimboAPI (limbo/auth servers) | Drives virtual servers, so login events and `ServerPreConnectEvent` fire differently. NICE: document, do not integrate. |
| Velocitab (tab list) | Overlaps `sculk-presentation` tab list; SKIP integration, document that the proxy owns the tab list. |
| MiniMOTD | Overlaps the `Motd` service above; SKIP integration. |
| Cross-server chat (e.g. DiscordSRV-style relays, own plugin messaging) | Covered by `sculk-network` + `sculk-network-valkey` for the transport. SHOULD: a typed `ChatRelay` recipe in docs. |

### 1c. Folia, Canvas and forks

State read from the APIs today [P]: Folia on Fill has **26.3**, 26.2, 26.1.2, 1.21.11, 1.21.8, 1.21.6,
1.21.5, 1.21.4 (the `c-` research said 26.3 did not exist on 2026-10-12; it does now, first stable build 8
per COMPATIBILITY.md). Canvas on its builds API lists 26.3 stable (builds 1058 pinned, 1059 aborted),
with commits landing daily through 2026-12-06 (connection packet batching, ticket updates, "keep the
priority of scheduled ticks when regions merge").

| Feature | Version | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| Global/region/entity/async schedulers, `isOwnedByCurrentRegion`, `teleportAsync` | Paper API, unchanged contract since 1.21.4 | `sculk-coroutines`, `sculk-paper`, ownership checks in 10 modules | Done (ADR-0005). |
| Folia scheduler fix: volatile state read in `getStateVolatile` (Paper #14495, 2026-11-18) [P] | 26.4 line | n/a | Note only: concerns `ScheduledTask#getExecutionState`, which Sculk's cancel registry reads; confirm the registry tolerates stale `RUNNING`. |
| Entity retired callback semantics | all | `retired` handled in coroutines, effects, npcs | Verify against the `c-` rule that `retired` must only complete the deferred and never run the body. Grep shows `retired` use in 5 modules; one audit pass. SHOULD. |
| `Server#getRegionTPS(Location/Chunk/World)` (Folia-only), region MSPT in Canvas `RegionTickData` | Folia, Canvas | none (grep) | NICE: per-region TPS and tick-time in `sculk-spark` diagnostics and a `/sculk doctor` section. On Folia global TPS throws off-region. |
| Region section size (`threaded-regions.grid-exponent`) | Folia, Canvas | `PaperPlatform` assumes 4 and warns (line 66); Canvas reads `getSectionShift` | **MUST re-check on 26.4**: Paper merges its config files in 26.4 (§3); the key may move. Prefer reading the shift from the server API where it exists (`TickRegions`, UNVERIFIED stable name) over the YAML. |
| Canvas regionized data, ownership by bounding box and velocity, tick manager, async world unload | Canvas | `sculk-canvas`: ownership, `CanvasRegionData`, support probe | Done. |
| Canvas async lifecycle events: `EntityTeleportAsyncEvent`/`Post…`, `EntityPortalAsyncEvent`, `PlayerRespawnAsyncEvent`, `PlayerSaveEvent`, `WorldUnloadAsyncEvent` | Canvas [c- §3.4] | none (grep) | SHOULD: map the post-events onto Sculk's entity-handle lifecycle (a handle that follows a teleport) and `PlayerSaveEvent` onto data flush hooks. Without them `sculk-data` saves race a cross-region teleport on Canvas. |
| `OfflinePlayer#getRespawnLocationAsync` (Canvas, sync version `@Unsupported`) | Canvas | none | NICE. |
| `@io.canvasmc.canvas.Unsupported` marker scan | Canvas | none | NICE: a Doctor check that warns when a plugin calls an API Canvas marks unsupported. |
| `canvas-supported` and `folia-supported` flags | | `sculk-tooling-core`, Gradle and Maven plugins | Done. Canvas flag lacks a constant in Sculk main sources (grep `CANVAS_SUPPORTED`: none); fine, it is a metadata string. |
| Brand detection (`ServerBuildInfo`, `BRAND_CANVAS_ID`) | | `sculk-paper` uses `ServerBuildInfo` | Done. |
| **Leaf** (Winds-Studio): Paper fork, parallel world ticking ("PWT" commits 2026-11-27), 26.3 branch, release 2026-11-27 [P gh] | | no mention in code or docs (grep) | **SHOULD**: say "supported on a best-effort basis, tested for boot only" and **mark PWT as an unknown**: if worlds tick on separate threads, "the main thread" is no longer unique, which breaks Paper-path assumptions (`isPrimaryThread`, `Global` context). Needs a boot-and-threading run on Leaf before any claim. |
| **Purpur**: Paper fork, active (commit 2026-12-07, 26.3 branch) [P gh] | | no mention | NICE: a one-line "works as Paper; not tested" in `COMPATIBILITY.md`. Config keys differ, no API we use. |
| **Pufferfish**: last push 2025-12-21 (branch `dev/1.21`) [P gh] | | no mention | SKIP: stale; document "not supported past 1.21.x". |
| Spigot/CraftBukkit, Bukkit (non-Paper) | | out by ADR-0001 | SKIP. |

## 2. Kotlin API sketches (MUST and SHOULD)

Shapes only; names follow the repo rules (explicit API, one stability marker, `SculkResult` for fallible
work, fakes in `sculk-testkit`).

### 2a. `sculk-resourcepack` additions (neutral, JVM only; runs in the Gradle plugin and at runtime)

The Gradle plugin should call these, not duplicate them. Both sides share one validator, which is why it
lives in the runtime module and not in the plugin.

```kotlin
// studio.sculk.resourcepack.model — immutable specs, each serialises to JSON in fixed key order
@SculkExperimental public class ItemModelDefinition(public val model: ItemModelNode, public val handAnimationOnSwap: Boolean = true,
    public val oversizedInGui: Boolean = false, public val swapAnimationScale: Float = 1f) { public fun toJson(): String }
@SculkExperimental public sealed interface ItemModelNode {
    public class Model(public val model: ResourceKey, public val tints: List<Tint> = emptyList(), public val transformation: Transformation? = null) : ItemModelNode
    public class Composite(public val models: List<ItemModelNode>) : ItemModelNode
    public class Select(public val property: SelectProperty, public val cases: Map<String, ItemModelNode>, public val fallback: ItemModelNode?) : ItemModelNode
    public class RangeDispatch(public val property: RangeProperty, public val scale: Float, public val entries: List<Pair<Float, ItemModelNode>>, public val fallback: ItemModelNode?) : ItemModelNode
    public class Condition(public val property: ConditionProperty, public val onTrue: ItemModelNode, public val onFalse: ItemModelNode) : ItemModelNode
    public data object Empty : ItemModelNode
}

// What the builder writes besides items: one entry point so a plugin describes assets once.
@SculkExperimental public class PackBuilder(private val meta: PackMeta) {
    public fun item(id: ResourceKey, definition: ItemModelDefinition, model: ModelFile, texture: Png)
    public fun equipment(id: ResourceKey, layers: EquipmentLayers)
    public fun font(id: ResourceKey, providers: List<FontProvider>)
    public fun sounds(namespace: String, events: Map<String, SoundEvent>)
    public fun lang(locale: String, entries: Map<String, String>)
    public fun merge(other: PackFiles, onConflict: ConflictPolicy = ConflictPolicy.Fail)
    public fun build(): SculkResult<PackFiles>   // validates before returning
}

// Validation is data, so Doctor and the Gradle plugin render the same findings.
@SculkExperimental public class PackFinding(public val rule: String, public val path: String, public val severity: Severity, public val message: String, public val fix: String?)
@SculkExperimental public object PackValidator {
    public fun validate(pack: PackFiles, target: PackFormatRange, rules: PackRules = PackRules.DEFAULT): List<PackFinding>
}
```

Rules `PackValidator` must carry (each traces to a row above):

1. `pack.mcmeta`: format range contains every target; overlay ranges inside the pack range and not overlapping
   out of order; a stray `pack_format` beside `min_format` is allowed (we write both on purpose).
2. Item models: every referenced model exists; every texture referenced by a model exists; every
   `select`/`range_dispatch` property is valid for the *lowest* format of its range; removed `map_color`
   tint (26.3) and removed special types (`bed`, `standing_sign`, `hanging_sign`) flagged.
3. Atlas: a sprite referenced by an object component or atlas source resolves to a file; a custom item
   texture under a path the 75.0+ atlas layout no longer scans is flagged.
4. Fonts: bitmap sizes divide into their grid, no code point defined twice with different advances
   (client takes the first; `FontScanner` already knows), `reference` cycles (exists).
5. Sounds: every event's `.ogg` exists, `minecraft:intentionally_empty` is not used on 26.4+ targets.
6. Language: no key starting `menu.custom_options` or `menu.custom_screen_info` for 26.4+ (they are ignored).
7. Shaders and `post_effect`: only inside an overlay whose range matches the format the shader was written
   for; otherwise a warning with the 26.4 rename list (`screenquad` → `screentriangle`, OIT defines).
8. Size: total, per-file, PNG dimension limits (`FontScanner` already caps at 8192).

`PackFormatTable` (new, generated like `paper-api.json`): `Map<MinecraftVersion, PackFormat>` from 1.21.4 to
the newest pin, so a build can compute `PackFormatRange` for "1.21.4 to 26.4" without a server jar.

### 2b. `sculk-velocity` additions (new typed services over `VelocityRuntime`, with fakes)

```kotlin
public class VelocityRuntime { public val servers: Servers; public val players: ProxyPlayers; public val connection: ConnectionPhases }

@SculkExperimental public interface Servers {
    public fun all(): List<ProxyServerRef>
    public suspend fun connect(player: ProxyPlayer, to: ProxyServerRef, fallback: List<ProxyServerRef> = emptyList()): SculkResult<ConnectOutcome>
    public fun routeInitial(rule: suspend (ProxyPlayer) -> ProxyServerRef?): SculkHandle          // PlayerChooseInitialServerEvent
    public fun onKicked(rule: suspend (KickContext) -> KickDecision): SculkHandle                 // Redirect, Disconnect, Notify
}

@SculkExperimental public interface Transfers {
    public suspend fun transfer(player: ProxyPlayer, host: InetSocketAddress, properties: Map<String, String> = emptyMap()): SculkResult<Unit> // 26.4 properties
    public fun onTransfer(rule: suspend (TransferContext) -> TransferDecision): SculkHandle      // PreTransferEvent (Experimental upstream)
}

@SculkExperimental public interface Cookies {
    public suspend fun <T> store(player: ProxyPlayer, key: CookieKey<T>, value: T): SculkResult<Unit>
    public suspend fun <T> request(player: ProxyPlayer, key: CookieKey<T>): SculkResult<T?>
}
public class CookieKey<T>(public val key: ResourceKey, public val codec: CookieCodec<T>)         // codec adds HMAC; reject unsigned values

@SculkExperimental public interface ConnectionPhases {
    public fun onConfiguration(hold: Duration = 5.seconds, step: suspend (ProxyPlayer) -> Unit): SculkHandle
}
@SculkExperimental public class ServerLinks(public val entries: List<ServerLinkSpec>) { public fun applyTo(player: ProxyPlayer) }
@SculkExperimental public interface Motd { public fun template(spec: MotdSpec): SculkHandle }      // MiniMessage template, trusted; values unparsed
```

Rules to keep: every awaited login event has a framework timeout (default 5 s, log and resume); results
map to `SculkResult` where upstream has a `ResultedEvent`; `Transfers.onTransfer` is marked
`@SculkExperimental` because upstream is `@Experimental`; `CookieKey` values are signed and verified with the
same HMAC machinery as `sculk-network` frames, because a cookie is client-held data (a client can replay or
forge a plain one).

### 2c. Platform

```kotlin
// sculk-paper / sculk-canvas
public interface RegionDiagnostics { public fun regionTps(at: Location): SculkResult<RegionTps> }   // Folia getRegionTPS, Canvas RegionTickData; Unavailable on Paper
// sculk-canvas — only the post-events, handled by sculk-entity / sculk-data, never exposed to plugin code
internal class CanvasLifecycleAdapter : EntityLifecycleSource, PlayerSaveSource                    // EntityPostTeleportAsyncEvent, PlayerSaveEvent
```

Compatibility document: add **Leaf**, **Purpur** and **Pufferfish** rows to `COMPATIBILITY.md`
("Best effort, not an anchor" for Leaf and Purpur; "not supported" for Pufferfish) and one test: boot
the `threading` suite on Leaf's newest 26.3 build, and record how parallel world ticking changes
`isPrimaryThread`. Do not promise anything before that run.

## 3. Breaking-change watchlist for 26.4

Minecraft 26.4 (rc-2 at time of writing; planned release 2026-12-08 [W]). Paper `26.4-rc-1/rc-2` on Fill
[P]. Pack format **104.0**, data pack format **129.0** [W]. Each row: what, who in Sculk, action.

| # | Change | Source | Affected | Action |
| --- | --- | --- | --- | --- |
| 1 | Login handshake rework: encryption and compression applied explicitly (`login_finished`/`login_acknowledged`, `apply_options`/`options_applied`), X25519 replaces RSA, `hasJoined` server id is an HMAC digest | wiki [W]; Velocity #1913, #1928 [P] | Velocity pin 4.3.1: a 26.4 client cannot connect; any login-phase plugin message use | Re-pin Velocity to the first release with 26.4 (4.3.2); run `integration-tests/velocity` with a 26.4 client; Gradle/Maven metadata `velocity-api` pin. |
| 2 | `minecraft:transfer` gains `properties`; intention host takes `key=value` params up to 1024 chars; `allowed-connection-ids` server property | [W]; #1913 [P] | `Transfers` design; any code that parses a virtual host | Add `properties` to the transfer API; strip `_o`/`_id` before comparing hosts (Velocity already does for forced hosts). |
| 3 | `minecraft:mod_list` payload sent by 26.4 clients after the brand | [W]; #1913 [P] | Plugins registering for custom payloads; `sculk-network` registers only its own channel, so no clash expected | Verify the plugin-messaging transport ignores it; NICE: expose the list. |
| 4 | New `add_entity_motion` clientbound packet, `entity position sync` carries full-precision head rotation | [W]; #1913 [P] | `sculk-packets-*` (virtual entities, packet NPCs move by spawning/teleport) | Re-pin PacketEvents when it ships 26.4 (PR #1643 per `k-` doc); re-run the NPC and scene suites; ProtocolLib stays best effort. |
| 5 | Command report and Brigadier argument-type ids renumbered; new `pattern` argument; 2D local coordinates | [W]; #1913 [P] | `sculk-commands-paper` argument catalogue (probes each factory at startup), `sculk-commands-velocity` | Run command suites on 26.4; consider a `pattern` argument in the neutral model (NICE). |
| 6 | Paper config merge: Bukkit, Spigot and Paper files become one; removed and retyped options (`item-validation.*`, `settings.warn-on-overload`, spawn limits per world, `messages.kick.*` now MiniMessage) | Paper issue #14304, branch `feature/config-merge`, "will go into 26.4" [P] | `integration-tests` write config for threading (grid exponents 4 and 5), the Doctor, docs that name `paper-global.yml` | Audit `gradle/servers.json` and the test plugins for every config key they write; re-document paths; do not read YAML for the region shift (see §1c). |
| 7 | Resource pack 104.0: OIT shader renames, `screentriangle.vsh`, terrain texel buffer, reserved lang keys, `intentionally_empty` removed | [W] | pack validator, any shipped pack with shaders | Add the §2a rules; cut a `PackFormatTable` row for 26.4. |
| 8 | Data pack 129.0: fluid types `flowing_water`/`flowing_lava` removed (fluid `level` and `source` properties), `default_block` noise setting removed, `dispense_behavior` and `block_sound_set` registries, `tooltip_display.split_lines` | [W] | `sculk-registry` (datapack discovery, aliases from generated mappings), `sculk-world`, `sculk-items` tooltip | Regenerate registry alias mappings from the 26.4 jar; check fluid-based code paths; run tooltips test on `split_lines`. |
| 9 | Paper API movement on main: `Add World Clock API` (#14402, 2026-11-15), `MenuType` BlockEntity boolean switch (#13439, 2026-11-10), `MerchantView#updateRecipes`, entity API additions [P] | Paper commit log [P] | `sculk-world` clocks (ADR-0034), `sculk-inventory` MenuType builders and trade menus | Run `scanPaperApi` against 26.4-rc-2 as soon as an artifact exists; diff `MenuType` and clock members (the scanner already compares `MenuType`). Whether these land in 26.4 or later is UNVERIFIED. |
| 10 | Paper 26.3 API deprecations that 26.4 may remove: `PlayerAnimationEvent`, `PotionEffectTypeCategory`, `PotionBrewer` | papermc.io 26.3 notes [P] | event adapter exists (COMPATIBILITY.md); potion recipes use data-driven brewing | Grep for `PotionBrewer` and `PotionEffectTypeCategory` use (none found in the adapters list), keep adapters. |
| 11 | Server console rejects commands while starting; disconnect on packet error is more consistent | [W] | `sculk-commands` console path; `integration-tests` that send a command at boot | Check suites do not send commands before ready. |
| 12 | Folia and Canvas have no 26.4 build | Fill, Canvas builds API [P] | matrix rows for Folia/Canvas 26.4 | Keep 26.3 as the platform anchor; canary reports newer builds (`updateServerMatrix --report-only`); no promise for 26.4 until a stable build exists. |
| 13 | Item model churn already shipped in 26.1–26.3 (`transformation`, removed special types, `map_color`) | [W] | pack validator, `ItemSpec` model references | Covered by §2a rules 2–3. |

Also record: Java 25 remains the floor for Paper 26.x and Velocity 4 (unchanged); Adventure 5.2 is shared
(unchanged); the `PackFormat.fromVersionJson` parser must be checked against a 26.4 jar (shape UNVERIFIED).

## 4. Recommended order

1. 26.4 anchor work: Velocity 4.3.2, Paper 26.4, PacketEvents, `PackFormatTable` row, config-key audit (all
   mechanical, gated on upstream releases).
2. `sculk-velocity` typed services (`Servers`, `Transfers`, `Cookies`, `ConnectionPhases`) with fakes, and the
   `sculk-velocity-runtime` provider plugin: without these the proxy side is a thin wrapper and 6.0 cannot be
   called "covers everything".
3. `PackBuilder`, item model definitions, `PackValidator` and the generated format table in
   `sculk-resourcepack`, consumed by the Gradle plugin's pack task. Equipment models and `sounds.json` next.
4. Canvas post-events and Leaf/Purpur compatibility rows.

## 5. Sources

Primary [P] (read today):

- Velocity repository commits and PRs: https://github.com/PaperMC/Velocity/pull/1913 (26.4 support),
  https://github.com/PaperMC/Velocity/pull/1928 (native encryption for 26.4), `repos/PaperMC/Velocity/commits`
- Fill API, versions of Paper, Folia, Velocity: https://fill.papermc.io/v3/projects/velocity ,
  https://fill.papermc.io/v3/projects/paper , https://fill.papermc.io/v3/projects/folia
- Paper config merge: https://github.com/PaperMC/Paper/issues/14304
- Paper commit log (World Clock API, MenuType, Folia scheduler volatile read): https://github.com/PaperMC/Paper/commits
- Paper 26.3 release notes: https://papermc.io/news/26-3
- Folia commits: https://github.com/PaperMC/Folia/commits
- Canvas commits and builds: https://github.com/CraftCanvasMC/Canvas/commits , https://canvasmc.io/api/v2/builds?project=canvas
- Leaf and Purpur repositories: https://github.com/Winds-Studio/Leaf , https://github.com/PurpurMC/Purpur ,
  Pufferfish https://github.com/pufferfish-gg/Pufferfish
- unnamed/creative: https://github.com/unnamed/creative
- Repo documents: `COMPATIBILITY.md`, `MODULES.md`, `docs/research/c-folia-canvas.md`, `d-velocity.md`,
  `l-resource-packs-and-discord.md`, `k-m5-upstreams.md`

Secondary [W] (wiki text as returned by a fetch tool, partly truncated; confirm against Mojang's notes
before encoding a rule):

- https://minecraft.wiki/w/Pack_format (formats 46 → 104.0, field history)
- https://minecraft.wiki/w/Java_Edition_26.4 (protocol, resource pack, data pack changes)
- https://minecraft.wiki/w/Items_model_definition (item model types and version history)
- https://minecraft.wiki/w/Text_component_format (object components, `shadow_color`)
- Mojang notes: https://www.minecraft.net/en-us/article/minecraft-26-4-snapshot-1 (resource pack 98.0, OIT changes)

UNVERIFIED claims in this document: PackSquash and Polymer licences, ItemsAdder/Nexo/Oraxen pack behaviour,
LuckPerms-Velocity, LimboAPI, Velocitab and MiniMOTD roles, the 250 MiB client download figure, the
equipment model path details, `TickRegions` as a stable name for the region shift, whether the Paper
`#14402` and `#13439` changes ship in 26.4, `version.json` shape for 26.4, and how Leaf's parallel world
ticking interacts with `isPrimaryThread`.
