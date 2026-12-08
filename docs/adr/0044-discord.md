# ADR-0044: Discord as a validated Components V2 tree, webhooks over HTTP and a JDA backend

**Status**: Accepted · **Date**: 2026-12-07 · **Supersedes**: —

## Context

Plugins post to Discord for staff alerts, store and vote announcements, server status and linked
accounts, and a few answer slash commands and buttons. Each one today builds JSON by hand or depends
on JDA directly, concatenates player names into Markdown (so `**`, `@everyone` and links pass
through), learns Discord's limits from a 400 in production, and ignores rate limits until a webhook is
blocked. Discord's Components V2 (containers, sections, galleries, separators) replaced embeds as the
way to lay out a rich message, and on 16 November 2026 channels a bot cannot view started arriving
obfuscated. MODULES.md places this as `sculk-discord` (neutral) and `sculk-discord-jda` (backend);
docs/research/l-resource-packs-and-discord.md fixes JDA 6.7.0 as the first backend and leaves the
exact component limits to be read from Discord's documentation, which this ADR records.

## Decision

- **A sealed, immutable message tree.** `ComponentsMessage` holds top-level `Container`,
  `TextDisplay`, `Section`, `MediaGallery`, `Separator`, `FileDisplay` and `ActionRow` components;
  `ClassicMessage` holds content, embeds and rows. Sealed interfaces (`ContainerChild`,
  `SectionAccessory`, `RowItem`, `ModalInput`) make a misplaced component a compile error rather than a
  400. Lists are copied in. A `componentsMessage { }` builder (`@DslMarker`, no operator overloads) is
  sugar over the same classes.
- **Limits are validated before anything is sent.** `DiscordMessage.validate()`, `Modal.validate()`
  and `CommandSet.validate()` return `SculkResult`, failing with `DiscordFailure.Invalid` listing every
  problem with its path (`components[0].children[2]: ...`). Every send, reply and registration
  validates first. The constants live in `DiscordLimits`, read from Discord's developer documentation
  on 2026-12-07: 40 components and 4000 text characters per Components V2 message, 1 to 3 texts per
  section, 1 to 10 gallery items, 5 buttons or 1 select per row, unique `custom_id` (1 to 100) and
  numeric ids, the embed and content limits, 1 to 5 modal components, 2 to 10 radio options, 1 to 10
  checkbox options, and the command name pattern, option and choice counts and 8000-character total.
- **Values are escaped; templates are trusted.** `DiscordMarkdown.render(template, "name" to value)`
  fills `<name>` placeholders, escaping each value (`*_~\`|><#-[]()@:.!+` and the backslash), so a
  player name cannot format, mention or link. `Markdown` values (`timestamp`, `user`, `role`,
  `channel`, `link`, `code`) are inserted as written. `link` refuses non-HTTP URLs and keeps a label
  from closing the link. `AllowedMentions.NONE` is the default for every message.
- **JSON is written, not reflected.** `DiscordJson` builds `JsonObject`s with kotlinx-serialization-json,
  so public types carry no `@Serializable` and the ABI stays the API. A components message always sets
  `IS_COMPONENTS_V2` (1 << 15); a golden file pins the encoding of the premium example.
- **Webhooks need no bot.** `DiscordWebhook.parse(Secret(url))` accepts only Discord webhook URLs and
  sends over the JDK `HttpClient` with redirects off, so the token never leaves for another host. Every
  send uses `wait=true` and returns the message id; `thread_id` and `with_components=true` are added
  when needed. Webhooks not owned by an application refuse interactive components up front, as Discord
  would. Sends on one webhook are serialised. A 429 waits `retry_after` (body, else `Retry-After`) and
  retries, up to `maxRetries` and `maxRetryWait`, else fails with `RateLimited`; a bucket reporting
  `X-RateLimit-Remaining: 0` is slept out before the next request; 5xx backs off exponentially; 404 is
  `WebhookGone`, which the caller should stop using. Failures and `toString` never contain the token.
- **Interactions are typed and answered once.** Commands, context menus, buttons, selects and modal
  submissions (text, string select, radio group, checkbox group, checkbox) arrive as sealed
  `Interaction` subtypes with typed option and value accessors. The first answer (`reply`, `defer`,
  `update`, `deferUpdate`, `openModal`) wins; a second, or a follow-up before any answer, is
  `InteractionExpired`, not an exception from the backend.
- **A bot is a scope-owned handle over a backend SPI.** `DiscordBot.start(scope, backend)` connects
  `DiscordBackend` and returns a `DiscordBot` closed with the scope. Handlers register by command name
  or `custom_id` prefix (longest prefix wins) and run on the I/O dispatcher. `awaitButton` and
  `awaitModal` are collectors: a press with that exact id goes to the waiting coroutine, not to
  handlers, until its timeout (`SculkFailure.Timeout`), its cancellation or the scope's close.
- **JDA 6.7.0, compileOnly, never shaded.** `JdaMapping` maps the tree, modals and commands to JDA's
  types and is checked against `DiscordJson` through JDA's own serialisation, offline. `JdaBackend`
  logs in with `createLight` and no intents beyond the implicit `GUILDS`: interactions need none, so a
  bot needs no privileged intent unless the plugin reads messages or members. Channel lookups report
  `ChannelInfo.hidden` and no name for obfuscated channels.
- **`FakeDiscord` in `sculk-testkit`** records sends and registrations and simulates commands, presses,
  selects and modal submissions. It refuses what no user could do: a command never registered, a
  button on no delivered message, a modal never opened.
- **Everything is `@SculkExperimental`.**

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Expose JDA's types | Ties every consumer to one library's API and release cadence, and webhooks would need a JDA instance. |
| `@Serializable` public classes | Puts generated serializers in the ABI and couples Kotlin names to wire names; the encoder is small and golden-tested. |
| Escape with `replace()` on a template | Escapes the template's own formatting too, and the CLAUDE.md rule forbids it; placeholders are filled once. |
| Retry 429 inside the HTTP client | Hides the wait from the coroutine and from cancellation; the loop is explicit and bounded. |
| Discord4J or Kord as first backend | The research note keeps JDA as the first backend; the SPI leaves room for another. |
| Shade JDA | It brings OkHttp, Jackson and nv-websocket-client; Paper's `libraries` loader keeps them out of the plugin jar. |

## Consequences

A plugin builds a premium message with typed components, cannot inject Markdown or mentions through
values, learns of a limit before Discord does, and tests its bot without a network. Limits Discord
changes need a release; `DiscordLimits` makes them one place. Some limits are not stated by Discord
and are not enforced: no per-container child maximum beyond the 40-component total. The 20 MiB
attachment limit comes from the research note and the 1 to 80 username limit from the webhook-name
documentation. JDA's event-to-interaction mapping runs only with a gateway and is not tested here; the
mapping of messages, modals and commands is. The fake does not model the three-second answer window
or rate limits. JDA reaches LGPL-2.1 through `trove4j` and `jna` (LICENSING.md); it stays a runtime
library the server downloads.
