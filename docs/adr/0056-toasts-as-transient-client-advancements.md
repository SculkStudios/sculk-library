# ADR-0056: Toasts as transient client-side advancements

**Status**: Accepted · **Date**: 2026-12-08 · **Supersedes**: —

## Context

Paper has no toast API. A toast is drawn by the client when an advancement it knows, with `show_toast`
set, becomes complete in an advancements update. There are two ways to get one there:

- **Register an advancement on the server.** `Bukkit.getUnsafe().loadAdvancement` writes the JSON into
  `world/datapacks/bukkit` and reloads every online player's advancements. The advancement then exists in
  the server's tree, in every player's saved progress once awarded, and in the datapack on disk until
  something removes it. Removing it reloads every player again. It touches global state, so on Folia it has
  no safe thread, and a crash between award and removal leaves it behind.
- **Send the advancement to one client only.** Libraries that show toasts (UltimateAdvancementAPI,
  CrazyAdvancementsAPI) send `ClientboundUpdateAdvancementsPacket` themselves: an advancement the client is
  told it has already completed, then its removal. The server never knows of it.

## Decision

- **Toasts are packets, through `sculk-packets-api`.** A sent-only `Toast` packet type (title, icon item,
  frame). The PacketEvents backend sends two advancement updates in one flush, both with `reset = false` and
  `showAdvancements = false`: the first adds `sculk:toast/<random UUID>` with no parent, a hidden display
  with `show_toast`, one criterion and its progress already obtained; the second removes that id. The client
  shows the toast as the first arrives and forgets the advancement on the second; the toast stays on screen
  for its usual time because the client's toast keeps its own copy of the display.
- **Nothing on the server.** No registry entry, no datapack, no player progress, no reload, no thread
  requirement: the send may come from any thread, which is what Folia needs. A random id per toast means two
  toasts never collide and a toast never collides with a real advancement.
- **ProtocolLib refuses it.** No ProtocolLib wrapper covers the advancement structures on every anchor, and
  writing them by field position would guess. `canSend(PacketType.TOAST)` is false there and `PacketToasts`
  returns `UnsupportedCapability`.
- **The API sits in `sculk-presentation`, the implementation in `sculk-presentation-packets`**, like the
  packet sidebars: `Toasts` and `ToastKind` are platform-only, `PacketToasts` needs a backend, `FakeToasts`
  tests without one.

## Consequences

- A toast needs PacketEvents on the server. Without a backend there is no toast, and the result says so.
- The advancements screen never lists a toast, and an advancement-tracking plugin never sees one.
- The integration suite proves on Paper 26.3 and 1.21.4 over PacketEvents that the client receives the
  toast and its removal, the other client receives nothing, and `Bukkit.getAdvancement` and the server's
  advancement tree hold no `sculk` advancement afterwards.
