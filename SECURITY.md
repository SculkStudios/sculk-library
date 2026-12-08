# Security

## Reporting a vulnerability

Email security@sculk.studio or use GitHub's private vulnerability reporting on this repository.
Do not open a public issue. Expect an acknowledgement within 72 hours and a fix or mitigation
plan within 14 days for anything rated high or critical. Reporters are credited in the release
notes unless they ask otherwise.

Supported for security fixes: the latest 6.x minor and, until 6.0 ships, the latest 5.x release
on `main`.

## Threat model

Sculk is a library. Its attack surface is whatever a plugin author can be made to misuse, plus
the untrusted inputs the framework itself parses. Each threat below names the control the
framework enforces and the module that owns it.

| Threat | Control | Owner |
| --- | --- | --- |
| MiniMessage injection via player-controlled text | Templates are trusted, values are not. Values enter only through unparsed or component placeholders. No `replace()` on a template before parsing. Enforced by API shape and a test that renders `<red>` from a value as literal text. | `sculk-text` |
| A placeholder value or tag argument containing markup | A value is shown as its string form, unparsed, or as a component its placeholder built; arguments reach resolvers as strings. Tested by rendering a value carrying `<red>` and a click event, and an argument carrying `<red>`, as literal text. | `sculk-placeholders` |
| PlaceholderAPI or MiniPlaceholders output containing markup | External placeholder results are treated as values unless the integration is explicitly configured to trust an expansion. | `sculk-placeholders` |
| Plugin-message spoofing from a client pretending to be the proxy | Paper cannot tell a frame a client sent on the channel from one the proxy sent, so every frame carries an HMAC-SHA256 over the whole frame, keyed from the network secret, and is dropped unsigned, tampered, stale or replayed before anything in it is decoded. The proxy consumes every client message on an open channel, so none reaches a backend through it. The proxy drops a backend's frame that names another sender, so a compromised backend cannot speak as the proxy over plugin messaging. Over Valkey, where every node holds the shared secret, a frame's sender is only as trustworthy as the least trusted node unless each node signs with its own key (`NodeIdentity`). Use a dedicated secret, never Velocity's `forwarding.secret`. | `sculk-network` |
| Oversized or malformed network frames, replay | Hard maximum frame size, bounded serializer, correlation IDs with expiry, rejection without deserialising further. No arbitrary object deserialisation anywhere. | `sculk-network` |
| Packet trust | Packet listeners never block and never trust client-supplied coordinates or entity IDs beyond the packet's own schema. Development diagnostics flag blocking calls on packet threads. A packet a guard cancels never reaches Paper's packet limiter, so clicks on virtual entities and packet NPCs are limited before anything is scheduled: about twenty a second per viewer, one waiting task per viewer and entity, and a kick for a viewer who floods far past that. A click is handled only within the viewer's entity interaction range plus the server's own tolerance, checked on the viewer's thread, unless the entity opts out. | `sculk-packets-*`, `sculk-npcs-packets` |
| SQL injection | Query DSL and prepared statements only. Identifiers are quoted per dialect from a fixed allow-list of characters. Raw SQL requires an explicit, visibly named escape hatch. | `sculk-data` |
| Path traversal in config, resource packs, datapacks, file watching | Every path from configuration or network is resolved against its base directory and rejected if it escapes it. `sculk-config` reads only the file a plugin names and resolves no paths of its own. | `sculk-resourcepack`, `sculk-registry` |
| ZIP traversal and decompression bombs | Resource-pack archives are read entry by entry in bounded chunks, at most 65 536 files and 1 GiB unpacked, and an entry with an absolute, empty, `.` or `..` segment or a backslash is refused (ADR-0043). Datapack archives: to come with their reader. | `sculk-resourcepack` |
| Arbitrary URL fetching and SSRF from configuration | `ExternalPackHost.fetch` downloads only `https` from public addresses unless the operator opts in: loopback, private, carrier-grade NAT (`100.64.0.0/10`), link-local, wildcard and IPv6 unique-local addresses are refused, every redirect (at most three) is checked again, the response is capped at 250 MiB, and one deadline bounds the whole fetch, body included. The check resolves the host before connecting, so it guards against configuration mistakes, not an attacker who controls DNS. | `sculk-resourcepack` |
| Resource-pack hosting | The embedded host serves only packs the plugin published, from memory, at paths named by their SHA-1, with the SHA-1 as the `ETag`; every other path is 404, requests are rate limited per client, and it binds `127.0.0.1` unless told otherwise (ADR-0042, ADR-0043). Each build is held once and every response streams that copy, never a new one; downloads in flight are capped in total (503) and per client (429), both with `Retry-After`, and `HEAD` or a satisfied `If-None-Match` takes no slot. | `sculk-resourcepack-ktor` |
| Secrets in logs and error output | Values typed `Secret` print as `<redacted>` in every string conversion. A configuration error never echoes a `Secret` value, and a YAML syntax error reports the problem and line, never the line's text. The configuration file is the only place a secret's plain text is written; a generated file holds the type's default, which is a placeholder. Text given to `ConfigFile.update`, which the in-game editor uses, is literal, so `${NAME}` typed by staff is saved as written and never resolved; the editor shows a setting read from the environment as its placeholder and leaves it to the file. Database URLs are logged without credentials. | `sculk-config`, `sculk-core` |
| Malicious or malformed configuration | Parsing is bounded by snakeyaml-engine's alias and input-size limits. Every load, reload and save runs the same checks, and one that fails changes neither the file nor the value in use. | `sculk-config` |
| Forged or replayed dialog answers | A dialog showing is answered at most once, by its first press, and only while it is the latest dialog shown to that player; a closed showing, an older one or a player who left runs nothing. A registered dialog with no placements answers only a player Sculk showed it to; one with placements answers anyone, so its press is client-forgeable input, gated by `canPress`. Answers are read by declared input kind and checked. | `sculk-dialogs` |
| Staff editing configuration in game | Editing configuration is treated as operator-equivalent. An editor built with a permission checks it when it opens and again on the player's thread at every save, so staff who lose it while the editor is open save nothing; an `editable` filter keeps settings out of it. Text entered is literal and settings read from the environment stay in the file. | `sculk-config-admin` |
| Discord mention and markdown injection | Relayed text is escaped and allowed mentions default to none. | `sculk-discord` |
| Web authentication | No default-open endpoints: a server binds `127.0.0.1` unless the operator names a host, and forwarded headers count only from trusted proxies. Bearer, shared-secret and HMAC webhook checks compare SHA-256 digests in constant time, and the first two run before the body is read. Bodies, request time and targets are bounded. File serving goes through `SafePath` and `FileRoot`, so it cannot leave its root or list a directory, and a file is served only when its real path names the requested segments (case aside), so neither a link nor a Windows short name such as `ENV~1` reaches a dotfile. Rate limits count an IPv6 client by its /64 (configurable), so rotating addresses in one network earns no fresh burst. A `PathParam.string` never matches `.`, `..` or a segment holding a decoded `/` or `\`. Handler errors answer 500 with no detail. Health endpoints show check names and up or down, never an error (ADR-0042). | `sculk-web` |
| Unbounded caches and queues | Every cache is bounded; every queue has a capacity and a documented overflow policy. | `sculk-cache`, `sculk-core` |
| Cache events on Valkey | Cache writes and invalidations travel on a Valkey channel without authentication: anyone who can publish there can already write the cached keys, so Valkey access is the trust boundary. Every length in an event is checked against the bytes received before anything is allocated, and a malformed event is dropped and reported. | `sculk-cache-valkey` |
| Blocking IO on tick threads | Repositories, caches and HTTP are suspend-only; development diagnostics detect blocking on tick runners. | all |

Each row must have at least one test that demonstrates the attack failing. A new feature that
introduces a new trust boundary adds a row here in the same change.

## Dependencies

Dependency versions are locked and verified (`gradle/verification-metadata.xml`). Renovate opens
update pull requests; nothing is merged without CI. Every release ships a CycloneDX SBOM and
signed artifacts.
