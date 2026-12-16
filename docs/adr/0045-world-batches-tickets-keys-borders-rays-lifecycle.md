# ADR-0045: Region batches, chunk tickets, world keys, borders, rays and world lifecycle in sculk-world

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

ADR-0034 shipped the first slice of `sculk-world`: game rules, clocks and timelines. `MODULES.md`
still listed the rest: region-partitioned batches, chunk tickets, world keys and name migration,
borders, ray tracing, and world creation and unloading. `THREADING.md` left one gap open: per-chunk
dispatch, and loading chunks before a batch edits them. Reading the jars with `javap` on Paper 1.21.4,
26.1.2 and 26.3, Folia 26.3 build 30 and Canvas 26.3 build 1058 established:

- **World lifecycle.** Folia's `CraftServer.createWorld` and `unloadWorld(World, boolean)` throw
  `UnsupportedOperationException` without a message. Canvas creates worlds only on the global tick
  (`TickGuard.ensureGlobalOrStartup`). Its synchronous `unloadWorld` throws ("Unsupported in region
  threading"), and it offers `Server.unloadWorldAsync(World, boolean, Consumer<WorldUnloadResult>)`,
  which must also run on the global tick. That call reports a typed reason: players present or
  joining, already unloading, primary world, event cancelled, shutting down. Paper throws "Cannot
  create additional worlds on STARTUP".
- **Chunk tickets.** `addPluginChunkTicket` and `removePluginChunkTicket` have no thread check. On
  1.21.4 adding a ticket calls `getChunkAt`, a synchronous load. On disable, Paper's
  `PaperPluginInstanceManager` calls `removePluginChunkTickets(plugin)` in every world. Bukkit counts
  no holders: one remove drops the ticket, however many callers added it.
- **Storage.** Up to 1.21.11 every world has its own folder: `world_nether/DIM-1`,
  `world_the_end/DIM1`, with players in `world/playerdata`. From 26.1 the level is one folder:
  `world/dimensions/<namespace>/<path>/`, with players in `world/players/{data,advancements,stats}`.
  At startup, and for worlds created through the API, Paper migrates old folders into the new layout
  (`io.papermc.paper.world.migration`). Worlds keep their Bukkit name (`world_nether`), and
  `Server.getLevelDirectory()` exists from 26.1.2. `WorldCreator.ofKey` and `ofNameAndKey` exist on
  every anchor.
- **Borders.** `CraftWorldBorder` has no thread check and enforces its ranges: size 1 to 5.9999968E7,
  centre within ±2.9999984E7. The warning time is in seconds on the floor API, and 26.3 adds a ticks
  variant. A player border made by `Bukkit.createWorldBorder()` is virtual. Paper sends size, lerp,
  centre, warning delay and warning distance packets when it is set on a player, and each later
  change as it happens.
- **Rays.** The `World.rayTrace*` methods check only their arguments. On a regionized server they
  read whichever chunks the ray crosses, so a ray that leaves its region reads another thread's data.

## Decision

- **One `Worlds` service for what holds server state.** Tickets, batches, creation and unloading
  sit behind `Worlds(runtime)`, which is cached per runtime. `sculk-world`'s `testing` package
  provides `FakeWorlds`, which runs the real batch engine against a `FakeExecutor` and refuses what it
  cannot model. Borders, rays, keys and storage paths are plain objects over Bukkit, as the rules in
  ADR-0034 are: they hold no state, and a fake would only restate Bukkit.
- **Batches are partitioned by region and bounded per tick.** `Worlds.edit` groups the chunks of a
  `BlockEdits` by `SectionPosition` at the runtime's `regionShift` on Folia and Canvas, and into one
  part on Paper. A batch over more than 1,024 chunks is split on an async thread, because sorting and
  grouping a map-sized fill would stall the tick that asked for it. Parts run concurrently. Each part
  loads its chunks with `getChunkAtAsync`, with a lookahead of four. It then moves to the region
  owning each chunk (`withContext(Region(...))`, the per-chunk dispatch `THREADING.md` asked for). It
  holds the chunk with a ticket while it writes, and writes at most `blocksPerTick` blocks before
  yielding a tick. The handle shows `progress` as a `StateFlow` and is owned by a `ResourceScope`.
  Closing the handle stops the batch at the latest at the end of the current tick slice, when the
  part yields or moves to its next chunk. `await` returns the final progress, `BatchCancelled` or
  `OperationFailed`. A batch is not atomic: there is no undo, and the docs say so.
- **Tickets are reference-counted by Sculk.** A `TicketLedger` counts holds per (world load, chunk):
  a world loaded again under the same key is another load, so a hold from before neither counts there
  nor releases anything there, and a batch fails once the load it began in is gone. Bukkit's ticket
  itself belongs to `PaperRuntime.chunkTickets`, which every module that keeps a chunk loaded goes
  through, so an NPC and a batch on one chunk never end each other's. It adds the ticket on the first
  hold, removes it on the last release, and removes only tickets it added, so a ticket another part
  of the plugin added by hand survives. `Worlds.ticket` loads every chunk asynchronously first. It then adds the tickets on each chunk's owning region, which avoids the
  synchronous load on 1.21.4. The ticket is owned by a `ResourceScope`, so it is released on close
  and, through Paper, on disable. Areas are capped at 1024 chunks (`InvalidInput`).
- **Worlds are addressed by key; names are a fallback.** `WorldKeys.resolve(text)` accepts a key, a
  Bukkit name, a bare key in the `minecraft` namespace, and the pre-26 default folder names
  (`world_nether`, `world_the_end`), in that order. Configurations written for either layout
  therefore keep working. `WorldStorage` works out the layout by looking for `getLevelDirectory`,
  not by reading the version. It gives the dimension, region and player-file paths for either
  layout. Sculk never moves files: Paper migrates them.
- **Borders.** `WorldBorders.get` reads on any thread. `set` and `reset` hop to the global region,
  and `setNow` throws anywhere else. A world border is global state on Folia and Canvas, and the
  server applies it on the global tick. `show(player, spec, scope)` attaches a virtual border on the
  player's entity thread and returns a `PlayerBorder` handle. Closing the handle restores the world
  border, and closing the scope closes the handle. With no transition the full spec is applied
  before the border is attached, so the client receives it at once. With a transition the border
  starts from the size the player sees and moves from there. Specs are checked against the server's
  ranges before anything is called.
- **Rays run on the owner of their start and never cross regions.** `RayTraces.trace` loads the
  ray's chunks asynchronously. It traces in the completion of the last load, or on the start's
  region if that thread does not own the start, and retries three times if a chunk unloads again in
  between. Before tracing it checks `isOwnedByCurrentRegion` over the ray's whole chunk rectangle.
  A ray that crosses regions is refused with `UnsupportedCapability`, not split into pieces, because
  piecewise results from different ticks would not describe one moment. `traceNow` is for callers
  already on the owner, and throws on any other thread. Results are a sealed `RayResult`: `Miss`,
  `BlockHit` or `EntityHit`. `fromEyes` skips the entity it starts from.
- **Lifecycle is refused where the server refuses it.** `create` and `unload` run on the global
  region. On Folia both return `UnsupportedCapability`. On Canvas `unload` goes through
  `unloadWorldAsync`, reached by a method handle, and its result maps onto
  `WorldUnloadRefused.Reason`. On Paper a refused unload is diagnosed as primary world, players
  present or cancelled. `create` returns the existing world if the key is already loaded. It maps
  `IllegalArgumentException` to `InvalidInput` and `IllegalStateException` (startup, storage) to
  `OperationFailed`.

## Consequences

- One batch API covers Paper, Folia and Canvas. On Folia and Canvas, a 600-block line across four
  region sections ran as four parts, each on its own region.
- A plugin that removes its tickets by hand with `removePluginChunkTickets` also removes Sculk's.
  The ledger cannot see that, and the next release by Sculk is then a no-op.
- Long rays on Folia and Canvas can fail where Paper succeeds. On the pinned builds a 512-block ray
  through loaded chunks stayed within one region and succeeded, but this depends on how regions have
  merged. The failure is typed, and the advice is to trace a shorter ray.
- Plugins that create worlds cannot do so on Folia at all. The failure says so, and does not hide it
  behind a timeout.

## Verification

- 50 unit tests on Java 21 and 25, including `FakeWorlds` (partitioning, per-tick bounds, ownership,
  cancellation, ticket counting) and the value types.
- `integration-tests/world` runs eleven new checks, with a real client for player borders, on Paper
  1.21.4, 26.1.2 and 26.3, Folia 26.3 and Canvas 26.3. All 24 checks pass on each.
