# ADR-0035: Effects: animation, particles, sounds, post effects and waypoints

**Status**: Accepted · **Date**: 2026-11-17 · **Supersedes**: — · **Amended by**: ADR-0046

## Context

`MODULES.md` plans `sculk-effects` for animation, particle shapes and emitters, Adventure sound
cues, post effects, waypoints and visual budgets, and ADR-0032 expects scenes to be animated by it
later. `javap` over the five `paper-api` anchors, the `folia-api` 26.3 build 8 and `canvas-api` 26.3
build 1016 jars, and the Paper and Folia 26.3 servers settles what the API offers:

- **Particles.** `Particle` is an enum with `getDataType()` on every anchor (112 constants on 1.21.4,
  128 on 26.3; `Spell` from 1.21.11, `Geyser` from 26.2). `World.spawnParticle` with an explicit,
  nullable receiver list, a nullable source and `force` exists on every anchor; 26.3 keeps it as a
  default method over a new overload with `RandomizationType`. Folia sends a receiver-less particle
  to the region's local players only, so "everyone" on Folia already means "everyone this region owns".
- **Sounds.** Adventure's `Sound`, `Audience.playSound` at a place, at an entity (`Entity` is a
  `Sound.Emitter` on every anchor) and on the listener itself are identical in Adventure 4.20 and 5.2.
- **Post effects.** `io.papermc.paper.entity.PlayerPostEffects` and `Player.postEffects()` exist on
  Paper 26.3 only, and in the Folia and Canvas 26.3 builds pinned here. The server keeps an ordered
  list of keys per player, saves it with the player (`post_effects`), sends it on the player's next
  tick once changed and again after a dimension change, and never checks a key: the client resolves
  it in its `post_effect` resources. `PaperCapabilities.POST_EFFECTS` already probes the class.
- **Waypoints.** From the 1.21.11 anchor (Minecraft 1.21.6) `LivingEntity` has waypoint style
  (`Key`) and colour (`Color`, null for the default), and `Attribute` has `WAYPOINT_TRANSMIT_RANGE`
  and `WAYPOINT_RECEIVE_RANGE`. Every living entity carries the transmit attribute, at 0 except on
  players (6e7); changing it makes `ServerWaypointManager` track or untrack the entity at once. The
  icon is saved with the entity. 1.21.4 has none of it. Paper has no API for a waypoint that is not
  an entity; the protocol has one (`ClientboundTrackedWaypointPacket` with block, chunk and azimuth
  waypoints).

The constraint that makes this a decision: particles are the cheapest way to flood a client, and on
Folia no single thread sees every player, so a budget and the thread an emitter runs on have to be
designed together.

## Decision

- **A pure animation core.** `Easing`, `Interpolator`, `Keyframe`, `Track` (once, repeat, ping-pong)
  and the double-precision `Vec3d`, `Rotation3d` and `Transform3d` import nothing from Bukkit. Tracks
  are generic over an `Interpolator`, so scenes can animate their float `Vec3` and `Rotation` later
  without effects knowing them. The names differ from scenes' on purpose: world-space doubles are not
  display-space floats, and a plugin importing both must not clash.
- **Immutable specs, validated at construction.** `Shape` (point sets with a density, capped at 4096
  points), `ParticleSpec` with sealed `ParticleData` checked against `Particle.getDataType()`,
  `EmitterSpec`, `SoundCue` and `WaypointSpec` throw for programmer errors; `ParticleSpec.parse`,
  `PostEffect.parse` and `WaypointStyle.parse` return `SculkResult` for configuration.
- **One coroutine per emitter or cue, on the owner's thread.** A fixed origin runs on the region
  owning its chunk and draws nothing while the chunk is unloaded; a followed entity runs on the
  entity's scheduler, across regions and worlds, and ends when the entity does. Receivers are the
  chosen or nearby players this thread owns: a player within sight of a loaded place shares its
  region, and a player another thread owns is never read.
- **A per-player budget, shared by one plugin's emitters.** `VisualBudget` gives each player an
  allowance of particles per tick with a short burst, refilled from the runtime's clock so a lagging
  server sends no more per second. A frame larger than the allowance is thinned to evenly spaced
  points, never dropped while anything is left; viewers with different allowances get different
  thinnings in the same frame.
- **Post effects and waypoints through adapters** compiled against the newest anchor (ADR-0028),
  loaded by name after probing for the class and every member they call, so a Folia or Canvas build
  forked before an API is answered by what it has. Elsewhere every call returns
  `UnsupportedCapability`. Both record what is wanted and reconcile on the entity's thread, so calls
  from any thread converge. Sculk removes only the post effects it added, before a leaving player is
  saved and when the scope closes. Waypoint ranges change through transient modifiers, which are
  never saved; style and colour, which are, are restored when the last show closes.
- **The fake shares the types.** `FakeEffects` in `studio.sculk.effect.testing` keeps what is asked
  and fails as the server does when a capability is off; it throws for `isRunning` and the budget,
  which need a world and a clock. Frames are tested directly through `EmitterSpec.pointsAt`.
- `sculk-effects` depends on `sculk-paper` alone and starts `@SculkExperimental` throughout. Text is
  not needed by anything in it yet.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| `World.spawnParticle` without receivers, let Minecraft pick | No per-player budget is possible, and on Folia it reaches only the region's players anyway. |
| One emitter task on the global region sending to every player | Reads players other regions own; on Folia that is a data race. |
| A budget per emitter | Ten emitters around a spawn would each spend a full allowance on the same player. |
| Dropping frames that do not fit | A shape that flickers in and out reads as a bug; a thinned one still reads as the shape. |
| Post effects by `set()` of the whole list | Erases what other plugins and `/posteffect` added. |
| Waypoints by base attribute value | Saved with the entity, so a crash leaves a mob on every locator bar. |
| Positional waypoints through an invisible armour stand | A real entity in the world for a HUD marker, visible to other plugins and saved with chunks. Left to the packet module, which can send `ClientboundTrackedWaypointPacket` per viewer with the same `WaypointSpec`. |
| Reusing scenes' `Vec3` and `Rotation` | Effects would depend on scenes, the reverse of ADR-0032's plan, and floats lose precision at world coordinates. |

## Consequences

Plugins draw shapes, play timed sounds and change screens and locator bars with one API on every
anchor, and an over-eager emitter degrades instead of freezing clients. A budget counts only this
plugin's particles; a server with many particle plugins still needs its own caps. Post effects can
outlive a crash in the player's last autosave, which the guide states. `integration-tests/effects`
proves with two real clients, on every Paper anchor, Folia and Canvas: shapes to everyone and to
chosen players, frames following tracks and an entity across a far teleport, thinning under a small
budget, block and item data, timed and placed sounds, post effects and waypoints where the API has
them and `UnsupportedCapability` where it does not, and closing the scope. `MODULES.md` changes the
row's dependencies to `paper`. Revisit when `sculk-packets-api` lands (positional waypoints, per-viewer
particles beyond a region), when Paper adds an API for particle limits or client particle settings,
or when scenes adopt tracks.
