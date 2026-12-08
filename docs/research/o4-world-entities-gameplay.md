# O4 — World, entities, gameplay and visuals: coverage and gaps

Date: 2026-12-08. Scope: `sculk-world`, `sculk-entity`, `sculk-npcs`, `sculk-scenes`, `sculk-effects`,
`sculk-events` against Minecraft 1.21.4 → 26.3 (26.4 "Deep Freeze" is scheduled for today; canary only).

Evidence rules. Primary: the Sculk sources read for this note, `docs/research/b-paper-capability-map.md`,
the Paper release posts (links in §4) and the Minecraft Wiki version table. UNVERIFIED marks anything taken
from memory, a secondary source, or a Paper class name I did not open in a jar. Demand ratings are my
judgement of what Citizens, FancyNpcs, MythicMobs, ModelEngine, BetterModel, WorldEdit, Multiverse and
ItemsAdder users ask for (UNVERIFIED as a measurement; no download or issue counts were collected).

## 0. What Sculk has today (read from `src/main`)

| Module | Present |
| --- | --- |
| `sculk-entity` | `EntitySpec` (name, glow, gravity, silent, invulnerable, persistent, AI, attributes by `AttributeKey`, equipment with drop chance, PDC, goals), `Entities` handles that survive chunk reload, `teleportTo`, `walkTo`, `mobGoal` over Paper MobGoals, base-attribute get/set |
| `sculk-world` | game rules by registry key (1.21.4 names translated), clocks and timelines (26.3), region-partitioned `BlockEdits` batches, chunk tickets, world create/unload, world and per-player borders, block/entity ray traces, `WorldStorage` paths |
| `sculk-npcs` | mannequin NPCs (skin, name, pose, equipment, look-at, click), packet NPCs through `sculk-npcs-packets` |
| `sculk-scenes` | text/item/block display nodes, interaction click boxes, diffed updates, interpolation, animation tracks, per-viewer text, anchors |
| `sculk-effects` | easing, tracks, particle shapes and emitters under a visual budget, `ParticleSpec` (dust, transition, block, item, colour, `Other`), `SoundCue`, post effects (26.3), entity waypoints (1.21.11+) |
| `sculk-events` | generic `listen`/`observe`/`await` over the platform bus; no gameplay event catalogue |

Grepped across these six modules and found nothing for: leash, damage source/type, vibration or game event,
explosion, projectile, villager trade/merchant, entity variants, camera/spectate, player abilities, weather,
lightning, raid, structure placement, biome/light APIs (only a `BiomeProvider` passthrough in `WorldSpec`), signs,
skulls, vaults, spawners, crafters, riding (only `Passengers.CARRY` in `teleportTo`).

## 1. Coverage table

Rating: MUST (a modern plugin framework is judged incomplete without it), SHOULD (frequent, saves real boilerplate
or hides a version/thread trap), NICE (useful, narrow), SKIP (Paper already ergonomic, or low demand, or Sculk
should not own it).

### 1.1 Mobs and entity types

| Feature | Since | Sculk coverage | Rating and reason |
| --- | --- | --- | --- |
| Happy ghast (rideable, harness, 4 riders, chunk-load-by-riding) | 1.21.6 | none | SHOULD. Minigame/lobby transport; needs harness + passenger rules, 1.21.4 absent. Tied to riding API |
| Copper golem (button pressing, statue state, oxidation) | 1.21.9 | none | NICE. Mostly vanilla behaviour; spec flags only (statue pose, waxed) |
| Mannequin | 1.21.9 (pinned 1.21.11) | `sculk-npcs` | Covered. Gap: no generic non-NPC mannequin spec (hidden profile, `immovable`, description-only holograms) |
| Nautilus, zombie nautilus, camel husk, parched (+ spears, nautilus armor, Lunge) | 1.21.11 | none beyond generic `entity(Class)` | NICE. Spawn works through `EntitySpec<T>`; add typed helpers only with riding/equipment (saddle, nautilus armor). Spear/lunge is item side |
| Sulfur cube, `AbstractCubeMob` (MagmaCube no longer a Slime) | 26.2 | none | SKIP for new API. SHOULD: a documented trap (Kotlin `is Slime` checks on magma cubes break on 26.2), put in compatibility notes |
| Creaking / Creaking Heart protector | 1.21.4, API 26.3 | none | NICE. Boss-arena gimmick; spec property only |
| Baby mob rework (26.1 "Tiny Takeover") | 26.1 | none | SKIP. Age lock events exist (`PlayerToggleEntityAgeLockEvent`, 26.1); no framework layer needed |
| 26.4 "Deep Freeze" mobs (frostbite spawn egg listed) | 26.4 | none | UNVERIFIED mob name and API. Canary only; re-scan with `scanPaperApi` once Paper ships 26.4 |
| Armor stands | all | none | SHOULD. Still the most common hologram/prop base in older plugins; displays replaced the use case but not rideable seats, poses, or invisible marker stands. Spec flavour only (arms, base plate, marker, small, pose per limb) |
| Interaction entity | 1.19.4 | `InteractionNode` in scenes | Covered for scene clicks. Gap: standalone interaction hitboxes with attack/use handlers outside a scene |
| Display entities (text/item/block) | 1.19.4 | `sculk-scenes` | Mostly covered. Gaps: shadow radius/strength, glow colour override, per-axis `viewRange` is scalar only, text opacity, default-background flag. `teleportDuration` is written internally but not in `DisplayOptions` |
| Entity variants (wolf, cat, pig, cow, chicken, frog, zombie nautilus...) | wolf 1.20.5, cow/pig/chicken/frog registry 1.21.5 and 1.21.11 | none | SHOULD. Registry-keyed `variant("minecraft:warm")` on specs; Paper variant registries from 1.21.11 (see b-map "animal variants 1.21.11"); data-driven so custom variants fit `sculk-registry`. 1.21.4: only enum-like wolf/cat/frog |
| Entity removal reason / lifecycle | 26.2 b109 | `EntityRemoval`, handles | Covered |

### 1.2 Entity behaviour

| Feature | Since | Coverage | Rating |
| --- | --- | --- | --- |
| Equipment, body armor, saddle, harness slots | body 1.20.5; saddle/harness equipment slots 1.21.5/1.21.6 (UNVERIFIED exact) | `equip(slot, ItemSpec)`; `EquipmentSlot` passthrough | SHOULD. Confirm `BODY` and `SADDLE` slots work through `equip` and `Equipment.kt`; add `dropChance` semantics for them and a typed `Mount` spec |
| Leashes (leash any entity: boats, villagers, players' pets; leash knots, "leashable" interface) | any-mob leash 1.21.6+ (UNVERIFIED; Paper `Leashable`, 1.21.11-era) | none | SHOULD. Pet/mount and cinematic plugins; handle-owned leash with scope cleanup |
| Riding / mounts / passengers (seat mounts, sit-on-block, `getPassengers`, vehicle events, `Passengers.CARRY`) | all | `Passengers.CARRY` in teleport only | MUST. Sit/ride/seats is a top-5 utility feature; needs ownership rules (mount and rider may be in different regions on Folia) |
| Pathfinding / mob goals | all | `walkTo`, `mobGoal`, `removeGoals` | Covered. Gaps: `Pathfinder` options (flying/swimming), look-at/follow goal presets |
| Attributes (step height, scale, gravity, safe fall, interaction ranges, waypoint range, camera distance, air drag/friction/bounciness) | 1.21.2–26.2 | `AttributeKey` constants and probing | Covered. Gap: attribute modifiers (add/remove with `NamespacedKey`, operation, temporary scope-owned) are NOT exposed; only base values |
| Damage sources and types (`DamageSource`, custom damage types via registry, `EntityDamageEvent.getDamageSource`) | 1.21.3+ API; registry modify 1.21.4 | none | MUST. Custom weapons, abilities, minigame kill-credit, `kill-message` all need `DamageSource` builders; `Damageable#kill` added 26.1 |
| Explosions (`World.createExplosion(ExplosionResult/source/power/block interaction)`, `ExplosionResult`) | all; `blockInteraction` 1.21.x | none | SHOULD. Region-thread rules for large blasts; block-limit and `BlockEdits` integration |
| Projectiles (launch with `ProjectileSource`, `ProjectileHitEvent`, arrow pickup, trident loyalty, wind charge, ender pearl semantic change 1.21.3) | all | none | SHOULD. Small helper `launch<T: Projectile>(...)` with velocity/gravity and scope-owned cleanup |
| Villagers and trades (`MerchantRecipe`, data-driven trades 26.1, `PlayerPurchaseEvent#getMerchant` 26.1, trade menus) | merchant all; data-driven 26.1 (UNVERIFIED API) | trade menus in `sculk-inventory` only | SHOULD. Custom shops via villager UI are a staple; entity spec for villager profession/level/trades; wandering trader |
| Raids (`Raid#setTotalWaves` 26.1, raid events) | all | none | NICE. Niche |
| Sculk sensor vibrations / game events (`GameEvent`, `BlockReceiveGameEvent`, `VibrationEvent`, custom registry `GAME_EVENT` since 1.21) | all | none | SHOULD (brand fit). Emit and observe game events as a first-class `Vibrations` facade: `emit(GameEvent, location, source)`, `onVibration` listener, frequency map, sculk sensor range. Few frameworks cover this; direct differentiator for "Sculk Studio" |
| Camera, spectate, spectator target, camera distance attribute | 1.21.11 attr | none | SHOULD. Cutscene plugins (CMI/Citizens users); `spectateEntity` + Folia entity ownership; depends on display/interaction anchors |
| Player abilities (flying, fly speed, walk speed, `allowFlight`, invulnerable, `Player#setCanPickupItems`, can-build) | all | none | NICE. Paper already trivial; wrap only inside timed, scope-owned `Ability` overrides that restore on scope end |
| NPC/ModelEngine-style custom models | n/a | scenes + npcs | NICE. A bone/model layer (BetterModel/ModelEngine territory) is out of scope; document how scenes composes with them |

### 1.3 World, blocks and environment

| Feature | Since | Coverage | Rating |
| --- | --- | --- | --- |
| Game rules (registry, snake_case) | 1.21.11 | `WorldRules` | Covered |
| World clocks, timelines | clock events 26.1; clock API 26.3 | `WorldTime` | Covered (26.3 only; no 26.1/26.2 emulation, a documented decision) |
| Environment attributes (data-driven sky, fog, ambient light, night-vision colour, mob behaviour per dimension) | 26.1 (minecraft.wiki dev page, secondary) | none | NICE. No Paper API found; datapack territory. Re-check Paper 26.4 |
| Weather (rain/thunder timers, per-player weather `Player.setPlayerWeather`, lightning strike with effect flag) | all | none | SHOULD. Small `Weather` facade (set, lock, per-player, lightning without fire) |
| World border | all; tick methods 1.21.11, `changeSize` 26.3 | `WorldBorders` | Covered |
| Waypoints / locator bar | 1.21.6 | `Waypoints`, `sculk-effects-packets` | Covered |
| Light (`Block#setLightLevel` API, light blocks, `LightEngine` updates) | all | none | NICE. Rarely wanted; `Light` block data via `BlockEdits` is enough |
| New blocks: copper chests, copper golem statues, shelves, dried ghast, copper lightning rods, bulbs, cushions (26.3), poplar, sulfur/cinnabar | 1.21.4–26.3 | `BlockEdits` takes any `BlockData` | SKIP as API; `BlockEdits` already covers placement. SHOULD: batch must handle new block entities (shelf contents, chest) via a `BlockEntityEdit` hook |
| Block entities: signs (front/back, glow, wax), skulls (profile), vaults, trial spawners, crafters, decorated pots (wobble 1.21.11) | all | none | SHOULD. Typed `BlockEntityEdits` that applies state in the same batch and on the owning region; sign/skull/spawner edits are the most common WorldEdit-alike tasks |
| Block display marker blocks, light, barrier, structure void | all | none | SKIP |
| Chunk generation, biome providers, `ChunkGenerator` | all | passthrough in `WorldSpec` | NICE. Voids and flat worlds only; Multiverse/WorldEdit dominate |
| Structures (`StructureManager`, place/save `.nbt`, jigsaw, `World#locateNearestStructure`, `generateTree`) | all | none | SHOULD. Schematic-lite: place/save NBT structures in the region-partitioned batch; far lighter than WorldEdit and licence-clean (WorldEdit is GPL-3.0, so cannot be bundled) |
| Schematics (`.schem`, `.litematic`) | n/a | `sculk-worldedit` adapter only | NICE. Keep adapter; do not bundle parsers (licence) |
| POI queries (`World#locateNearestPoi`, `locateAllPoiInRange`) | 26.1 | none | NICE. Villager workstation, bed and portal lookups |
| Ray traces | all | `RayTraces` | Covered. `blockCollisionMode` option (26.1) missing |
| World time sync per-world vs server-wide clocks (`time.affects-all-worlds`) | 26.1 | partial in `WorldTime` | Document |

### 1.4 Visuals and audio

| Feature | Since | Coverage | Rating |
| --- | --- | --- | --- |
| Particle types and data: dust, dust transition, block, item, `Particle.Trail`, vibration, shriek, sculk charge, entity effect, spell, tinted leaves, firefly, pale oak, `DRAGON_BREATH` power | trail 1.21.4; others earlier/later | `ParticleSpec` (+`Other`) | Mostly covered. Gap: typed `trail(target, color, duration)`, `vibration(destination, arrival)`, `shriek(delay)`, `sculkCharge(rotation)` builders instead of `Other(Any)` |
| Particle options: force, receiver set, per-player visibility | all | `Viewers`, budget | Covered |
| Sounds (registry `Sound`, `Sound.Emitter.self()` entity-following, `SoundCategory`, seed, stop sound) | all | `SoundCue` over Adventure | Covered. Gap: entity-following `Origin` for sound (follow emitter) and custom sound events (registry-backed `SoundEvent`); stop-by-cue |
| Post effects | 26.3 | `PostEffects` | Covered |
| Titles/boss bars/action bar | all | `sculk-presentation` | Covered elsewhere |
| Display shadow, glow colour, item display model override (`item_model` component), billboard variants | 1.19.4/1.21.2 | scenes subset | SHOULD (see 1.1 display gaps) |
| Text display "per-viewer" and `TextDisplay` opacity/backdrop | all | scenes | Covered |

## 2. Kotlin API sketches (MUST and SHOULD)

Style follows `sculk-entity` and `sculk-world`: `SculkResult` for fallible calls, handles owned by a
`ResourceScope`, immutable specs with a `with {}` copier, explicit execution context in KDoc.
Names are proposals; stability markers `@SculkExperimental` until proved on every anchor.

### 2.1 Riding and seats (MUST) — `sculk-entity`, context: Entity (mount) then Entity (rider)

```kotlin
public interface Mounts {
    /** Rider enters mount's seat. Runs on the rider's owner, then mount's; Folia: rider/mount regions may differ. */
    public suspend fun ride(rider: Entity, mount: Entity, seat: Seat = Seat.Next): SculkResult<RideHandle>
    /** Invisible seat entity at [at]; ends when rider dismounts, dies, quits, or the scope closes. */
    public suspend fun sit(rider: Player, at: Location, scope: ResourceScope = this.scope): SculkResult<RideHandle>
}
public interface RideHandle : SculkHandle { public val rider: UUID; public val mount: UUID; public suspend fun dismount() }
public sealed interface Seat { data object Next; data class Index(val n: Int); data class Offset(val x: Double, val y: Double, val z: Double) }
public fun interface DismountPolicy { fun allow(rider: Entity, cause: DismountCause): Boolean }   // locked seats for cutscenes
```

Rules: a mount is never moved by `walkTo` while a handle is held with `lockMovement`; `teleportTo(Passengers.CARRY)`
is the single place that carries passengers. Paper 1.21.9/10 changed teleport passenger semantics (b-map §3),
so `ride` re-asserts after a cross-region teleport. Happy ghast adds `maxPassengers` and requires a harness slot.

### 2.2 Damage (MUST) — new `sculk-combat` (or `sculk-entity.damage`), context: Entity of the victim

```kotlin
public class DamageSpec(public val type: DamageTypeKey, public val amount: Double) {
    public val cause: Entity?; public val direct: Entity?; public val origin: Location?
    public fun with(change: DamageBuilder.() -> Unit): DamageSpec
}
public suspend fun Damageable.damage(spec: DamageSpec): SculkResult<DamageOutcome>   // Applied(dealt, absorbed) | Cancelled | Gone
public fun Damages.onDamage(filter: DamageFilter = DamageFilter.All, handler: (DamageEvent) -> Unit): SculkHandle
public suspend fun Damageable.kill(credit: Entity? = null): SculkResult<Unit>        // Damageable#kill from 26.1; emulated before
```

`DamageTypeKey` mirrors `AttributeKey`: registry key, aliases, `UnsupportedCapability` for a missing type. Custom
types registered at bootstrap through `sculk-registry` (damage types registry is modifiable from 1.21.4).

### 2.3 Entity variants and typed specs (SHOULD) — `sculk-entity`

```kotlin
public fun <T : Animals> EntitySpecBuilder<T>.variant(key: String)           // "minecraft:warm"; checked against the server registry
public fun EntitySpecBuilder<ArmorStand>.pose(part: ArmorStandPart, angle: Vec3)
public var EntitySpecBuilder<ArmorStand>.marker: Boolean
public fun <T : Mob> EntitySpecBuilder<T>.leashedTo(holder: Entity)          // applied after spawn on the holder's owner
public fun <T : AbstractHorse> EntitySpecBuilder<T>.saddle(item: ItemSpec = ItemSpec.of(Material.SADDLE))
public fun <T : LivingEntity> EntitySpecBuilder<T>.bodyArmor(item: ItemSpec)
```
Each returns `UnsupportedCapability` on spawn when the server lacks the registry or slot (1.21.4 floor, §3).

### 2.4 Attribute modifiers (SHOULD) — `sculk-entity`

```kotlin
public suspend fun LivingEntity.modifyAttribute(
    attribute: AttributeKey, key: NamespacedKey, amount: Double, operation: Operation, scope: ResourceScope,
): SculkResult<SculkHandle>   // removed on scope end, entity removal or relogin
```
Reuses the `modifyRange` logic in `sculk-effects` `WaypointAdapter`, which already does this for waypoint ranges.

### 2.5 Game events and vibrations (SHOULD) — `sculk-world`, context: Region

```kotlin
public interface Vibrations {
    public suspend fun emit(event: GameEventKey, at: Location, source: Entity? = null): SculkResult<Unit>
    public fun onReceive(sensor: BlockBox? = null, handler: (VibrationReceived) -> Unit): SculkHandle
    public suspend fun listenAt(at: Location, range: Int = 8, scope: ResourceScope): SculkResult<SculkHandle>  // virtual sculk sensor
}
```
Differentiator: sensor range/frequency per `GameEventKey`, `VibrationEvent` bridged to `sculk-events` so handlers
run on the owning region. Needs a Paper API probe (`GameEvent` registry present, `BlockReceiveGameEvent` present).

### 2.6 Block entities (SHOULD) — `sculk-world`, context: Region (owner of the chunk)

```kotlin
public class BlockEntityEdit private constructor(...) {
    public companion object {
        public fun sign(front: List<Component>, back: List<Component> = emptyList(), glowing: Boolean = false, waxed: Boolean = false): BlockEntityEdit
        public fun skull(profile: Skin): BlockEntityEdit
        public fun spawner(type: EntityType, delay: IntRange = 200..800, requiredPlayerRange: Int = 16): BlockEntityEdit
        public fun trialSpawner(config: TrialSpawnerSpec): BlockEntityEdit
        public fun vault(config: VaultSpec): BlockEntityEdit
    }
}
BlockEdits.Builder.set(x, y, z, block: BlockData, entity: BlockEntityEdit)  // applied in the same batch step
```

### 2.7 Structures and POI (SHOULD / NICE) — `sculk-world`, context: Region (every touched section)

```kotlin
public suspend fun Worlds.place(structure: StructureSource, at: Location, options: StructureOptions = StructureOptions()): SculkResult<BlockBatch>
public suspend fun Worlds.save(world: WorldKey, box: BlockBox, name: Key): SculkResult<Path>
public suspend fun World.nearestPoi(type: PoiKey, around: Location, radius: Int): SculkResult<Location?>   // 26.1; Unsupported below
```
Placement compiles to a `BlockEdits` (bounded per tick, section-grouped), never to one synchronous `Structure#place`.

### 2.8 Weather, explosions, projectiles (SHOULD) — `sculk-world`

```kotlin
public object Weather { suspend fun set(world: World, state: WeatherState, duration: Duration? = null): SculkResult<Unit>
                        suspend fun strike(at: Location, effect: Boolean = true): SculkResult<Unit>
                        fun forPlayer(p: Player, state: WeatherState?): SculkResult<Unit> }
public suspend fun Worlds.explode(at: Location, spec: ExplosionSpec): SculkResult<ExplosionOutcome>   // power, fire, blockInteraction(keep/destroy/decay/trigger), source, damage multiplier
public suspend fun <P : Projectile> Entities.launch(type: Class<P>, from: Location, velocity: Vec3d, shooter: ProjectileSource? = null, spec: EntitySpec<P>? = null): SculkResult<EntityHandle<P>>
```

### 2.9 Display and sound gaps (SHOULD) — `sculk-scenes`, `sculk-effects`

```kotlin
DisplayOptions(shadowRadius = 0.5f, shadowStrength = 1f, glowColor: Color? = null, teleportTicks = 3)   // new fields, defaults unchanged
TextStyle(opacity: Int = 255, defaultBackground = false)
Origin.Following ... ; effects.play(cue, Origin.following(entity))                                       // sound follows entity (Sound.Emitter)
ParticleSpec.trail(target: Location, color: Color, durationTicks: Int); .vibration(to: Location, arrivalTicks: Int); .shriek(delayTicks: Int)
```

### 2.10 Camera and cutscenes (SHOULD) — `sculk-entity`, context: Entity (player), plus the anchor entity

```kotlin
public suspend fun Cameras.follow(viewer: Player, anchor: Entity, scope: ResourceScope): SculkResult<CameraHandle>  // spectator target, restores game mode/position
public suspend fun Cameras.path(viewer: Player, track: Track<Vec3d>, look: Track<Rotation3d>): SculkResult<CameraHandle>
```
Uses `sculk-effects` tracks; must restore the original gamemode on scope end, quit and server shutdown.

## 3. 1.21.4 fallbacks (floor) and anchor behaviour

| Feature | On 1.21.4 | Result |
| --- | --- | --- |
| Happy ghast, harness, copper golem, nautilus/camel husk/parched, mannequin, sulfur cube | entity types absent | `Entities.spawn` returns `EntitySpawnRefused`/`UnsupportedCapability`; probe `EntityType` registry, no version check |
| Pig/cow/chicken variants | variants are not registry types (UNVERIFIED) | `variant(...)` refuses; wolf, cat, frog still work |
| Saddle/body/harness slots | body armor 1.20.5, saddle slot 1.21.5 | refuse for slots the entity's equipment lacks (`Equipment.kt` already does this check) |
| Leash any entity | vanilla leashes only a few mobs | refuse for non-leashable types; `Leashable` probe |
| Game events | present | Native |
| Damage: `DamageSource` builder | present from 1.21.3 | Native; `Damageable#kill` Emulated with `damage(Float.MAX)` on 1.21.4–1.21.11 (credit retained) |
| Clocks/timelines | absent below 26.3 | `UnsupportedCapability` (ADR-0034, no emulation) |
| Environment attributes, POI queries | absent | `UnsupportedCapability` |
| Waypoints | 1.21.6+, styling 1.21.11 | already handled; `UnsupportedCapability` on 1.21.4 |
| Trail particle | 1.21.4 | Native; below not a target |
| Block entities, structures, weather, explosions, projectiles, riding, displays, interactions | present | Native; Folia: apply on the region owning the block/chunk, never from the caller |
| Magma cube vs slime type hierarchy | `MagmaCube extends Slime` until 26.1.2 | spec helpers take `Mob`; never `is Slime` for magma cubes |

Folia and Canvas notes: weather, explosions and structure placement across a section boundary must be split by
`BlockBatch`; `sculk-entity` mount handles span two entity owners. Canvas pass-through where its regionized data differs
(`CanvasOwnership`); no additional fallback.

## 4. Priority summary

MUST: riding/seats, damage sources and types, attribute modifiers (gap inside an existing module, so effectively MUST by completeness).
SHOULD: block entities (sign, skull, spawner, vault, trial), structures and POI, vibrations/game events, entity variants and typed
specs (armor stand, saddle, body armor, leash), weather, explosions, projectiles, camera, display shadow/glow gaps, typed
particle builders, entity-following sounds, villager/trade specs.
NICE: copper golem, creaking, nautilus family helpers, raids, light, abilities, environment attributes (no API yet).
SKIP: baby-mob rework, new block families as API, cube mob API, schematic parsing (WorldEdit is GPL-3.0).

## 5. Sources

Primary (fetched 2026-12-08):
- Paper 26.3 post: https://papermc.io/news/26-3
- Paper 26.2 post: https://papermc.io/news/26-2
- Paper 26.1 post: https://papermc.io/news/26-1
- Paper 1.21.11 post: https://papermc.io/news/1-21-11
- Minecraft Wiki version history (drop names, 26.x dates, 1.21.x block/mob lists): https://minecraft.wiki/w/Java_Edition_version_history
- In-repo: `docs/research/b-paper-capability-map.md`, `c-folia-canvas.md`, `k-m5-upstreams.md`, `docs/adr/0034-world-rules-clocks-and-timelines.md`, `MODULES.md`, `COMPATIBILITY.md`, `THREADING.md`.

Secondary (UNVERIFIED claims):
- Environment attributes in 26.1: https://minecraft.wiki/w/Java_Edition_26.1/Development_versions
- 26.1 baby mobs: https://beebom.com/minecraft-26-1-update

Not fetched (class names and exact "since" versions in §1 and §3 marked UNVERIFIED are from memory): Paper javadocs
https://jd.papermc.io/paper/26.3/, Paper docs https://docs.papermc.io/paper/dev/ (display entities, MobGoals, PDC), Minecraft
release articles at https://www.minecraft.net/en-us/articles.
