# ADR-0041: Network messages in signed frames over pluggable transports

**Status**: Proposed · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Plugins on a network of Paper servers behind Velocity need to tell each other things (a player was
punished, a vote arrived) and ask each other things (is this player online, how many are in this
queue). Two carriers exist. Plugin messaging is free and always present, but it rides on a player's
connection: a backend with nobody online cannot send or receive, and a modified client can put any
bytes on any channel. Valkey (or Redis) pub/sub reaches every server whatever its player count, but
needs a server and a client library. REBUILD.md fixes the split: the Valkey transport lives in its own
`sculk-network-valkey`, plugin messaging reports a missing carrier, and nothing routes through
`sculk-data`. k-m5-upstreams.md fixes the library: Lettuce 7.9.0 (MIT), `compileOnly`, never shaded.

## Decision

- **Typed messages and requests.** `MessageType<T>(id, serializer)` and
  `RequestType<Q, R>(id, request, response)` name a payload by a lower-case namespaced id and encode
  it with kotlinx-serialization CBOR, ignoring unknown keys so a newer sender's added fields do not
  break an older receiver. `Network.send`, `broadcast` and `request` return `SculkResult`; a request
  fails as `NoResponder`, `Remote` (the responder's failure reason), `Timeout`,
  `NoCarrier`, `TooLarge` or `Closed`, each distinct. One listener and one responder per type.
- **Handlers declare where they run.** `listen` and `respond` take an `ExecutionContext`, checked
  against the platform's executor when registered: `Global` or `Async` on Paper, `Proxy` or `Async`
  on Velocity. A responder runs under the request's own timeout.
- **Frames are versioned, bounded and signed.** Layout: magic `SK`, version 1, kind (message,
  request, response, failure), id, correlation, sent-at, timeout, sender, recipient, type id,
  payload, then HMAC-SHA256 over everything before it. The MAC key is derived from a shared secret of
  at least 12 characters. It is a dedicated random secret, never Velocity's `forwarding.secret`:
  plugin config leaks more often than the proxy's secret, and a leaked forwarding secret lets anyone
  log in to a backend as any UUID. With a `NodeIdentity`, version 2 frames add the sender's Ed25519
  signature after the MAC, so a node holding the shared secret cannot sign as another. A receiver checks the size,
  magic, version and MAC in constant time before it parses anything, then drops frames older than
  `maxFrameAge` (60 s) and ids it has seen in that window. Payloads are capped by `maxPayload`
  (32 000 bytes by default) and by the transport's frame size; an oversized send fails before it
  leaves the server. Counters for each rejection are in `Network.stats()`.
- **A transport SPI.** `NetworkTransport` sends opaque frames to a node and reports per node whether
  it has a carrier, as a `Capability`. The network never queues: with no carrier a send fails with
  `NoCarrier`, whose hint names `sculk-network-valkey`.
- **Plugin messaging through a platform-api contract.** `studio.sculk.messaging.PluginMessaging` is
  implemented by `PaperRuntime.messaging` and `VelocityRuntime.messaging`, with `FakePluginNetwork`
  in `sculk-testkit`. A backend can only reach the proxy, through any online player; the proxy
  reaches a backend through any player connected to it and relays frames between backends by reading
  the recipient from the frame. The proxy handles its channel first (highest priority) and marks
  every message handled, so frames from a client are never forwarded to a backend and frames from a
  backend never reach a client.
- **Valkey pub/sub in `sculk-network-valkey`.** One channel per node plus one for broadcasts. A publish
  that no subscriber received for an addressed node fails with `NoCarrier`. Lettuce is `compileOnly`;
  plugins load it through Paper's `libraries` in plugin.yml (or shade it relocated together with its
  Netty and Reactor).
- **Everything is `@SculkExperimental`.**

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Queue messages until a player joins | Silent delay with unbounded memory; a backend with no players may wait hours. A failure the caller can see is honest. |
| JSON payloads | Larger on a 32 KiB channel; CBOR uses the same serializers. |
| Trust plugin messages without a MAC | Any client can write to any channel the proxy forwards; Velocity forwards unknown channels. |
| Encrypt frames | Network traffic between proxy and backends is already on a private link in practice; integrity is what a forged client message threatens. Revisit if a transport crosses untrusted networks. |
| Shade Lettuce | An unrelocated Netty is silently replaced by the server's; relocating Netty doubles its footprint. |
| GLIDE, or the Lettuce 8.0 betas | Native code per platform, and unreleased. |
| Route through `sculk-data` | Rejected in REBUILD.md: a database is not a message bus. |

## Consequences

Plugin authors get one API over two carriers and choose by need: plugin messaging for free, Valkey
when servers may be empty. Every frame costs at most 263 bytes of header and MAC and one HMAC per side.
A secret shared by every node means any node can impersonate any other; per-node keys can come later
behind the same frame version. The replay window holds up to 100 000 ids. The real Paper and Velocity
suite proves plugin messaging end to end with a real client as the carrier; the Valkey transport is
tested against a real Valkey in Testcontainers but not inside a running Paper or Velocity.
