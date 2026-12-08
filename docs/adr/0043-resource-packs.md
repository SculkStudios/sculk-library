# ADR-0043: Resource packs: stacks, configuration-phase delivery and glyph metrics

**Status**: Proposed · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Since 1.20.3 a client holds several packs, each keyed by a UUID, and answers each offer with a
sequence of statuses. Plugins mostly send one pack on join and hope: they cannot tell a slow
download from a silent client, kick on the first `DECLINED` while ignoring `FAILED_DOWNLOAD`, and
let the player walk around untextured while it loads. Paper 1.21.7 added
`AsyncPlayerConnectionConfigureEvent`, which holds the connection in the configuration phase until
the handler returns, so a pack can be applied before the world loads. Our floor, 1.21.4, has no
such hook. `docs/research/l-resource-packs-and-discord.md` left one question open: whether Bukkit's
`PlayerResourcePackStatusEvent` fires for a pack answered while configuring.

Text that centres and wraps (`GlyphWidths` in `sculk-text`) is wrong as soon as a pack adds
glyphs or negative space, and every plugin with a custom font hand-copies widths into config.

## Decision

- **Descriptors and stacks.** A `PackDescriptor` is an id, an http(s) URL, a SHA-1, an optional
  prompt (a trusted MiniMessage template, `<player>` unparsed) and a required flag. `PackIds` derives
  stable ids from an owner and a name, in separate server and proxy name spaces. Each player has a
  `PackStack` holding the latest `PackAttempt` per pack id.
- **An explicit state machine.** An attempt starts `OFFERED` and moves forward only: `ACCEPTED`,
  `DOWNLOADED`, then one terminal state of `LOADED`, `DECLINED`, `FAILED_DOWNLOAD`, `INVALID_URL`,
  `FAILED_RELOAD`, `DISCARDED`, `REMOVED` (the server took it back) or `DISCONNECTED`.
  `PackState.next` ignores repeats, steps backwards and a decline after acceptance; skipping
  forward is allowed, because a cached pack loads without a download. `await(timeout)` suspends
  until terminal and fails with `SculkFailure.Timeout`; the attempt itself keeps going.
- **Statuses from the Adventure callback, correlated by UUID.** Every offer is a
  `ResourcePackRequest` with `replace(false)` and a callback that advances that attempt. Bukkit's
  status event is listened to as well and matched by player and pack id; repeats are ignored.
  **Finding, Paper 26.3 build 273:** for a pack answered in the configuration phase the Adventure
  callback fires for every status (the attempt went offered, accepted, downloaded, loaded) and
  Bukkit's `PlayerResourcePackStatusEvent` fires zero times, since there is no `Player` yet. On
  1.21.4's join path both fire (three Bukkit events for the same pack). The callback is therefore
  the source of truth on every path.
- **Delivery picked by probing.** If `AsyncPlayerConnectionConfigureEvent`,
  `PlayerConfigurationConnection.getAudience`, `getProfile`, `disconnect` and `isConnected` all
  exist, an adapter compiled against the newest anchor (ADR-0028) sends the join packs to the
  connection's audience and blocks Paper's configuration thread until each waiting pack is terminal,
  the policy's timeout passes or the connection closes. Otherwise packs go out in
  `PlayerJoinEvent`, and a waiting pack holds the player: movement (not looking), interaction,
  item drops, commands and damage both ways are cancelled until it is terminal.
- **Policies.** `Allow` does not wait. `Hold(timeout)` waits, then admits. `Kick(message, timeout)`
  waits and disconnects unless the pack ended `LOADED`, with `<player>` and `<state>` (the final
  state or `TIMED_OUT`) as unparsed placeholders. On the configuration path a kicked player never
  sees the world.
- **Hosting SPI.** `PackHost.publish(name, bytes)` returns a `HostedPack` with URL, SHA-1 and size.
  `ExternalPackHost` points at a CDN and can download its URL to refuse a stale upload
  (`PackFailure.HashMismatch`); that download, like `ExternalPackHost.fetch`, goes only to `https`
  on public addresses unless `allowPrivateNetwork` is set, re-checks each of at most three
  redirects and stops at 250 MiB (`SECURITY.md`). `EmbeddedPackHost` in `sculk-resourcepack-ktor` serves packs on
  `sculk-web` (ADR-0042) at `/packs/<sha1>.zip`: content-addressed, so no cache serves a stale
  build; a strong SHA-1 `ETag` with 304; a per-client rate limit (30 a minute by default) before
  anything else; no health endpoint, so every other path is 404; a public base URL and trusted
  proxies for a reverse proxy; at most 16 packs in memory.
- **Pack metadata from the server, not a table.** `PackFormat.ofServer()` reads the `version.json`
  Mojang ships in every server jar (`pack_version.resource` up to 1.21.8, `resource_major` and
  `resource_minor` after). `PackMeta.toJson()` writes `min_format`/`max_format` as `[major, minor]`
  when the range reaches format 65 (the first with ranges), and `pack_format` with
  `supported_formats` when it reaches an older client; overlays get `min_format`/`max_format` and
  `formats` the same way. `PackFiles.toZip()` sorts entries and fixes timestamps in local time, so
  the same files give the same SHA-1.
- **Glyph metrics.** `FontScanner` reads `assets/<ns>/font/<name>.json`: a `bitmap` cell advances
  one past its last inked column, scaled by `height / cell height`, rounded as the client does
  (`(int) (0.5 + w * scale) + 1`); `space` advances keep their sign, rounded to pixels;
  `reference` expands in place; the first provider that defines a code point wins. `ttf`, `unihex`
  and `legacy_unicode` are skipped with a note, because measuring them needs a rasteriser or a
  vanilla asset. `FontScan.glyphWidths()` layers the result over `GlyphWidths.DEFAULT` with the new
  `GlyphWidths.withAdvances` (experimental, in a stable class).
- **Velocity.** `sculk-resourcepack-velocity` offers proxy packs through
  `ProxyServer.createResourcePackBuilder` and `Player.sendResourcePackOffer`, follows them through
  Velocity's status event by pack id, and refuses an id the player holds from a backend. It is a
  separate module because Velocity's API is a Java 25 library whose Adventure would replace the
  floor's on `sculk-resourcepack`'s compile classpath. **Findings, Velocity 4.3.1 build 45:**
  Velocity throws when offered a pack whose SHA-1 is already applied, so a repeat offer of a loaded
  proxy pack returns its `LOADED` attempt without sending, and the same content under another id is
  refused; Velocity removes only a pack the client has answered, so removing an unanswered offer
  waits for the answer; a declined required pack is a kick by Velocity itself; on a server switch
  Velocity clears nothing for 1.20.3+ clients, so proxy and backend packs both stay applied.
- **No creative.** ADR-0025 stands, rechecked 2026-12-07: `team.unnamed:creative`'s newest release
  is still 1.7.3 (2024-07-02), which writes no `min_format`/`max_format`; `main` has the codecs and
  44 commits since January 2025 (last 2026-07-31) but no published artifact. The runtime needs only
  a metadata writer, a zip writer and a font reader, a few hundred lines, so no pack model is taken
  on here; the Gradle plugin's compiler remains ADR-0025's.
- **Fakes in the module.** `FakeResourcePacks`, `FakePackStack` and `FakePackHost` live in
  `studio.sculk.resourcepack.testing`, as ADR-0040 places fakes for modules whose types reach Paper,
  so `sculk-testkit` stays free of them. They run the same state machine; they do not hold, kick or
  render prompts, and say so.
- **Everything is `@SculkExperimental`.**

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Bukkit's status event as the source | Does not fire while configuring (measured above), which is the path that matters from 1.21.7. |
| Choose the path by version string | Folia and Canvas fork Paper at their own commits; only the API tells the truth. |
| One request with every join pack | A request has one prompt and one required flag; packs differ in both. |
| `team.unnamed:creative` | No release writes 1.21.9+ metadata (ADR-0025). |
| A hand table of pack formats | Formats move between snapshots; `version.json` is already in the jar. |
| Serve packs by name | A client or proxy cache would serve the old build under the same URL. |
| Freeze held players with potion effects or a spectator switch | Changes state that has to be restored after a crash; cancelling events leaves nothing behind. |

## Consequences

A plugin offers a required pack in a few lines and knows exactly how each player answered. On
1.21.7 and later nobody sees the world untextured; on 1.21.4 they stand still until the pack is
in. The test client answers offers (`LOAD` downloads from the embedded host and checks the SHA-1,
`DECLINE`, `SILENT`), and `integration-tests/resourcepacks` proves the loaded, declined, silent,
held and in-game paths on Paper 1.21.4 and 26.3; `integration-tests/velocity` proves proxy packs
through Velocity 4.3.1 with two Paper 26.3 backends (load, decline, removal, a backend pack beside
one, a server switch). Not proved here: Folia and Canvas (same code
path, not yet in the suite's runs), and how a vanilla client renders the
generated metadata and measured glyphs: the headless client applies nothing, and the
`min_format` threshold of 65 is from the Minecraft wiki rather than from a client run.
