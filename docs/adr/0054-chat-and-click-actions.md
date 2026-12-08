# ADR-0054: Chat over the renderer, checked click actions and scope-owned callbacks

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

Sculk had no chat handling and no click or hover helpers (`docs/research/o1-text-chat-ui.md` §0,
`o2-paper-api-gaps.md` item 1). Chat is the most common text plugin, and the easiest to get wrong:
replacing a signed message breaks chat reporting, splicing a player's text into a template lets them
inject `<click:run_command:/op ...>` (`o7` B1, B2), and a database call inside the renderer stalls
every message. Clicks have their own traps. Adventure 5 (Paper 26.2+) made `ClickEvent` generic and
`ClickEvent.Action` a non-enum, so code that switches over actions does not link on both lines.
Adventure's `ClickCallback` is held by Paper until it expires, with the plugin's classes, even after
the plugin is disabled (Paper #13236). A callback's id travels through the client, so any client
that learns it can press it.

## Decision

- **`sculk-chat` is one Paper module** (Paper-only by nature; the custom click adapter lives in its
  `adapters` source set per ADR-0028). Formatting happens in `AsyncChatEvent.renderer`, never by
  replacing `message()`, so Paper sends the signed original with Sculk's rendering as its display and
  the message stays reportable. A plugin that wants rewritten text never to reach a client opts into
  `ChatSettings.unsignedWhenRewritten`, which sends that message as per-viewer system messages.
- **A player's text is a value.** It enters the trusted template as a component. A permission unlocks
  an allow-list of style tags (`PlayerTag`); click, hover, insertion, selector, NBT, score, keybind
  and newline tags are never parsed from players. Section signs, control characters and lone
  surrogates are removed before anything sees the text; longer than `maxLength` (at most 4096) is
  blocked.
- **The pipeline is platform-free** (`ChatEngine` over a `ChatPlayer` view), so `FakeChat` in the
  module's `testing` package runs exactly the server's logic. Order: length, sanitising, mute checks,
  the channel's speak rule, filters (lower order first; a throwing filter blocks: fail closed), then
  recipients and mentions. Filters run on Paper's chat thread; everything there reads caches
  (`ChatValueCache`, `prefetch` on join off the tick threads), positions are snapshots taken on the
  player's own thread, and a mention's sound plays on the mentioned player's thread.
- **Mentions** match `@name` case-insensitively among the message's readers the sender can see, so
  vanished players are neither highlighted nor notified. At most `maxPerMessage` per message and
  `perSender` per window; the highlight is rendered only for the mentioned viewer.
- **Deletion goes through the signature** (`Server.deleteMessage(SignedMessage.Signature)`). An
  unsigned message is `UnsupportedCapability`, not silently ignored.
- **Cross-server channels expose a `ChatRelay` hook and `Chat.receive`**, not a `sculk-network`
  dependency: a relay is a few lines over a typed message, and chat stays usable without networking.
- **`TextActions` in `sculk-text`** build only checked clicks (`http`/`https` URLs with a host; no
  line breaks, control characters, `§` or lone surrogates; one token per command argument) through
  the static factories Adventure 4.20 and 5.2 share, and expose them to templates as `<action:name>`
  so configuration places a click code built.
- **`ClickCallbacks` is a neutral contract in `sculk-text`**; one registry (`CallbackRegistry`)
  checks every press against the callback's player, permission (at press time), uses and lifetime,
  and is shared by `PaperClickCallbacks` and `FakeClickCallbacks`, so tests refuse what the server
  refuses. A refused press spends no use. Callbacks are owned by a `ResourceScope`. From 1.21.7 a
  callback is a keyed custom click routed by Sculk's own listener, so nothing stays referenced by
  Paper once it ends; on 1.21.4 it is Adventure's `ClickCallback` with unlimited Paper-side uses and
  the callback's own lifetime (at most 60 minutes), holding Sculk only weakly.

## Consequences

- Chat formats work on every anchor, Folia and Canvas with signatures intact; proved with two real
  clients on Paper 1.21.4, 26.3 and Folia 26.3 (`integration-tests/chat`).
- A filter's rewrite changes what viewers see, not the signed body: a modified client can still read
  the original unless the plugin opts into unsigned delivery. Documented in the guide.
- Deleting a signed message is not yet proved against a client that signs: the test client is
  offline-mode and unsigned. The unsigned refusal is proved.
- On 1.21.4 a callback pressed within the tick it was created is dropped by Paper; a player cannot
  click that fast.
- The Paper `ClickCallbacks` first lived in `sculk-chat`. Amended 2026-12-08: it moved to
  `sculk-paper` (`studio.sculk.paper.ClickCallbacks`), so menus, books and dialogs use callbacks
  without depending on chat; callers changed only the import.
