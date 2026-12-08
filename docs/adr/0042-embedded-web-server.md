# ADR-0042: A small embedded web server on Ktor CIO

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Some things a plugin offers live outside the game: a resource pack the client downloads, a webhook
from a store or a vote site, a health or metrics endpoint a monitor polls. Each plugin that needs
one today embeds its own HTTP server, usually bound to every interface, with no body limit, no
timeout, a home-made signature check compared with `==`, and a file handler that a `..` walks out
of. The owner's rule is that anything a player does belongs in game, so this is not a dashboard
framework: it is the smallest HTTP layer those few endpoints need, with the security decisions made
once. MODULES.md places it as `sculk-web` (neutral: routes, lifecycle, auth, health) and
`sculk-web-ktor` (the engine), and `sculk-resourcepack-ktor` will host packs on it.
k-m5-upstreams.md fixes the library: Ktor 3.6.2, Apache-2.0.

## Decision

- **Routes as data.** A `Route` is a method, a pattern and a suspend handler returning a
  `WebResponse`. Patterns hold literal segments, `{name}` parameters and a final `{name...}` rest,
  each named by a typed `PathParam` (`string`, `int`, `long`, `uuid`, `of`, `path`); a segment the
  parameter cannot parse means the route does not match (404), never a handler call. Literals win
  over parameters and parameters over a rest, so registration order never matters, and two routes
  of the same method and shape fail at build time. `HEAD` is answered by the `GET` route, `405`
  lists `Allow`.
- **The engine is an SPI; the dispatcher owns HTTP semantics.** `WebEngine` binds a socket and hands
  each request, target still encoded and body unread, to a `WebDispatcher`. Routing, decoding,
  limits, auth, health, conditional `GET` and error answers live in the neutral module, so the Ktor
  engine and `FakeWebEngine` in `sculk-testkit` behave identically.
- **Security defaults.** Bind `127.0.0.1` unless configured. Forwarded headers are ignored unless the
  peer is in `trustedProxies`, then the right-most untrusted `X-Forwarded-For` entry is the client.
  Bodies are capped (1 MiB, per route overridable; a declared or streamed body past the cap is 413
  without reading on), a request's body read and handler share one timeout (30 s, 503), idle
  connections close after 45 s, and a target past 4096 characters is 414. Every response carries
  `X-Content-Type-Options: nosniff`; errors are short plain text with `Cache-Control: no-store`; a
  handler that throws answers 500 with no detail and its exception goes to the scope's failure
  handler, the plugin log. Percent-decoding happens once, strictly, and control characters in a
  segment are 400.
- **Traversal impossible by construction.** A file can be served only through a `SafePath` (no empty,
  `.`, `..` or dot-leading segment, no `/`, `\`, `:`, control or Windows-reserved characters, no
  trailing dot or space) resolved by a `FileRoot`, which also refuses anything whose real path
  leaves the root after links are followed. Directories are 404: there is no listing and no index.
- **Auth before body.** `WebAuth.bearer` and `WebAuth.sharedSecret` run before the body is read, so
  an unauthenticated caller cannot make the server buffer an upload. `WebAuth.hmacSha256` verifies a
  GitHub-style signature over the raw body. Token comparisons hash both sides with SHA-256 and
  compare digests with `MessageDigest.isEqual`, so neither content nor length leaks; secrets are at
  least 12 characters. Failures are 401 with no detail.
- **Rate limits and health.** `RateLimit` is a token bucket per client address, server-wide and per
  route, bounded at 10 000 addresses, answered 429 with `Retry-After` before auth. The health
  endpoint (`/health` by default, optionally behind auth, removable) runs named checks with a 5 s
  limit and shows only names and up or down.
- **Resource packs are a natural consumer.** `WebResponse.bytes(..., etag = ETag.sha1(bytes))` gives
  the hash Minecraft checks, and a matching `If-None-Match` is 304. Range requests are not
  implemented: the client downloads packs whole.
- **Lifecycle and threading.** `WebServer.start(scope, engine, settings, routes)` returns
  `SculkResult`, failing with `WebFailure.PortInUse` or `CannotBind`, each with a hint. The server is
  owned by the scope and stops when it closes; stopping frees the port before it returns, so a
  plugin re-enabled at once can bind it again. Handlers run on the I/O dispatcher with the scope's
  execution in their context, so blocking I/O is allowed and `withGlobal`, `withRegion` and
  `withEntity` reach the world.
- **Ktor CIO, compileOnly, never shaded.** `sculk-web-ktor` uses only the CIO engine: no Ktor plugins,
  one pipeline interceptor. Consumers load `io.ktor:ktor-server-cio` through Paper's `libraries`.
- **Everything is `@SculkExperimental`.**

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Ktor routing and plugins | Their behaviour (and their defaults, such as status pages) would differ between the real engine and the fake; routing is a few hundred lines that the fake then shares exactly. |
| Ktor on Netty | The server already ships Netty; a second, unrelocated copy is silently replaced by the server's, and relocating it doubles its size. CIO is pure Kotlin on `ktor-network`. |
| The JDK's `com.sun.net.httpserver` | No coroutines, a thread per exchange by default, no idle timeout and no streaming body limit without wrapping every stream. |
| Shade Ktor | It brings kotlinx-coroutines, kotlinx-io and `ktor-network`; a shaded unrelocated copy clashes with the plugin's own, and relocating Kotlin libraries breaks their metadata. |
| Bind every interface by default | Most endpoints are polled by a proxy or a monitor on the same machine; exposure should be a decision. |
| Signed timestamps on webhooks | Senders (GitHub, Tebex, vote sites) decide the scheme; the common one signs only the body. Documented as replayable; handlers should be idempotent. |
| Range requests | Minecraft downloads packs whole; a later consumer can add them behind the same `WebBody.File`. |

## Consequences

A plugin gets a safe embedded endpoint in a few lines, testable without a socket. The limits are
per server and per route, not per connection: a slow client holding many idle connections is
bounded by the idle timeout, not by a connection cap, which a reverse proxy should enforce for an
exposed server. `ktor-server-core` depends on `kotlin-reflect`; Sculk's rule against it covers
Sculk's own runtime classpath, which Ktor never joins, but a plugin that loads Ktor loads it too. TLS is out of scope; put a reverse proxy in front of anything public. The real
engine is tested over a loopback socket with the JDK's HTTP client and raw request bytes; loading
Ktor through Paper's `libraries` is the same mechanism Lettuce uses and is not proved on a server
here.
