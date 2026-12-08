# ADR-0038: Entity specs and handles in sculk-entity

**Status**: Accepted · **Date**: 2026-11-17 · **Supersedes**: —

## Context

Plugins spawn entities and then configure them, so for a tick other plugins, the client and the
entity's own AI see a half-built zombie. Paper's `RegionAccessor.spawn(Location, Class, …, Consumer)`
runs a consumer after the entity is built and before it is added, on every anchor from 1.21.4. By
default it also runs Minecraft's natural-spawn roll (`randomizeData`): baby zombies, random armour,
chicken jockeys.

An entity object does not live as long as the entity. A chunk unload and reload, and a dimension
change, replace the server's object, and custom goals live on that object. Paper fires
`EntityRemoveEvent` with a Bukkit `Cause` for every removal on every anchor (Paper 26.2 build 109
adds `Entity#getRemovalReason`, which is not needed for what follows), fires none for a dimension
change, and fires `EntityAddToWorldEvent` whenever an entity enters a world, chunk loads included.
Both fire on the thread that owns the entity, on Folia and Canvas too.

Teleports on Folia and Canvas move an entity to another region's thread, and THREADING.md rule 4
already says code after `teleportAsync().await()` inside `withEntity` resumes on the entity's
dispatcher at the destination.

## Decision

`sculk-entity` spawns an immutable `EntitySpec<T>` with `spawn(location, type, randomized, consumer)`
on the region owning the location. The chunk is loaded with `getChunkAtAsync` from inside that
region task and checked again, up to three times: on Folia and Canvas an unwatched chunk loaded
before the task was scheduled can unload before it runs. The whole spec, goals included, is
applied in the consumer; a spec the entity cannot take (a slot it lacks) throws out of the consumer,
so Paper never adds it, and `spawn` returns the failure. `randomized` defaults to false: a spec
describes the entity. Living entities from a spec never despawn for distance, because their handle
owns their lifetime. Attributes are named by registry key (`AttributeKey`) and resolved against
`Registry.ATTRIBUTE` at use, so attributes newer than the server are a failure, not a linkage error,
and no adapter source set is needed.

An `EntityHandle` follows the entity by UUID through `EntityRemoveEvent` and `EntityAddToWorldEvent`:
`UNLOAD` of a persistent entity is `UNLOADED`, every other cause ends the handle with a typed
`EntityRemoval`, and an event with no cause (a dimension change) is ignored. On every add the
handle takes the new object and applies the spec's goals again, idempotently. A handle belongs to a
`ResourceScope`: closing it removes a non-persistent entity, and lets go of a persistent one, which
stays in the world. The end hook runs before `awaitEnd` waiters resume, because a waiter on a thread
that owns `Global` resumes inline.

`teleportThen` and `walkTo` run inside `withEntity`, so their continuations run on the entity's
owner wherever it is. `teleportThen` dismounts a riding entity before teleporting it: Paper
does so itself, Folia 26.3 refuses the teleport instead, and one behaviour on every platform is
the point of the module. It passes `RETAIN_PASSENGERS` so passengers stay on board on 1.21.4,
where Paper otherwise refuses to move a vehicle, as from 1.21.10 they do by default.

## Consequences

- A spawned entity is complete when any listener first sees it; the suite checks this from a
  `CreatureSpawnEvent` listener on every anchor, Folia and Canvas.
- Goals survive chunk reloads and dimension changes without plugin code.
- An entity that transforms (a zombie drowning) ends its handle; the new entity is not followed. A
  persistent entity found again after a restart is not re-attached to a handle. Both are possible
  later additions, not part of this decision.
- A plugin that wants vanilla's randomisation sets `randomized = true` and accepts that the spec no
  longer fully describes the entity.

## Alternatives considered

- **Configure after spawning on the next line.** The entity exists unconfigured for listeners and
  for the rest of the tick.
- **Track through `EntitiesLoadEvent` and `EntitiesUnloadEvent`.** They do not cover deaths, plugin
  removals or dimension changes, so removal still needs `EntityRemoveEvent`.
- **`Entity#getRemovalReason` through an adapter.** Exists from Paper 26.2 build 109 only, and the
  Bukkit cause already distinguishes everything a handle reports.
