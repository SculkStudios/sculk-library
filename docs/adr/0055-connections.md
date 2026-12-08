# ADR-0055: Connection-level APIs: login gates, steps, cookies, transfers, links and pings

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

Workstream W3 of `docs/research/p-feature-gap-plan.md`. Plugins decide who may join, load a player's
data before they join, run steps before play, keep small values on the client, move players between
servers and answer the server list. Paper deprecated `PlayerLoginEvent` and spread the replacements over
versions: `AsyncPlayerPreLoginEvent` everywhere, cookies at login and `AsyncPlayerConnectionConfigureEvent`
from 1.21.7, `AsyncPlayerSpawnLocationEvent` from 1.21.9. Velocity has its own events for all of it plus
routing. Each of these runs on a thread that may block, often while the player waits on a loading
screen, and each is easy to get wrong: a database call with no timeout holds the login thread, a cookie
is trusted although the client wrote it, a player name ends up parsed as MiniMessage in a MOTD.

## Decision

- **Three modules, named like the commands modules.** `sculk-connection` (neutral, `studio.sculk.connection`):
  every type a plugin uses, the login, step and routing pipelines, the cookie signer and the validators.
  `sculk-connection-paper`: `PaperConnections(sculk)`, with newer hooks in an adapters source set loaded
  by name after a probe (ADR-0028). `sculk-connection-velocity`: `VelocityConnections(sculk)` and routing.
  All `@SculkExperimental`. Fakes for every consumer interface ship in `sculk-testkit` (`FakeConnections`,
  `FakeLoginGates`, `FakeConfigurationSteps`, `FakeConfiguringPlayer`, `FakeProxyRouting`); they model
  the neutral interfaces, so the test kit gains no Velocity dependency and needs no `sculk-testkit-velocity`.
- **Login gates run on `AsyncPlayerPreLoginEvent`**, on Paper's authenticator thread, which may block.
  `PlayerConnectionValidateLoginEvent` is synchronous and would hold a tick-adjacent thread while a gate
  suspends. Preloads run first and concurrently, then gates in registration order; the first refusal
  decides and the remaining loads are cancelled rather than waited for. A preloaded value is kept until
  the player leaves, and released on a refusal, on a connection that closes before join, and by a sweep of
  claims older than ten minutes. A value that arrives after its timeout is released exactly once.
- **Failure fails closed.** A gate, preload or step that throws or overruns its timeout (5 s for gates and
  preloads, 10 s for steps) refuses the player with `OnFailure.DEFAULT_REASON` unless it was registered
  with `OnFailure.Allow`. A gate exists to keep someone out: letting a player in because the ban database
  was slow is the failure a gate is meant to prevent, and a refused player can retry in seconds. Optional
  data (cosmetics, statistics) opts into `Allow` explicitly. The platform wait is bounded too: past the
  timeout plus two seconds the login is refused even if a body ignores cancellation.
- **Bodies run on a pool that always dispatches.** Sculk's async dispatcher runs inline on a thread it
  already owns, and login threads count as owned, so a preload that blocked on JDBC held the login thread
  past its timeout (found on Paper 26.3 by `integration-tests/connection`). Gate, preload, step and routing
  bodies run on `Dispatchers.IO.limitedParallelism(64)` per plugin instead; the timeout then ends the wait
  while the blocked call finishes on its own thread.
- **Configuration steps** run in the configuration phase where Paper has it (1.21.7+), at `HIGH` priority so
  that `sculk-resourcepack`'s join packs (`NORMAL`) come first. On 1.21.4 they run right after join
  (`StepPhase.JOIN`, asynchronously, kicking on the entity's thread), and `steps.phase` says which. On
  Velocity they run on the first `PlayerConfigurationEvent` per connection.
- **Cookies are client-controlled input.** `CookieKey` is typed through a `CookieCodec`, namespaced per
  plugin (`CookieKey.namespaceOf(plugin name)`), and refused above 5 KiB before it is sent. `CookieSigner`
  (a secret of at least 32 bytes) wraps a codec so a value carries `[version 1][expiry, epoch seconds]
  [payload][HMAC-SHA256]`; the MAC covers a domain string, the full key and the body, is compared in
  constant time, and binds a value to its key so it cannot be replayed under another. An unsigned cookie
  must never grant anything: the KDoc and the guide say so where a reader looks first. Cookies at login are
  read on Paper 1.21.7+ only; on 1.21.4 and on Velocity's login a read is `UnsupportedCapability`.
- **Transfers validate before sending.** `TransferTarget.of(host, port)` accepts a DNS name, IPv4 or IPv6
  literal of at most 253 characters and a port in 1..65535. The target is a class, so the transfer
  properties Minecraft 26.4 adds can join it without breaking callers.
- **Server links** accept only absolute `http`/`https` URLs with a host, at most 32 links; a label is a
  component the caller builds. Global links, per-player providers and an explicit send are all offered.
- **Pings never block and never parse values.** `Motd` renders trusted templates with values as unparsed
  placeholders through `sculk-text` and centres each line with `GlyphWidths.centre` on an estimated 270-pixel
  list width. `Favicon.png` checks the PNG signature and a 64x64 header. Handlers run on the network thread
  in order; a handler that needs data reads what it cached earlier.
- **Velocity routing** chooses the initial server and the next server after a kick: a rule returns
  `Route.To(chain)`, and a server in the chain that refuses the connection moves the player to the next
  one, so a stopped server costs one failed attempt rather than a disconnect.

## Not built

| Item | Why |
| --- | --- |
| Minecraft 26.4 transfer properties | No stable Paper or Velocity 26.4 artifact yet; `TransferTarget` is ready for them. |
| Cookies during a Velocity login | Velocity's `LoginEvent` offers no cookie request; reads after login go through `Player.requestCookie` (proved in game). |
| Folia and Canvas runs | The hooks are the same events Paper fires; not yet run on those servers. |
| Measured MOTD width | 270 pixels is an estimate of the vanilla server list; a different client width shifts centring slightly. |

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Fail open by default | Lets players through exactly when a check could not run; a refusal is cheap and visible. |
| Gates on `PlayerConnectionValidateLoginEvent` | Synchronous; suspending gates would block a server thread. |
| Plain cookies with a "trusted" flag | A flag does not stop a modified client; only a signature does. |
| `sculk-testkit-velocity` | The fakes need only the neutral interfaces. |

## Consequences

`./gradlew :integration-tests:connection:verifyConnection` drives real clients through every hook on Paper
1.21.4 and 26.3 and asserts the 1.21.4 degradations (no login cookies, steps after join);
`verifyVelocity` covers a proxy gate, an initial route through a stopped server, steps, a signed cookie,
links, a transfer and a status ping on Velocity 4.3.1. The test client keeps a cookie jar, answers cookie
requests and reports transfers and links without following them.
