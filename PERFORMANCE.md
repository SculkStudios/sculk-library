# Performance

Performance claims need numbers. This file records the rules every module follows, the
benchmarks that prove them, and the budgets a change may not exceed.

## Rules

| Rule | Why |
| --- | --- |
| Compile immutable specs once | A `CommandSpec`, `ItemSpec`, `MenuSpec` or `Template` is parsed and validated at declaration, then reused. Hot paths never re-parse. |
| Select the compatibility backend once | Runtime inspection happens at startup; hot paths call the chosen implementation directly. No reflective lookup after boot. |
| No reflection or method handles in hot loops | Handles are resolved and cached at startup or they are not used. |
| No unbounded caches | Every cache declares a maximum size or weight and an eviction policy. |
| No one task per UI element | One driver task per presentation surface; dirty tracking decides what is sent. |
| No thread per feature | Platform dispatchers and a bounded IO dispatcher. Thread creation is a reviewed decision. |
| No synchronous IO on tick threads | Database, file and network access are suspend functions that leave the tick thread. |
| Diff before sending | Inventory, HUD and scene updates compare rendered state and transmit only the changes. |
| Batch SQL and region work | Repositories batch writes; world operations partition by region and run as batches. |
| Prefer client interpolation | Display-entity animation sets interpolation parameters instead of sending a position every tick. |
| Lazy integrations | An integration initialises on first use, not at boot. |
| Invalidate, do not poll | Placeholders signal change; polling is an explicit, documented policy. |

## Micro benchmarks (JMH)

Pure-code systems with a stable input are benchmarked under `benchmarks/` and run on demand.
Each benchmark records a baseline in `benchmarks/baselines/` and CI compiles the suite on every
pull request so it cannot rot.

| Area | Benchmark |
| --- | --- |
| Text | Template parse, render with placeholders, glyph-width measurement, wrapping |
| Placeholders | Graph invalidation fan-out for 1, 10 and 100 dependents |
| Commands | Spec compilation to Paper and Velocity Brigadier trees, execution overhead per invocation, suggestion generation, test-runner interpretation |
| Config | Load, validate and migrate a 500-line file |
| Items | `ItemSpec` to `ItemStack` through data components |
| PDC | Codec round trips for every built-in type |
| Inventory | Diff of a 54-slot render with 1, 9 and 54 changes |
| Presentation | Sidebar and tab-list diff |
| Scenes | Scene graph diff and transform composition |
| Network | Frame encode and decode for small and maximum-size messages |
| Data | Row mapping for 1 and 1,000 rows |
| Cache | Get, put and stampede-protected load |

### Baselines

Run with `./gradlew :benchmarks:benchmarks`: JMH 1.37 through kotlinx-benchmark, one fork with a
1 GB heap, 3 warm-ups and 5 one-second iterations, average time, `-prof gc` for bytes allocated per
operation. `-Pbenchmarks.quick` cuts to 1 warm-up and 2 iterations, and `-Pbenchmarks.include=<regex>`
picks benchmarks. Results go to `benchmarks/build/reports/benchmarks/results.json`. Raw baselines
live in `benchmarks/baselines/`. A change that moves one of these by more than its error band needs a
reason in the commit.

`./gradlew :benchmarks:compareBenchmarks -Pbenchmarks.baseline=benchmarks/baselines/<file>.json`
compares the last run with a baseline. It writes `comparison.md` and fails when a benchmark is more
than 20% slower (`-Pbenchmarks.threshold`), or allocates more than 20% and more than 32 bytes extra.
Compare only runs from the same machine. The `Benchmarks` workflow runs the suite on demand
(`workflow_dispatch`, never on push or pull request), uploads the results, and compares them with
`benchmarks/baselines/ci-ubuntu-latest.json` once that file is committed from a run of the workflow.

2026-12-08, Ryzen 7 9850X3D, JDK 25, `2026-12-08-ryzen7-9850x3d-jdk25.json`. The machine was running
other server suites at the same time, so the error bands are wide. Read the allocation column, which
is exact, before the time column.

| Benchmark | What it measures | Time | Allocated |
| --- | --- | --- | --- |
| `PacketBenchmark.noHandler` | Pre-filter of a packet no plugin asked for | 0.8 ns | 0 B |
| `PacketBenchmark.unclaimedEntity` | Entity packet when handlers exist but none claims the entity | 7.1 ns | 0 B |
| `PacketBenchmark.unclaimedBlock` | Block packet for a viewer with no client blocks | 6.0 ns | 0 B |
| `PacketBenchmark.claimedEntity` | Entity packet a guard claims and rewrites | 26 ns | 184 B |
| `HudBenchmark.idleTick` | One HUD (action bar, boss bar, tab list, 9-line sidebar) woken with nothing dirty | 54 ns | 222 B |
| `HudBenchmark.oneTagChanged` | The same HUD after one placeholder used by one sidebar line changed | 4.9 µs | 19 KB |
| `HudBenchmark.everythingDirty` | The same HUD with every surface redrawn | 29 µs | 102 KB |
| `MenuBenchmark.redraw` | Draw a 54-slot menu and diff it with the shown one, 1 / 9 / 54 changed slots | 0.58 / 0.67 / 0.90 µs | 6.3 / 6.6 / 9.3 KB |
| `MenuBenchmark.redrawAndRenderCached` | The same, with each written icon's name and lore through the icon cache | 0.57 / 0.69 / 1.10 µs | 6.4 / 6.8 / 9.6 KB |
| `TextBenchmark.render` | A themed line with two values, template cache warm | 6.8 µs | 16 KB |
| `TextBenchmark.header` | A gradient header with two values | 4.2 µs | 16 KB |
| `TextBenchmark.withPlaceholders` | A line with a global, a live and two audience placeholders | 4.8 µs | 17 KB |
| `TextBenchmark.adventureBaseline` | The same line through plain MiniMessage, for comparison | 5.7 µs | 15 KB |
| `SceneTextBenchmark.redrawForEveryViewer` | One per-viewer scene text rendered for 50 viewers | 308 µs | 879 KB |
| `ChatBenchmark.message` | One message through anti-spam, link and word filters, formatted for 50 readers | 14 µs | 57 KB |
| `CommandBenchmark.execute` | Interpret `eco give Steve 125.5` | 180 ns | 1,072 B |
| `CommandBenchmark.suggest` | Suggestions for `eco gi` | 47 ns | 472 B |
| `ItemBenchmark.build` | Build a sword `ItemSpec` with name, lore, enchantment and flags | 22 ns | 488 B |
| `ItemBenchmark.compare` | Compare two equal specs | 26 ns | 0 B |
| `ConfigBenchmark.reload` | Read, decode and validate a small plugin config from disk | 34 µs | 89 KB |
| `CacheBenchmark.localPresent` / `localGet` | Local cache hit, and a `get` that loads | 30 / 90 ns | 16 / 208 B |
| `CacheBenchmark.caffeinePresent` / `caffeineGet` | The same on Caffeine | 36 / 90 ns | 16 / 208 B |

The text, HUD and menu rows above predate the fixes below, which change them; their new timings are
pending (see "Hot spot fixed: a MiniMessage parse per render"). A HUD costs nothing while idle (the
idle number is the action bar's 40-tick resend averaged over every tick), and a change re-renders
only the lines that use it.

Not measured yet: compiling specs to Paper and Velocity trees (needs a server classpath), glyph
measurement and wrapping, a 500-line config with migrations, and `ItemSpec` to `ItemStack` (needs the
server's registries; the macro benchmark covers it).

### Hot spot fixed: sidebar redraws

`HudBenchmark.oneTagChanged` showed a sidebar re-rendering all of its lines when one placeholder
changed. `HudEngine` now keeps each template's last render and the tags marked since the last draw,
and re-renders a line only when one of its tags changed. A timed surface, a fade resend and
`markAll` still redraw everything. Same machine and settings:

| Benchmark | Before | After |
| --- | --- | --- |
| `HudBenchmark.oneTagChanged` | 22.4 ± 12.3 µs, 77.8 KB | 4.6 ± 0.1 µs, 19.4 KB |
| `HudBenchmark.everythingDirty` | 25.3 µs, 102.5 KB | 24.8 µs, 103.8 KB |
| `HudBenchmark.idleTick` | 52.8 ns, 220 B | 55.0 ns, 218 B |

On a real Paper 26.3 server with 50 players, the cost of the whole macro load dropped from +6.16 ms to
+3.44 ms mean MSPT (see below).

### Unclaimed packets allocate nothing in the backends

The sink's answer for an unclaimed packet allocates nothing (`PacketBenchmark` above), but the backends
used to allocate before asking it: a closure per wanted packet, and on PacketEvents a full wrapper for
every block change. PacketEvents now reads the key straight from the packet's buffer (the entity id,
or the packed block or section position) and builds a wrapper only for a claimed packet; ProtocolLib
asks the sink directly. ProtocolLib still boxes the entity id and wraps the block position it reads,
which its public API cannot avoid. These paths need a live PacketEvents or ProtocolLib, so no JMH
number covers them; the packets suites check their behaviour.

### Hot spot fixed: menu icons

Every slot a menu redraw wrote built its `ItemStack` from the spec again, rendering name and lore
through MiniMessage: about 40% of the macro load's Paper cost. A `Menus` now keeps built icons, keyed
by spec and `Text`, and shares them across its sessions (`Inventory.setItem` copies the stack). An
icon is kept only when its render resolved none of the menu's placeholders, and served only while the
resolver at hand has none of the tag names that render asked about, so a cached icon is never stale;
an icon that shows a placeholder is still built at every draw. `MenuBenchmark.redrawAndRender` stands
in for the stack with the name and lore render, since a stack needs a server; quick run (1 fork,
1 warm-up, 2 iterations), same machine:

| Benchmark, changed slots 1 / 9 / 54 | Every icon rendered | Through the icon cache |
| --- | --- | --- |
| `MenuBenchmark.redrawAndRender` | 5.4 / 42.9 / 259.5 µs; 25.8 / 187.2 / 1,086.9 KB | 0.57 / 0.69 / 1.10 µs; 6.4 / 6.8 / 9.6 KB |

### Hot spot fixed: a MiniMessage parse per render

With the macro load below on Paper 26.3 (production mode, one JFR run at a 1 ms sampling period),
Sculk was 27% of the server's CPU samples and 41% of its sampled allocation. Of Sculk's share, the
MiniMessage parse inside `Text.render` was 47% of CPU and 71% of allocation, nearly all of it from
HUD lines whose only change was a placeholder value. Writing every sidebar line again was 21% of CPU
and 13% of allocation, because each scoreboard write converts the component through the server's
codecs. On Folia, the parse was 48% of Sculk CPU, and scheduling one HUD task per changed tag was 11%
of its allocation.

- `Text` compiles a template the first time it renders it. A placeholder the resolver claims stays a
  marker, and a later render with the same resolver shape resolves only those tags and puts their
  components in place. A template is always parsed in full when a value sits inside `gradient`,
  `rainbow`, `transition` or `pride`, in hover text, or when a resolver returns styling or parsed
  text. So is a render whose resolver claims different names. A differential test compares the result
  with a full parse on Adventure 4.20 and 5. Only the stock `MiniMessage` instance compiles; a `Text`
  given a custom one parses every time.
- The Paper sidebar compares each fill with the last and leaves an unchanged title, number format or
  line alone.
- A player's HUD gathers a tick's placeholder changes into one task on its entity.
- A menu render sizes its slot maps for its layout.

After the fixes, Sculk's share fell to 14% of CPU samples and 28% of allocation. What is left is
mostly Paper converting each changed sidebar line (24% of Sculk CPU, 66% of its allocation), which
every line the client must see pays once. Next come menu redraws (12% of CPU), scene text writes
(6%) and `events.next` (2%).

Bytes allocated per operation, which JMH measures exactly whatever the load:

| Benchmark | Before | After |
| --- | --- | --- |
| `MenuBenchmark.redraw`, 1 / 9 / 54 changed slots | 6.5 / 6.9 / 9.6 KB | 5.5 / 5.9 / 8.6 KB |

Pending: needs a quiet machine. The JMH timings, and the text and HUD rows on the final code. Run
`./gradlew :benchmarks:benchmarks "-Pbenchmarks.include=TextBenchmark|HudBenchmark|SceneTextBenchmark|MenuBenchmark.redraw$"`
three times, alternating with the same run on the commit before these fixes (the `templates` parameter
gives the full parse, `parsed`, in the same run). Record the median and spread. A first pass, taken
before the final change to the compiled render, put `TextBenchmark.render` at 3.6 KB instead of 16 KB
and `HudBenchmark.oneTagChanged` at 4.0 KB instead of 19 KB.

Macro, the full load below, before and after these fixes. Runs were interleaved, each started only
when CPU was under 30% with at least 6 GB free and no other build running, at BelowNormal priority:

| Server | Before: Sculk cost per run | After: Sculk cost per run | Median before → after |
| --- | --- | --- | --- |
| Paper 26.3 | +2.98, +2.63, +2.93 ms mean; +4.26, +4.13, +4.10 ms p95; 164, 161, 162 MB/s | +1.88, +1.95 ms mean; +2.81, +2.83 ms p95; 130, 129 MB/s | +2.93 → +1.92 ms mean, +4.13 → +2.82 ms p95, 162 → 130 MB/s |
| Folia 26.3 | +2.14, +2.04 ms mean; +2.91, +2.90 ms p95; 130, 131 MB/s | +1.37 ms mean; +2.06 ms p95; 113 MB/s | +2.09 → +1.37 ms mean, 131 → 113 MB/s |

A third Paper "after" run is left out: load rose during it, and its baseline window ran at p95 1.82 ms
and max 63.6 ms against about 0.95 ms and under 5 ms in every other run. Its Sculk cost read +3.48 ms.
Folia has one "after" run and Paper two, so the after medians are thin. Pending: needs a quiet machine.
The remaining runs, with `./gradlew :integration-tests:macro:macroPaper263` and `macroFolia263`,
alternating with the commit before these fixes.

## Macro benchmarks

`integration-tests/macro` is a plugin started on a real server with a swarm of real protocol clients
(MCProtocolLib, in a separate JVM). It measures the server twice: first with the players connected
and nothing of Sculk running (baseline), then with the Sculk load running. Each window is 60 s after
15 s of warm-up. It records tick time (Paper's `ServerTickEndEvent`; Folia's region tick report, read
by reflection), allocation rate, CPU and GC. One server runs at a time.

```
./gradlew :integration-tests:macro:runMacro            # Paper 26.3, then Folia 26.3
./gradlew :integration-tests:macro:macroPaper263       # one server
  -Psculk.macro.viewers=50 -Psculk.macro.seconds=60 -Psculk.macro.warmup=15
  -Psculk.macro.features=hud,hudrules,menus,tickmenus,scenes,chat,npcs,events  # the default; any subset attributes the cost
  -Psculk.macro.development=true                       # development checks on; off by default, as in production
  -Psculk.macro.jfr=<dir>                              # record each window with JFR into <dir>
```

Results land in `build/servers/<run>/plugins/SculkMacro/results.properties`.

The load with 50 viewers:

- a HUD per player redrawn every tick: an action bar, a boss bar, a tab list and, on Paper, a 9-line sidebar, over placeholders that change every tick and every second
- a 54-slot menu for half the players, with 9 slots changing every tick
- 5 scenes with a shared title and a per-viewer text for every viewer (250 text displays)
- 5 chat messages a second through anti-spam, link and word filters, formatted for each reader
- HUD rules (a permission rule and a condition rule, rechecked every second) and two sidebar sections
- a ticking 54-slot menu for the other half, animating 9 slots every tick
- 5 NPCs turning to the nearest player, each clicked by every player once a second through an action chain
- a custom event per player every tick, through a filtered listener with a cooldown and metadata, an
  expiring listener, and an `events.next` waiter per player

This is far heavier than a real server would run. It is a stress test of the hot paths, not a
typical cost.

2026-12-08, Ryzen 7 9850X3D, Java 25, 50 of 50 players joined in every run. Another process was
running server suites on the same machine, so expect a few tenths of a millisecond of noise.

| Server | Baseline MSPT | With Sculk MSPT | Sculk cost |
| --- | --- | --- | --- |
| Paper 26.3, before the sidebar fix | mean 0.75, p95 1.11, p99 1.33 | mean 6.91, p95 9.67, p99 10.90; 331 MB/s | +6.16 ms mean |
| Paper 26.3 | mean 0.74, p95 1.16, p99 1.53 | mean 4.18, p95 6.45, p99 7.74, max 15.25; 266 MB/s, 0.43 cores | +3.44 ms mean, +5.28 ms p95, +262 MB/s |
| Paper 26.3, menus only | mean 0.41, p95 0.66 | mean 1.85, p95 2.67; 173 MB/s | +1.44 ms mean, +169 MB/s |
| Folia 26.3 (no sidebar: Folia has no scoreboards) | mean 0.50, p95 1.08 | mean 4.36, p95 6.24, p99 7.55, max 17.23; 232 MB/s, 0.43 cores | +3.85 ms mean |

The rows above ran the first four loads only, in development mode, and are kept for history. On the
dev branch of 2026-12-08 the test servers ignored `max-players`, so a run let only 20 of its 50 clients
join until the build fix; check `viewers-joined` in every result. The full load, in production mode and with all 50 players, is measured
under "Hot spot fixed: a MiniMessage parse per render" above.

Every run stayed far under the 50 ms tick. About 40% of the Paper cost is the menu load: 225 slots
change every tick, and each builds an `ItemStack` from its spec, rendering its name and lore through
MiniMessage. A real menu that changes a few slots a second costs a small fraction of this.

Not run yet: 100 and 500 viewers, Canvas, and the scenarios below that need a larger client swarm or
another server.

| Scenario | Viewers |
| --- | --- |
| Animated sidebar with 10 placeholders | 100, 500 |
| Particle scene with 50 emitters | 50 |
| 1,000 virtual entities | 100 |
| 1,000 commands per second | — |
| Repository saturation | — |
| Paper↔Velocity message round trips | — |

## Startup

`integration-tests/startup` is a plugin that shades every module of `sculk-paper-all` and is the first
Sculk code its server runs, so each number is cold. On enable it times attaching the runtime and then the
first use of each module, and counts the classes each step loads. It writes one line per step to
`plugins/SculkStartup/results.properties`.

```
./gradlew :integration-tests:startup:runStartup   # Paper 26.3
```

Class counts do not depend on load. Enabling every Paper module loads 1,084 classes: 263 to attach the
runtime, 213 for the first `ItemSpec.create`, 102 for the first `Text` render, and under 100 for each
other module. Pending: needs a quiet machine. The timings: run the command above at least three times
and record the median and spread. One run, taken while other builds loaded the machine, read 377 ms in
total and 173 ms to attach; that is noise, not a baseline.

## Internals

An NMS implementation exists only beside a Paper-API implementation and, where relevant, a
packet-backend implementation of the same operation, with a benchmark comparing all of them. If
the gain is not material in a hot path, the NMS implementation is deleted.

## Budgets

| Budget | Limit |
| --- | --- |
| Framework startup overhead | Under 50 ms on a warm JVM |
| Idle framework tick cost with no active surfaces | Zero scheduled work |
| Presentation update with no dirty nodes | No packets |
| Per-viewer visual budget (configurable) | Default 2,000 particle packets per second, warned in development mode when exceeded |

Budgets are checked by tests where they can be and by the macro suite where they cannot.
