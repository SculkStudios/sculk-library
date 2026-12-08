# Q2 review: UI, world, packets and connection modules

Scope: `sculk-inventory`, `sculk-dialogs`, `sculk-presentation(-packets)`, `sculk-chat`,
`sculk-scenes(-packets)`, `sculk-npcs(-packets)`, `sculk-effects(-packets)`, `sculk-items`,
`sculk-recipes`, `sculk-loot`, `sculk-advancements`, `sculk-entity`, `sculk-world`,
`sculk-packets-api` and both backends, `sculk-connection*`.
Base: `dev` at a16c930d. Read-only review; nothing was built or run. Everything below comes from
reading source, the ABI dumps and the guides. Claims I did not confirm by reading the code are
marked "verify".

## What is already good (keep it)

- No `!!`, no `runBlocking`, no `GlobalScope`, no operator DSLs beyond `DialogResponse.get`
  (a typed read, justified). Comments are short and state invariants; none is a banner or a history.
- Per-player state is cleaned on quit almost everywhere: `ClickGate.forget`, `BudgetLedger.forget`,
  `DialogShowings.forget`, `DialogTrails.forget`, `ChatEngine.playerLeft`, `PacketEngine.left`
  (lastUse and clickBudgets). `ChatFilters` purges idle history every 256 checks. I found no
  unbounded player-keyed map.
- `UnsupportedCapability` is the one way refusal on old servers is reported, with a reason, in
  menus, dialogs, HUD, entity, effects, chat, items and the packet modules. Consistent and good.
- `sculk-packets-api` is the best-designed module in the area: neutral, backend SPI with a real
  threading contract, thread hops through `SculkExecutor` with a `retired()` callback, per-viewer
  click budget, guard failure policy (`PASS` or `DROP`). Use it as the model for the rest.
- `sculk-text`'s `CallbackRegistry` is the right shape for press rules (uses, lifetime, player,
  permission, one registry shared by the real thing and the fake).
- `sculk-effects` `EntityStates` (record the wanted state, reconcile on the entity's thread, retire
  under a lock) is a clean convergence pattern. See finding 1.4 for where else it fits.
- Untrusted client input is handled well: `DialogResponse` re-checks type, range and length;
  `SignPrompt.clean` strips control characters and bounds lines; `ClickGate` bounds its own map.
- The HUD's recorded-dependency redraw (`Update.OnChange` by recorded placeholder use) is clearly
  ahead of FastBoard and TAB for authors.
- Guides exist for every module in scope, and the examples I compared match the real signatures.

## Executive summary: top 10 by value over effort

| # | Change | Effort | Breaking |
| --- | --- | --- | --- |
| 1 | One shared "run on this player's thread" helper in `sculk-paper`, built on `SculkExecutor`; delete both `OwnerTasks.kt` and eight inline copies (1.1) | M | no |
| 2 | One entry-point shape for every Paper module: `X(runtime: PaperRuntime, ...)`, cached per runtime like `Worlds`; drop the `Plugin` + `ResourceScope` + `Text` positional variants (1.2) | M | yes, cheap now |
| 3 | Packets: `Packets(runtime)` cached per runtime, one `find(runtime)` signature on all four `*-packets` modules, and move the byte-identical `PaperViewers.kt` out of both backends (1.3, 2.1) | S to M | find signatures yes |
| 4 | Dialogs: remove the process-wide `object` state (`DialogShowings`, `DialogTrails`, `RegisteredDialogs.entries`), tie it to a scope (3.1) | M | no |
| 5 | Coroutine-first author API: `suspend` prompts and `launch` inside handlers for menus, dialogs and prompts; one answer-once primitive behind them (1.5, 5.1) | M to L | no, additive |
| 6 | Testing story: ship `FakeMenus`, `FakeDialogs`, `FakeHuds`, `FakeNpcs`; settle the CLAUDE.md vs MODULES.md contradiction on where fakes live (3.4) | M | no |
| 7 | Replace ad hoc `Class.forName` probes with `PaperCapabilities` keys, and one adapter loader (2.2) | S | no |
| 8 | One way to report a wrong thread: `WrongContextException` through a shared `requireOwner`; implement THREADING rule 11 for menus (4.3) | S | behaviour only |
| 9 | Move `PaperClickCallbacks` out of `sculk-chat`; unify the three click-rate limiters (1.6) | M | package move yes |
| 10 | Menu DSL ergonomics: pattern layouts, stateless `menu(...)`, `Huds` auto-show, hide `Paper*` implementation classes (5.1, 5.2) | M | partly |

Items 1, 3 (cache only), 7 and 8 are low risk and remove the most duplicated code. Item 2 is a
breaking change that costs almost nothing before 6.0 and a lot after.

---

## 1. Cross-module inconsistency

### 1.1 Thread hops are hand-rolled eleven times, and bypass Sculk's own executor (high)

THREADING.md rule 7 says Sculk tracks every task it schedules and retires pending ones when the
runtime closes. The Bukkit-side UI modules never use that machinery. Each calls
`player.scheduler.run(plugin, ...)` directly, copies the "already owned? run inline" check, and
handles `IllegalPluginAccessException` its own way:

| Where | Behaviour on refusal |
| --- | --- |
| `sculk-inventory/.../OwnerTasks.kt:1-53` | `onOwner(later, action, refused, settled)`; logs WARNING with stack trace on every call |
| `sculk-presentation/.../OwnerTasks.kt:1-44` | `onOwner(entity, ...)` and `onGlobal`; logs once per plugin; also treats `Bukkit.isStopping()` as owned |
| `sculk-inventory/.../Menus.kt:123` (`nextTick`) | no catch at all: throws out of `prompt`, `trade` and `sign` when the plugin is disabling; ignores a `null` (retired) return |
| `sculk-dialogs/.../Dialogs.kt:189-196` | silent swallow |
| `sculk-chat/.../PaperClickCallbacks.kt:98-105` | silent swallow (identical to dialogs) |
| `sculk-chat/.../PaperChat.kt:205-211` | silent swallow, no ownership shortcut |
| `sculk-effects/.../PaperEffects.kt:130-141` | warns with stack trace on any `RuntimeException` |
| `sculk-scenes/.../PaperScene.kt:712-720` | silent swallow |
| `sculk-scenes-packets/.../PacketSceneTexts.kt:93-105` | silent swallow, looks the player up by UUID first |
| `sculk-presentation/.../Huds.kt:276-285` | `runDelayed` on the player's scheduler, swallow |
| `sculk-config-admin/.../ConfigAdmin.kt:180-192` | same swallow on the async scheduler |

The presentation copy's own KDoc says "so the two can later be unified". `sculk-packets-api` already
does this correctly (`PacketEngine.kt:305-330`: `executor.schedule(ExecutionContext.Entity(ref), ...)`
with `retired()` releasing resources).

Why it matters: a task scheduled through `player.scheduler` is invisible to `PaperRuntime`'s task
tracker, so rule 7's guarantee ("a coroutine waiting on one is cancelled") does not hold for menus,
dialogs, HUD wake-ups or scene cleanup. Behaviour on shutdown differs per module (spam, silence or an
exception). The cause is dependency shape: `sculk-inventory`, `sculk-dialogs` and `sculk-presentation`
depend only on `sculk-items` / `sculk-text` / `sculk-placeholders`, not on `sculk-paper`, so they take a
bare `Plugin` and have no executor.

Suggested change: add to `sculk-paper` one internal-to-Sculk helper (a `@SculkInternal` public
function, since modules are separate Gradle projects):

```kotlin
// sculk-paper, package studio.sculk.paper
public fun PaperRuntime.onPlayer(player: Player, later: Boolean = false, refused: () -> Unit = {}, action: () -> Unit)
public fun PaperRuntime.onGlobal(later: Boolean = false, refused: () -> Unit = {}, action: () -> Unit)
```

Implementation: `executor.schedule(ExecutionContext.Entity(player.ref), ...)`, run inline when
`executor.owns(context)` and not `later`, treat `Bukkit.isStopping()` as owned (THREADING rule 8),
log a refusal once per runtime, and keep inventory's `settled` hook (it is the only part that is
genuinely new; it counts pending closes so listeners unregister last). Make `sculk-inventory`,
`sculk-dialogs`, `sculk-presentation` depend on `sculk-paper` (MODULES.md already says
`sculk-presentation` does; its `build.gradle.kts` does not, so that is also doc drift).
`ModuleRules.kt` needs no change: these are platform modules, and `sculk-paper` is not in `NEUTRAL`.

Effort: M. Breaking: no (internal behaviour). Delete 2 files and about 9 call-site copies.

### 1.2 Entry points have no common shape (high)

| Module | How you get one | Takes |
| --- | --- | --- |
| menus | `Menus(plugin, scope)` class, `Menus.kt:39` | `Plugin`, `ResourceScope` |
| dialogs | `Dialogs(plugin, text)` class, `Dialogs.kt:60` | `Plugin`, `Text`; no scope at all |
| hud | `Huds(plugin, scope, placeholders, text)` class, `Huds.kt:49`; a second 5-argument constructor adds `boards` (`Huds.kt:58-67`) | `Plugin`, `ResourceScope` |
| npcs | `Npcs(runtime, text, drawings)` class, `Npcs.kt:59` | `PaperRuntime` |
| scenes | `Scenes(plugin, scope: SculkScope, placeholders, text, texts)` function, `Scenes.kt:125` | `Plugin`, `SculkScope` |
| effects | `Effects(runtime, scope: SculkScope, budget)` function, `Effects.kt:80` | `PaperRuntime` |
| entity | `Entities(runtime, text)` function, `Entities.kt:197` | `PaperRuntime` |
| world | `Worlds(runtime)` function, cached in `runtime.services`, `Worlds.kt:132` | `PaperRuntime` |
| chat | `Chat(runtime, ..., scope)` function, `PaperChat.kt:38` | `PaperRuntime` |
| loot | `PaperLoot(plugin, random)` public class, `PaperLoot.kt:28` | `Plugin` |
| advancements | `PaperAdvancements(server)` public class, `Advancements.kt:38` | `Server` |
| recipes | `Recipes(server)` class, `Recipes.kt:40` | `Server` |
| connections | `PaperConnections(sculk)` public class | `PaperRuntime` |

The guides show it: `Menus(this, sculk.scope.resources)`, `Dialogs(this)`, `Npcs(sculk)`,
`Scenes(this, sculk.scope, placeholders)`, `Effects(sculk)`, `PaperLoot(plugin)`,
`Recipes(server).register(sculk.scope.resources, ...)`, `PaperAdvancements()`. A plugin author has to
remember which wants `this`, which wants `sculk`, which wants a `ResourceScope` and which a
`SculkScope`. `Worlds` is the only one that caches per runtime, so the others can be created twice
(two listeners, two sets of state; `Dialogs` guards this with a static set, see 3.1).

Suggested change: one rule. Every service is `Name(runtime: PaperRuntime, scope: SculkScope = runtime.scope, ...)`,
returns the same instance per runtime for the default scope (the `Worlds` pattern, through
`runtime.services`), and the public type is an interface or a final class with an internal
constructor. Sketch, before and after:

```kotlin
// before
val menus = Menus(this, sculk.scope.resources)
val dialogs = Dialogs(this)
val huds = Huds(this, sculk.scope.resources, placeholders)
val scenes = Scenes(this, sculk.scope, placeholders)

// after
val menus = Menus(sculk)
val dialogs = Dialogs(sculk)
val huds = Huds(sculk, placeholders)
val scenes = Scenes(sculk, placeholders)
```

`Text` and `PlaceholderRegistry` become defaults read from the runtime service registry when one is
registered (a `Theme` per plugin is a per-plugin decision, not per-service), still overridable by named
argument. The 5-argument `Huds` constructor goes away: `Huds(sculk, placeholders, boards = ...)`, and
see 1.3 for auto-detecting boards.

Effort: M. Breaking: yes for `Menus`, `Dialogs`, `Huds`, `Scenes`, `PaperLoot`, `PaperAdvancements`,
`Recipes`. Pre-6.0, so it is free; keep `Plugin`-based constructors only if a test seam needs them
(inventory's `FakeServer` tests use the `Plugin` one, so keep it `internal`).

### 1.3 The opt-in `*-packets` modules disagree, and each makes its own packet engine (high)

- `find` signatures: `PacketNpcs.find(runtime, scope, replacesMannequins, range)`,
  `PacketBoards.find(plugin, runtime, scope)` (`PacketBoards.kt:90`),
  `PacketSceneTexts.find(plugin, runtime, scope)` (`PacketSceneTexts.kt:111`),
  `PositionalWaypoints.find(runtime, scope)` (`PositionalWaypoints.kt:54`). `plugin` and `runtime` are
  redundant (`runtime.plugin`).
- Each `find` calls `Packets(runtime, scope)`, which builds a new `PacketEngine` over a new backend
  (`Packets.kt:162-168`, `PacketBackendLoader.load` instantiates the provider every time). A plugin that
  uses boards, NPCs, scene text and waypoints gets four engines and, with PacketEvents, probably four
  listeners decoding the same packets (verify whether `start` registers per engine). Each engine also
  keeps its own `lastUse` and `clickBudgets`, so the per-viewer click budget is per module, not per viewer.
- Wiring differs for the author: `hud.mdx:205` uses `PacketBoards.find(...).fold({...},{...})` and a
  special `Huds` constructor; `npcs.mdx:183` uses `when (val drawings = PacketNpcs.find(sculk))` and
  `Npcs(sculk, drawings = ...)`. Same idea, two spellings and two experimental seams (`HudBoards`,
  `NpcDrawings`, `ViewerTexts`).

Suggested change:

1. `Packets(runtime)` cached in `runtime.services` for the default scope (like `Worlds`), so there is
   one engine and one backend per plugin.
2. One signature for every companion: `find(runtime: PaperRuntime, scope: SculkScope = runtime.scope, ...options)`.
3. Auto-detection. When `sculk-presentation-packets` is on the class path, `Huds(sculk, ...)` uses it
   on Folia without any code. Same for `Npcs` and `Scenes`: a service lookup through the registry
   (`runtime.services.find(HudBoards::class)`), registered by the packets module's own `install(runtime)`
   or found by `ServiceLoader`. Keep the explicit parameter for tests and for choosing differently.
   Result for the author: add the dependency, nothing else.

Effort: M. Breaking: `find` signatures only (all experimental). Non-breaking cache change is S.

### 1.4 "Showing", "session", "handle": five ownership models for what a viewer has open

| Idea | Name | Owner and cleanup |
| --- | --- | --- |
| open menu | `MenuSession`, plain class, in `Menus.sessions` | `Menus` scope close, `InventoryCloseEvent` |
| anvil / sign prompt | private `Open` in `NativeViews.kt:186`, `SignPrompts.kt:143`, keyed by UUID, own quit listeners | quit listener each |
| dialog | `DialogShowings.Showing`, static, keyed by UUID (`DialogShowings.kt:34`) | quit listener, `PluginDisableEvent` |
| HUD | `PlayerHud`, `Huds.huds` | `Huds` scope close, quit listener |
| scene / NPC | `Scene` / `Npc` as `SculkHandle` with a scope | scope close |

Menus and prompts both register `PlayerQuitEvent` separately inside `NativeViews` and `SignPrompts`
(and `Menus` relies on `InventoryCloseEvent`). Fifteen modules register their own quit listener
(`PlayerQuitEvent` appears in 15 main files). It works, but every module re-solves "what happens to my
per-player state when they leave".

Suggested change: a `PlayerScope` (THREADING.md lists it, "arrives with the modules that own those
lifetimes") owned by `sculk-paper`: `runtime.playerScope(player)` closes on quit and on runtime close,
and per-player state registers `onClose` instead of a map plus a listener. Menus, prompts, dialogs and
HUDs become children of it. Today's `forget(uuid)` methods become `scope.onClose { ... }`.

Effort: L (touches every module). Breaking: no. Do it after items 1 to 3 and after confirming the
`PlayerScope` design with the rest of the framework; I would not start it before 6.0 unless the scope
already exists elsewhere (verify in `sculk-coroutines`).

Related: the `EntityStates` reconcile pattern in `sculk-effects/PaperScreens.kt:15-50` is exactly
what `PlayerHud.wakeAt`, `Menus` retitle/settling flags (`Menus.kt` `retitling`, `settling`) and
`PacketNpcs` per-viewer redraw approximate by hand. Promote it to a shared internal helper if a second
user appears; do not rewrite working code only for that.

### 1.5 Answer-once semantics are implemented four times

| Where | Mechanism |
| --- | --- |
| menu click | `leaving` flag plus `fresh` slot set (`Menus.kt`, `MenuSession.click`) |
| anvil prompt | `AtomicBoolean` in `NativeViews` ("exactly once, never together with onCancel") |
| sign prompt | `AtomicBoolean` in `SignPrompts` (same wording) |
| dialog | `DialogShowings.press` with `showing.answered.compareAndSet` and "latest showing counts" |
| chat click callback | `CallbackRegistry` (uses, lifetime, player, permission) |

The prompt contract is the same everywhere ("`onAnswer` runs on the player's thread exactly once and
never together with `onCancel`") but each module owns the CAS. The callback registry in `sculk-text` is
a fifth, more complete, version.

Suggested change: an internal `AnswerOnce<T>` (answer or cancel, whichever first, thread-safe, settled
hook) in the shared helper module of 1.1, used by the anvil, sign and dialog paths. Expose one
coroutine entry on top (see 5.1). Keep `CallbackRegistry` as is; it is for text clicks.

Effort: S for the helper, M to adopt. Breaking: no.

### 1.6 Click rate limiting is implemented three times

`sculk-scenes/.../ClickGate.kt:12-37` (per player, per interaction and action, with pruning),
`sculk-npcs/.../NpcInternals.kt:13-31` (per player cooldown), `sculk-packets-api/.../ClickBudget.kt`
(token bucket plus flood kick). Different algorithms for the same job, and the two cooldown classes
even share a name, `ClickGate`, in different packages.

Suggested change: one `PerPlayerCooldown(clock)` in `sculk-coroutines` or `sculk-paper`; let scenes
and NPCs use it. `ClickBudget` stays because it is flood protection, not a cooldown. The NPC click
path already goes through packet clicks where drawn by packets, so check for a double limit there
(verify in `PacketNpcs`).

Effort: S. Breaking: no.

Also in this family: `PaperClickCallbacks` lives in `sculk-chat` (`PaperClickCallbacks.kt:27`, the
interface in `sculk-text`). Anyone who wants a clickable message, a clickable book page or a dialog
that falls back to chat must depend on the whole chat module to get the Paper implementation.
Move it to `sculk-paper` (it needs only the runtime and `PaperCustomClicks`). Effort M, breaking
(package) but it is `@SculkExperimental`.

### 1.7 Per-viewer text has four representations

- Scenes: `perViewer = true` on a node, rendered with relational placeholders, plus the `ViewerTexts` seam (`SceneSpec.kt:292`).
- NPCs: `nameFor: (Player) -> NpcText` (`NpcSpec.kt:130, 218`), where `NpcText.values` is `Map<String, String>` (`NpcSpec.kt:18`).
- HUD: `PerViewer<T>.forViewer(UUID)` fun interface (`HudBoards.kt:34`), fed by relational placeholders.
- Chat: `ChatFormat { sender, viewer -> template }`.

Inconsistent value types too: menus, dialogs, `Huds.title`, books use `Map<String, Any?>` through
`Text.placeholders`; `NpcText` accepts only `String`. A plugin author who learns `values = mapOf("price" to price)`
in a dialog is surprised that an NPC name rejects a number.

Suggested change: `NpcText` takes `Map<String, Any?>` like everything else (or is removed in favour of
a `Template` value type in `sculk-text` that all of them share: `Template("<primary><name>", "name" to x)`).
Document one rule for per-viewer rendering: "write relational placeholders; Sculk does the per-viewer
fan-out". Keep the seam interfaces; they are the right extension points.

Effort: S for `NpcText`, M for a shared `Template`. Breaking: small (experimental).

### 1.8 Naming

- Builders: `menu<S>(...)`, `dialog(title){}`, `hud{}`, `npc(...)`, `scene{}`, `textPrompt(title){}`,
  `signPrompt{}`, `tradeMenu`, `tabMenu` all lower-case functions with a `*Builder` class. Consistent;
  good. Exceptions: `Recipes` uses `shaped {}`/`shapeless {}` builders on a class (fine), `Loot` uses
  constructor objects (`LootRule(...)`, `LootEntry(...)`) with no builder. Pick one for loot before release.
- `Paper*` implementation classes are public in some modules (`PaperLoot`, `PaperAdvancements`,
  `PaperBooks`, `PaperTabListEntries`, `PaperClickCallbacks`, `PaperConnections`) and internal in others
  (`PaperScenes`, `PaperEffects`, `PaperEntities`, `PaperWorlds`). The second group is better: the public
  surface is the interface and a factory function.
- `DialogInput.Text` collides with `studio.sculk.text.Text` inside `studio.sculk.dialog` (the file needs
  qualified names; `Dialogs(plugin, text: Text)`). Rename to `DialogInput.TextField`. Breaking, experimental-friendly.

### 1.9 Refusal reporting: result type versus exception

The split is mostly principled: `SculkResult` for things the environment can refuse, exceptions for
programmer errors. Two real gaps:

- `Menus.prompt` and `Menus.trade` return `Unit` and cannot report "player offline" or "menus shut down"
  (`Menus.kt:80-100`), while `Menus.sign` returns `SculkResult<Unit>`. Make all three return the same.
- `Dialogs.show` returns `SculkResult<Unit>` that is `ok()` before anything shows (`Dialogs.kt:111-136`:
  the real show runs later on the player's thread). Callers cannot learn that the player left or the
  plugin was disabling. Either document "accepted" precisely or return a handle (see 5.1).

---

## 2. Duplication, dead code, over-exposed API

### 2.1 Byte-identical file in both packet backends

`sculk-packets-packetevents/.../PaperViewers.kt` and `sculk-packets-protocollib/.../PaperViewers.kt`
differ only on line 1 (the package). 131 lines of Paper-side viewer lookup, reach, kick, real-block
resend and chunk-send reflection. Both modules depend on `sculk-paper`; neither backend is allowed to
depend on the other (ModuleRules: owners of `com.github.retrooper` and `com.comphenix`).

Suggested change: a `sculk-packets-paper` module (depends on `packets-api`, `paper`) holding
`PaperViewers`, used by both backends. It is not the neutral `packets-api`, so it does not break the
"no platform types" rule. Alternative with less structure: put it in `sculk-paper` under `studio.sculk.paper.packets`
as `@SculkInternal`. Effort S. Breaking: no. (Also check the two `*Backend.kt` files, 571 and 603 lines,
for the same copy-paste in packet-decode helpers; I did not diff them.)

### 2.2 Capability probing: six hand-written variants

`PaperCapabilities` already has `DIALOGS`, `MENU_TYPES`, `MANNEQUINS`, `POST_EFFECTS`, `REMOVAL_REASONS`
(`PaperPlatform.kt:91-117`), and `Npcs` reads them (`Npcs.kt:94`). Others re-probe:

- `Dialogs.kt:205`: `Class.forName("io.papermc.paper.dialog.Dialog")` instead of `PaperCapabilities.DIALOGS`
- `sculk-effects/Adapters.kt:50-71`: own `classExists`, `methodExists`, `fieldExists`, `load`
- `SignPrompts.kt:122-130`, `PaperClickCallbacks.kt:117-120`, `ItemCompiler.kt:59-93`, `NewerApi.kt:32-113`,
  `Huds.kt:187` (`exists`), `PaperConnections` adapters

Consequences: `/sculk doctor` and `FakeRuntime` capability toggles do not see these features, and a
test cannot force "no dialogs" through the runtime (inventory has to expose `SignAdapters.forced`).
Suggested change: add `SIGN_EDITOR`, `CUSTOM_CLICKS`, `COMBAT_COMPONENTS` etc. as capability keys with
their probe in `PaperCapabilities`, and one `AdapterLoader.load<T>(className)` in `sculk-paper`. Adapters
get picked by `runtime.capabilities[...]`. Effort S to M. Breaking: no.

### 2.3 Dead or duplicate public surface

- `DialogSpec.body: List<String>` and `DialogSpec.contents: List<DialogBody>` (`DialogSpec.kt:245-249`):
  `body` is a derived view of `contents` that drops items. Two accessors for one concept; drop `body`.
- `Menus.open` on `Menus` and `MenuClick.open` / `MenuControl.open`: three doors to open a menu, fine,
  but `MenuControl` is an interface used by one implementation (`MenuSpec.kt:73`); inline it.
- `HudBoards`, `NpcDrawings`, `ViewerTexts`, `MannequinAdapter`, `SignAdapter`, `DialogAdapter`: SPI
  interfaces marked `@SculkInternal` or `@SculkExperimental` and public. `@SculkInternal` ones are fine
  (the adapters source set is a separate compilation); confirm the ABI check excludes them as intended
  (`DialogPress` and `DialogAdapter` are absent from `sculk-dialogs/api/*.api`, so it does).
- `Menus.open` property (`public val open: Collection<MenuSession<*>>`, "for diagnostics") and
  `Npcs.spawned`: public mutable-snapshot accessors for diagnostics. Hook them to the Doctor or make
  them `internal`.
- Two `Geometry.kt` files (`sculk-effects` and `sculk-scenes`), `Rotation` in scenes and `Rotation3d`
  in effects, `Vec3` in scenes next to `EntityPosition`/`Origin` elsewhere. Check whether scenes should
  reuse effects' `Rotation3d` (scenes depends on effects). Verify before touching; they may differ on purpose.
- `sculk-presentation` has `ClientScreens.kt` (tab entries, books, toasts) while `sculk-effects` has
  `PaperScreens.kt` (post effects, waypoints). "Screens" names two different things. Rename the effects
  one `PaperClientEffects` or the presentation one `PaperTabEntries`.

### 2.4 Over-large files that hide duplication

`PaperScene.kt` 762 lines, `PaperConnections.kt` 512, `Huds.kt` 609, `NpcEngine.kt` 461, `ChatEngine.kt` 451,
`PacketEngine.kt` 438, `Menus.kt` 458. Not a defect by itself, but `PaperScene.kt` and `PaperConnections.kt`
each contain several nested classes with their own state; splitting by responsibility would also make the
thread-hop cleanup in 1.1 easier to review.

---

## 3. CLAUDE.md rule violations and correctness smells

### 3.1 Process-wide mutable state in `sculk-dialogs` (violates "no global state across plugins")

`DialogShowings` (`object`, `latest = ConcurrentHashMap<UUID, Showing>`, `DialogShowings.kt:34`),
`DialogTrails` (`object`, `trails`, `DialogTrails.kt:22`) and `RegisteredDialogs` (`object`, `entries`
and `listening`, `RegisteredDialogs.kt`) are singletons. Consequences:

1. On a server where a plugin ships Sculk unrelocated, or on Velocity where class loaders share, two
   plugins share one table: `DialogShowings.clear()` in `onDisable` of one plugin (`RegisteredDialogs.kt`
   `onDisable` handler) wipes the other plugin's showings. Doctor SD1xx warns about unrelocated Sculk, so
   this is a known risk, but this module is the one place where the risk becomes behaviour.
2. `Dialogs` has no `ResourceScope` and does not close with the runtime. Cleanup depends on a
   `PluginDisableEvent` listener, while the guide and `THREADING.md` say everything ends with its scope.
   Paper fires the event before `onDisable`; that is the very ordering `Sculk.attach` documents as the
   reason the runtime cannot close itself.
3. A second `Dialogs` for the same plugin silently shares the first one's `act` closure (the comment says
   "One listener per plugin"), including its `Text`. Two themes in one plugin do not work and nothing says so.
4. Statics make `lincheckTest` (`DialogShowingsLincheckTest.kt`) and unit tests share state across tests.

Suggested change: make `DialogShowings`, `DialogTrails` and the registered-dialog table fields of `Dialogs`
(bootstrap registration stays static, because bootstrap runs before any `Dialogs` exists; bridge it with
a per-plugin holder keyed by `Plugin` that `Dialogs` adopts). Close through the scope (1.2). Effort M.
Breaking: no.

### 3.2 `Menus.nextTick` can throw and can lose a task (`Menus.kt:123`)

`player.scheduler.run(plugin, { if (!shutDown) action() }, null)` has no `IllegalPluginAccessException`
handling and ignores the `null` return that means the player was retired. `prompt`, `trade` and `sign`
therefore throw from any caller that runs while the plugin disables, while `open`, `update` and `close`
go through `onOwner` and do not. Fixed by 1.1.

### 3.3 Swallowed exceptions

- Five silent `catch (_: IllegalPluginAccessException)` blocks (list in 1.1). Rationale is valid (the
  work is moot) but the result is nothing in the log and no way to tell "refused" from "ran".
- `PacketBoards.kt:122-133` wraps every read of the main scoreboard in `runCatching { ... }.getOrDefault(...)`.
  That also swallows genuine failures (`Throwable`, including `OutOfMemoryError` through `runCatching`'s
  `Throwable` catch). Catch the one exception Folia raises, log once.
- Pattern `catch (failure: Exception)` around author callbacks is correct and logged
  (`Menus.kt:419, 430`, `Dialogs.kt:162`, `ChatEngine.kt:392`). Good. Note none rethrow
  `CancellationException`, which is fine because those callbacks are not `suspend`; it becomes a bug the
  moment 5.1 adds suspend handlers. Plan for it.
- `ChatFilters.AntiSpam` returns hard-coded English strings ("You are sending messages too quickly.",
  "You already said that.", `ChatFilters.kt:111-116`). Every other module renders through `Text` and the
  translation system. Make them translation keys with the English as default.

### 3.4 Testing rule: where fakes live, and which services have none

CLAUDE.md: "Every interface a consumer calls ships a fake in `sculk-testkit` (published...)".
MODULES.md and the code: fakes live in a `testing` package inside each feature module (`FakeChat`,
`FakeScenes`, `FakeEffects`, `FakeEntities`, `FakeWorlds`, `FakeLoot`, `FakeAdvancements`,
`FakeToasts`...), and `sculk-testkit` holds only neutral ones (`FakePackets`, `FakeConnections`,
`FakeClickCallbacks`...). The two documents disagree, and the code follows MODULES.md. Pick one and
fix the other; I recommend the `testing` package rule (testkit is neutral and cannot see Paper types), so
reword CLAUDE.md.

Services with no fake a consumer can use:

- `Menus` (a final class with a `Plugin` constructor). The module's own `FakeServer`
  (`sculk-inventory/src/test/.../FakeServer.kt`, 329 lines: players, views, a tick scheduler, a real event
  bus) is exactly the missing fake, but it is test-only. A plugin author cannot unit-test a menu's click
  logic without a server.
- `Dialogs`, `Huds` (only `FakeBooks`, `FakeTabListEntries`, `FakeToasts` exist), `Npcs` (guide has no
  testing section), `Recipes`, `CustomItems`.

Suggested change: publish `studio.sculk.inventory.testing.FakeMenus`
(`open(player, spec, state): FakeMenuSession` with `click(slot)`, `shown`, `title`, `state`),
`FakeDialogs` (`show` records, `press(buttonIndex, answers)`), `FakeHuds` and `FakeNpcs`. For this to be
possible `Menus`, `Dialogs`, `Huds` and `Npcs` need to be interfaces (or open) with a factory function, as
scenes, effects, entity and world already are. This lines up with 1.2. Effort M per module.
Breaking: only where the class type is referenced directly.

### 3.5 Race and region smells (all minor; none confirmed as a bug)

- `Menus.shutDown` is `@Volatile` and the session set is concurrent, and the comment explains the
  register-versus-close order. Good. `MenuSession.rendered/handlers/keys/title` are plain `var`s,
  documented "player thread only", but `show()` is reachable from `Menus.open` on any thread through
  `onPlayer`, which hops, so the contract holds. One gap: `MenuSession.state` is `@Volatile` but
  `shown` (internal, for tests) reads `rendered` without the hop; fine for tests only.
- `PaperScenes.online` (`PaperScenes.kt:49`) and `PaperEffects.online` (`PaperEffects.kt:43`) hold `Player`
  objects in `ConcurrentHashMap<UUID, Player>`. They are removed on quit, so no leak, but a `Player` held
  past a world change or a Folia region move is stale for ownership. Hold `UUID` and look up through
  `Bukkit.getPlayer` at use, as `PacketSceneTexts.onPlayer` already does.
- `MenuListener.onClickLast` (MONITOR) mutates the cancel flag (`Menus.kt` `onClickLate`), where Bukkit
  documents MONITOR as read-only. It is a deliberate defence against other plugins un-cancelling, with a
  log line, and it works, but note it in the docs as a known deviation and check it is not what other
  plugins' anti-dupe code reacts to.
- `Huds.kt:115` `huds.put(player.uniqueId, hud)?.close()` closes the previous HUD from whichever thread
  `show` was called on, not the player's. `PlayerHud.close` is probably hop-safe (it uses `onOwner`),
  verify.
- `NpcEngine` (packets) keeps `following`/`shown` as plain `HashMap`/`HashSet` next to concurrent maps
  (`NpcEngine.kt:227-229, 361-362`). Their KDoc must say which thread owns them; I did not find it. Verify.
- `ChatFilters.purge` is O(n) every 256 checks inside a chat event thread. On a 1000-player server at
  one message a second each, that is a scan of up to n histories every quarter second on async chat
  threads. Fine at that size; switch to per-entry expiry if it grows.

### 3.6 Doc drift in MODULES.md

- `sculk-presentation` lists `paper` as a dependency; the build file does not have it (1.1 would fix this).
- `sculk-inventory` row says "anvil prompts and trade menus"; the sign prompt (`@SculkExperimental`) is in the
  status text only. Fine, but `Menus.sign` is the only experimental method on a stable class; mark the
  class's KDoc accordingly.

---

## 4. Platform, Folia and threading

### 4.1 Rule 12 compliance is good, with one watch item

`PacketBoards` reads only the main board and sends packets (so it runs on the player's thread). The
presentation `OwnerTasks.onGlobal` exists for Canvas scoreboard writes. Both are correctly reasoned.
The watch item: `Huds.kt:81` runs `names.sweep()` in `init` when `SCOREBOARDS` (verify it does not
touch the scoreboard from a non-global thread on Canvas when `Huds` is built off the main thread).

### 4.2 Shutdown semantics are right but inconsistently executed

THREADING rule 8 (inline at shutdown, nothing scheduled runs) is implemented well in `Menus.closeAtShutdown`,
`PaperEffects.finallyOn`, `PaperScene.remove` and presentation's `isStopping()` shortcut, each with its
own variation (1.1). Unify so all behave the same.

### 4.3 Wrong-thread reporting: three behaviours for one situation

- `sculk-entity` throws `WrongContextException` through `requireOwner` (`Equipment.kt:75-78`). Matches `SculkExecutor.requireContext`.
- `sculk-advancements` uses `check(server.isOwnedByCurrentRegion(...))` which throws `IllegalStateException` (`Advancements.kt:55`).
- `sculk-world` `RayTraces` uses `check(...)` as well (`RayTraces.kt:173`), but also offers a suspending variant that hops (good).
- Menus, dialogs and HUD silently hop. That is friendlier, but THREADING rule 11 says "Sculk checks in
  development mode" for inventory work and nothing in `sculk-inventory` references development mode
  (grep found no use of `developmentMode`/`isDevelopment` in the UI modules).

Suggested change: move `requireOwner(entity, operation)` to `sculk-paper`, use it in advancements and
rays so all three throw `WrongContextException`, and give `Menus` a runtime (1.2) so it can warn in
development mode when `player.openInventory` is about to run off-thread. Effort S. Breaking: exception
type changes from `IllegalStateException` to `WrongContextException` (check it extends it; if not, keep
a common supertype).

### 4.4 Blocking

No `.join()`, `.get()`-on-future, `Thread.sleep` or `runBlocking` in main sources of these modules. Skin
lookup (`SkinCache`) runs on the async dispatcher. Good.

---

## 5. Developer experience against the competition

### 5.1 Menus and dialogs (vs InvUI, triumph-gui, IF)

Where Sculk is ahead: state-driven diffed rendering, a locked interaction policy that re-cancels after
other plugins, double-click protection (`leaving`, `fresh`), tab and scroll menus over live lists, anvil
and sign prompts, trade menus, tested against real clients. InvUI's `notifyWindows()` and triumph's
`update()` are manual refreshes; Sculk's `update { }` is nicer.

Gaps an author will feel:

1. No `suspend` anywhere in `sculk-inventory`, `sculk-dialogs`, `sculk-presentation` (grep: 0 `suspend`,
   0 `launch`), in a framework that sells coroutines. A click handler that loads from the database has to
   build its own scope and hop back:

   ```kotlin
   // today (you wire the scope and the hop yourself)
   slot(13, item) { scope.launch { val gold = repo.balance(player.uniqueId); update { it.copy(gold = gold) } } }

   // proposed: handlers run in the session's scope, update() hops for you
   slot(13, item) { launch { val gold = repo.balance(player.uniqueId); update { it.copy(gold = gold) } } }
   // and for prompts
   when (val answer = menus.ask(player, textPrompt("Name") { check(::validName) })) {
       is Answer.Given -> rename(answer.value)
       Answer.Cancelled -> Unit
   }
   val form = dialogs.ask(player, spec)   // suspend, returns DialogResponse? and ends on quit
   ```

   `MenuClick.launch` is a child of the session scope (cancelled on close), the same for `DialogResponse`.
   `ask` is built on the answer-once helper from 1.5 and `SculkResult.UnsupportedCapability` for old servers.
   Effort L, additive. This is the single biggest DX win in the area and fits the library's identity.
2. Slot addressing is raw ints (`slot(11, ...)`, `at(row, column)` returns an int). InvUI's structure
   strings are the community favourite:

   ```kotlin
   // proposed, additive
   render { state ->
       pattern(
           "#########",
           "#...a...#",
           "####n####",
       ) { char ->
           when (char) { '#' -> filler; 'a' -> add { update { it.copy(count = it.count + 1) } }; 'n' -> next() }
       }
   }
   ```
3. `menu<S>()` forces a state type even for a static menu (`menu<Unit>`). Add `menu(layout) { }` returning
   `MenuSpec<Unit>`.
4. No sound, cooldown or "click confirmed" helper on `MenuClick`; every shop menu rewrites them.
5. `Dialogs` has the richest feature set among comparable libraries (inputs, registered dialogs, list
   dialogs, back-stack). The typed `response[input]` read next to `response.text("key")` is two ways of
   doing the same thing; keep `response[input]` as the primary in the guide and mark the string forms as
   the lower-level path.
6. Menus do not auto-handle `Player` going offline for async work started in a handler (see 1).

### 5.2 HUD (vs FastBoard, TAB)

Sculk's recorded-dependency redraw, per-surface `showWhen`, diffing, conditions and per-viewer nametags
(through packets on Folia) beat FastBoard's manual `updateLines`, and TAB's config-file-only model for
code authors. Gaps:

- No auto-show: every plugin writes `listen<PlayerJoinEvent> { huds.show(it.player, layout) }`. Offer
  `huds.default(layout, showWhen = ...)` that follows join and quit. Effort S.
- `HudBoards` is not mentioned in `hud.mdx` (0 matches) though it is a public experimental seam.
- A sidebar is limited to 15 lines with `Component` text; line scoring and a fixed width helper
  (`sculk-text` has glyph metrics) are not offered. A `sidebar { line(...) ; line(...) }` block form would
  read better than `vararg lines: String`.

### 5.3 Scenes and NPCs (vs DecentHolograms, FancyHolograms, FancyNpcs, Citizens)

Sculk: immutable specs, diffed updates with client interpolation, anchors that follow, per-viewer
text, click boxes, animation tracks, mannequins with a packet fallback. Competitors are command and file
driven with persistence and per-entity UI editors; those are plugin features, not library features, so I
would not copy them. What an author compares on:

- Persistence: none. Authors of hologram/NPC plugins need to save `NpcSpec`/`SceneSpec` to config. A
  `serializer` for the specs in `sculk-config` terms (`@Serializable` specs) would make "load my NPCs
  from `npcs.yml`" three lines. Effort M, high value for the premium-plugin use case. Verify whether
  `NpcSpec` is serialisable today (the builder holds lambdas such as `nameFor` and `onClick`, so a data
  half would need to be split out).
- Citizens-style traits (walk paths, look at nearest player): `LookAt` exists; pathing for NPCs does not
  (entities have `walkTo`). Out of scope for 6.0, say so in the guide.
- `Npcs` is `@SculkExperimental` while the guide presents it as the main NPC API; fine, but state the
  exit criterion.

### 5.4 Chat (vs ChatControl, VentureChat)

Sculk: signed-message-safe renderer, per-viewer formats, channels, filters, mentions, relay hook, fake.
Missing compared with VentureChat/ChatControl and cheap to add in the same module: private message and
reply helpers (`Chat.whisper`), ignore lists (`MuteCheck` is a mute hook only), per-channel cooldown,
a `ChatCommands` helper that registers `/channel`, `/msg` through `sculk-commands` (that would add a
dependency `chat` to `commands`, so make it a separate `sculk-chat-commands`, or document the recipe).
Also see 3.3 for hard-coded English in `AntiSpam`.

### 5.5 Packets (vs PacketEvents, ProtocolLib)

Sculk's typed model plus guards plus virtual entities per viewer is nicer than raw wrappers for the
common 80 percent, and `canSend` is a good capability story. Gaps: only a modelled subset is decoded
(by design); there is no "raw" escape hatch to the backend's wrapper (verify `Packets` exposes the
backend object for the other 20 percent). Authors will want `packets.raw<PacketEventsApi>()` returning
`SculkResult`. Effort S.

### 5.6 Items and recipes (vs ItemsAdder, Nexo style APIs)

`ItemSpec` to data components, `ItemRef` for config and `CustomItemSource` over ItemsAdder, Nexo,
Oraxen and CraftEngine is better than any single competitor API; one-line resolution from config is the
key win. Check that `ItemRef` parses `itemsadder:ns:id`, `nexo:id`, `minecraft:diamond` in one string
(`ItemRef.kt`, 45 lines; I did not read the grammar). `Recipes.kt` refuses forgeable exact ingredients,
which is a real security feature to publicise.

---

## 6. Docs gaps and guide accuracy

- `hud.mdx`: no mention of `HudBoards` or of the public experimental `PerViewer`. Add a short
  "Writing your own boards" section or mark them internal.
- `menus.mdx`, `dialogs.mdx`, `npcs.mdx`: no "Testing" section (scenes, chat, effects, entities, connections have one).
  Blocked by 3.4.
- `world.mdx`: `PlayerBorder`, `PlayerFiles` and `ChunkTicket` appear only by lowercase use (ticket) or not
  at all; `PlayerFiles` is mentioned as `WorldStorage.playerFiles(...).data` in the storage section. Fine,
  but give `PlayerBorder` an example.
- `connections.mdx`: `ClientInfo` is not named (the section "Client information" exists, so likely a
  naming mismatch only; verify).
- Constructor spellings in guides will all change with 1.2; do one docs pass then. Grep targets:
  `Menus(this`, `Dialogs(this`, `Huds(this`, `Scenes(this`, `PaperLoot(plugin`, `PaperAdvancements(`,
  `Recipes(server)`.
- Docs inconsistently show two ways to handle `find`: `.fold(...)` in `hud.mdx` and `when (val drawings ...)` in
  `npcs.mdx`. Choose `fold` or `getOrNull()` after 1.3 and use it in both.
- `guides/entities.mdx`: no `Tracking` section although `Tracking.kt` is public; it is covered through
  "An `EntityHandle` follows its entity" (line 136), so this is a naming gap only.

---

## 7. Suggested order of work

1. 1.1 shared thread-hop helper (and 3.2, 3.3 silent catches go with it).
2. 2.1 shared `PaperViewers`; 1.3 `Packets` cache; unify `find` signatures.
3. 2.2 capability keys and adapter loader; 4.3 `requireOwner`.
4. 1.2 entry-point shape (the breaking pass, one commit per module, then one docs pass).
5. 3.1 dialogs state; 1.6 click limiter; move `PaperClickCallbacks`.
6. 3.4 fakes for menus, dialogs, HUD, NPCs; rewrite the CLAUDE.md sentence.
7. 5.1 coroutine handlers and `ask`, pattern layouts.
8. 1.4 `PlayerScope` only if the scope hierarchy lands in `sculk-coroutines` first.

Items 1 to 3 are safe to hand to one engineer in a day each and need no ABI changes beyond
`@SculkInternal` additions. Items 4 and onwards change committed ABI dumps; run `./gradlew updateKotlinAbi`
in the same commit, per CLAUDE.md.
