# Security

## Reporting a vulnerability

Email security@sculk.studio or use GitHub's private vulnerability reporting on this repository.
Do not open a public issue. Expect an acknowledgement within 72 hours and a fix or mitigation
plan within 14 days for anything rated high or critical. Reporters are credited in the release
notes unless they ask otherwise.

Supported for security fixes: the latest 6.x release. The 5.x line takes fixes on its own `5.x`
branch, so report a weakness there too.

## Threat model

Sculk is a library. Its attack surface is whatever a plugin author can be made to misuse, plus
the untrusted inputs the framework itself parses. Each threat below names the control the
framework enforces and the module that owns it.

| Threat | Control in brief | Owner |
| --- | --- | --- |
| [MiniMessage injection](#minimessage-injection) | Values enter templates only as unparsed or component placeholders | `sculk-text` |
| [Markup in placeholder values](#markup-in-placeholder-values) | Values and tag arguments are never parsed | `sculk-placeholders` |
| [Markup in player chat](#markup-in-player-chat) | Messages enter as components; formatting is an allow-list of style tags | `sculk-chat` |
| [Click values and forged callbacks](#click-values-and-forged-callbacks) | URLs and commands validated; callback presses checked against their owner | `sculk-text`, `sculk-chat` |
| [Markup from external placeholders](#markup-from-external-placeholders) | Treated as values unless an expansion is explicitly trusted | `sculk-placeholders` |
| [Plugin-message spoofing](#plugin-message-spoofing) | Every frame signed with HMAC-SHA256 and checked before decoding | `sculk-network` |
| [Oversized or malformed frames, replay](#oversized-or-malformed-frames-replay) | Size limits, bounded decoding, replay windows | `sculk-network`, `sculk-core` |
| [Packet trust](#packet-trust) | Non-blocking listeners, schema-bound trust, rate- and reach-limited clicks | `sculk-packets-*`, `sculk-npcs-packets` |
| SQL injection | Query DSL and prepared statements only; identifiers quoted per dialect from a fixed allow-list of characters; raw SQL needs an explicit, visibly named escape hatch | `sculk-data` |
| Path traversal in config, resource packs, datapacks, file watching | Every path from configuration or network is resolved against its base directory and refused if it escapes; `sculk-config` reads only the file a plugin names | `sculk-resourcepack`, `sculk-registry` |
| [ZIP traversal and decompression bombs](#zip-traversal-and-decompression-bombs) | Bounded, entry-by-entry reading with path checks | `sculk-resourcepack` |
| [SSRF from configuration](#ssrf-from-configuration) | `https` to public addresses only, every redirect checked, size and time capped | `sculk-resourcepack` |
| [Resource-pack hosting](#resource-pack-hosting) | Only published packs, content-addressed, rate limited, loopback by default | `sculk-resourcepack-ktor` |
| [Secrets in logs and error output](#secrets-in-logs-and-error-output) | `Secret` prints as `<redacted>`; errors never echo secret text | `sculk-config`, `sculk-core` |
| [Malicious or malformed configuration](#malicious-or-malformed-configuration) | Bounded parsing; a failed load, reload or save changes nothing | `sculk-config` |
| [Forged or replayed dialog answers](#forged-or-replayed-dialog-answers) | One answer per showing, only for the latest showing | `sculk-dialogs` |
| [Staff editing configuration in game](#staff-editing-configuration-in-game) | Treated as operator-equivalent; permission checked at every save | `sculk-config-admin` |
| Discord mention and markdown injection | Relayed text is escaped and allowed mentions default to none | `sculk-discord` |
| [Licence replies](#licence-replies) | HTTPS, bounded replies and verified offline leases | `sculk-licensing` |
| [Web authentication](#web-authentication) | Nothing open by default; constant-time auth; bounded requests; confined file serving | `sculk-web` |
| Unbounded caches and queues | Every cache is bounded; every queue has a capacity and a documented overflow policy | `sculk-cache`, `sculk-core` |
| [Cache events on Valkey](#cache-events-on-valkey) | Events and stored values signed and length-checked before decoding | `sculk-cache-valkey` |
| [Weak signing and authentication secrets](#weak-signing-and-authentication-secrets) | At least 32 bytes, one derived key per use | `sculk-core`, `sculk-network`, `sculk-cache-valkey`, `sculk-web`, `sculk-connection` |
| Blocking IO on tick threads | Repositories, caches and HTTP are suspend-only; development diagnostics detect blocking on tick runners | all |

Each row must have at least one test that demonstrates the attack failing. A new feature that
introduces a new trust boundary adds a row here in the same change.

## Controls in detail

### MiniMessage injection

Templates are trusted, values are not. Values enter only through unparsed or component placeholders,
and nothing calls `replace()` on a template before parsing. The API shape enforces it, and a test
renders `<red>` from a value as literal text.

### Markup in placeholder values

A value is shown as its string form, unparsed, or as a component its placeholder built; arguments
reach resolvers as strings. Tests render a value carrying `<red>` and a click event, and an argument
carrying `<red>`, as literal text.

### Markup in player chat

- A message enters the chat template as a component and is never parsed.
- Players holding the chat formatting permission get only an allow-list of style tags: colours,
  decorations, gradient, rainbow and reset. Click, hover, insertion, selector, NBT, score, keybind and
  newline tags stay literal text.
- Section signs, control characters and lone surrogates are removed before anything sees the text, and
  a message over the length limit is blocked.
- Tested with a real client on every anchor, with `<click:run_command:/op>`, `<hover>`, `<selector>`,
  `<nbt>`, `<score>`, `&` and `§` codes, and messages up to 4096 characters.

### Click values and forged callbacks

`TextActions` accepts only `http` and `https` URLs with a host, and refuses line breaks, control
characters, `§` and lone surrogates in every value; a command argument must be one token. A callback
click is checked when pressed against the callback's player, permission, uses and lifetime, so an id
copied to another client runs nothing, and a refused press spends no use. Proved with two real
clients.

### Markup from external placeholders

PlaceholderAPI and MiniPlaceholders results are treated as values unless the integration is explicitly
configured to trust an expansion.

### Plugin-message spoofing

- Paper cannot tell a frame a client sent on the channel from one the proxy sent, so every frame
  carries an HMAC-SHA256 over the whole frame, keyed from the network secret. An unsigned, tampered,
  stale or replayed frame is dropped before anything in it is decoded.
- The proxy consumes every client message on an open channel, so none reaches a backend through it.
- The proxy drops a backend's frame that names another sender, so a compromised backend cannot speak
  as the proxy over plugin messaging.
- Over Valkey every node holds the shared secret, so a frame's sender is only as trustworthy as the
  least trusted node, unless each node signs with its own key (`NodeIdentity`).
- Use a dedicated secret, never Velocity's `forwarding.secret`.

### Oversized or malformed frames, replay

A hard maximum frame size, a bounded serializer, correlation IDs with expiry, and rejection without
deserialising further. There is no arbitrary object deserialisation anywhere. Before a payload is
decoded, every array, map and string length its CBOR declares must fit in the bytes that follow, and
nesting stops at 64, so a five-byte header cannot make the decoder allocate for 2^31 elements. Frame
and payload decoding are fuzzed (`FrameFuzzTest`).

### Packet trust

- Packet listeners never block and never trust client-supplied coordinates or entity IDs beyond the
  packet's own schema. Development diagnostics flag blocking calls on packet threads.
- A packet a guard cancels never reaches Paper's packet limiter, so clicks on virtual entities and
  packet NPCs are limited before anything is scheduled: about twenty a second per viewer, one waiting
  task per viewer and entity, and a kick for a viewer who floods far past that.
- A click is handled only within the viewer's entity interaction range plus the server's own
  tolerance, checked on the viewer's thread, unless the entity opts out.

### ZIP traversal and decompression bombs

Resource-pack archives are read entry by entry in bounded chunks, at most 65 536 files and 1 GiB
unpacked. An entry with an absolute, empty, `.` or `..` segment or a backslash is refused (ADR-0043).
Datapack archives get the same controls with their reader, which does not exist yet.

### SSRF from configuration

`ExternalPackHost.fetch` downloads only `https` from public addresses unless the operator opts in.
Loopback, private, carrier-grade NAT (`100.64.0.0/10`), link-local, wildcard and IPv6 unique-local
addresses are refused; every redirect (at most three) is checked again; the response is capped at
250 MiB; and one deadline bounds the whole fetch, body included. The check resolves the host before
connecting, so it guards against configuration mistakes, not an attacker who controls DNS.

### Resource-pack hosting

The embedded host serves only packs the plugin published, from memory, at paths named by their SHA-1,
with the SHA-1 as the `ETag`. Every other path is 404, requests are rate limited per client, and it
binds `127.0.0.1` unless told otherwise (ADR-0042, ADR-0043). Each build is held once and every
response streams that copy. Downloads in flight are capped in total (503) and per client (429), both
with `Retry-After`; `HEAD` or a satisfied `If-None-Match` takes no slot.

### Secrets in logs and error output

- Values typed `Secret` print as `<redacted>` in every string conversion. A configuration error never
  echoes a `Secret` value, and a YAML syntax error reports the problem and line, never the line's text.
- The configuration file is the only place a secret's plain text is written; a generated file holds
  the type's default, which is a placeholder.
- Text given to `ConfigFile.update`, which the in-game editor uses, is literal, so `${NAME}` typed by
  staff is saved as written and never resolved. The editor shows a setting read from the environment
  as its placeholder and leaves it to the file.
- Database URLs are logged without credentials.

### Malicious or malformed configuration

Parsing is bounded by snakeyaml-engine's alias and input-size limits. Every load, reload and save runs
the same checks, and one that fails changes neither the file nor the value in use. A file is written
only if what is written parses again, and a reader error snakeyaml-engine throws as anything but its
own exception is reported as invalid YAML. Fuzzed (`ConfigFileFuzzTest`).

### Forged or replayed dialog answers

A dialog showing is answered at most once, by its first press, and only while it is the latest dialog
shown to that player; a closed showing, an older one or a player who left runs nothing. A registered
dialog with no placements answers only a player Sculk showed it to; one with placements answers
anyone, so its press is client-forgeable input, gated by `canPress`. Answers are read by declared input
kind and checked.

### Staff editing configuration in game

Editing configuration is treated as operator-equivalent. An editor built with a permission checks it
when it opens and again on the player's thread at every save, so staff who lose it while the editor is
open save nothing; an `editable` filter keeps settings out of it. Text entered is literal, and settings
read from the environment stay in the file.

### Licence replies

The licence client sends the key only in the HTTPS request body to a plugin-supplied endpoint. The default
transport follows no redirects and limits each reply to 16 KiB. A provider supplies bytes for verification.
Only a verified answer bound to this request can refuse startup. The client retains the signed receipt for
offline use and writes its own files with owner-only permissions on POSIX. Keep key sources and request
bodies out of logs, reports and support bundles.

### Web authentication

- No default-open endpoints: a server binds `127.0.0.1` unless the operator names a host, and
  forwarded headers count only from trusted proxies.
- Bearer, shared-secret and HMAC webhook checks compare SHA-256 digests in constant time, and the first
  two run before the body is read. Bodies, request time and targets are bounded.
- File serving goes through `SafePath` and `FileRoot`, so it cannot leave its root or list a directory.
  A file is served only when its real path names the requested segments (case aside), so neither a
  link nor a Windows short name such as `ENV~1` reaches a dotfile.
- Rate limits count an IPv6 client by its /64 (configurable), so rotating addresses in one network earns
  no fresh burst. A `PathParam.string` never matches `.`, `..` or a segment holding a decoded `/` or `\`.
- Handler errors answer 500 with no detail. Health endpoints show check names and up or down, never an
  error (ADR-0042).

### Cache events on Valkey

- Every cache event, and every value stored under a cache's keys, carries an HMAC-SHA256 under a key
  derived from the cache secret and domain-separated from every other use. An event is signed over
  every byte; a value over the cache name, key and stored bytes, so it cannot be moved to another key.
- An event or value without a valid signature is dropped and reported before anything in it is
  decoded. An event sent more than 60 seconds from the receiver's clock is dropped, which bounds replay.
- Signing is required unless the plugin calls `CacheSigning.unsafeUnsigned()`, which makes Valkey
  access the trust boundary.
- Every length in an event is checked against the bytes received before anything is allocated, and a
  malformed event is dropped and reported. A stored value's CBOR lengths are checked the same way
  before it is decoded, and one that fails reads as missing.
- Both are fuzzed (`CacheEventFuzzTest`), and a message not signed with the key never decodes.

### Weak signing and authentication secrets

One rule (`SecretPolicy`) covers every secret Sculk signs or authenticates with: network frames, cache
events, web bearer, shared-secret and HMAC auth, and login cookies. A secret needs at least 32 bytes of
UTF-8, the size of the HMAC-SHA256 key, because a captured signed message lets an attacker try short,
human-chosen secrets offline. A setting built in code throws; a secret from configuration fails with
`InvalidInput` that names its length, never its text, and says how to generate one. Each use derives
its own key from the secret, so one reused for two purposes never signs the same bytes for both.

## Dependencies

Dependency versions are pinned in the version catalog and verified (`gradle/verification-metadata.xml`). Renovate opens
update pull requests; nothing is merged without CI. Every release ships a CycloneDX SBOM and
signed artifacts.
