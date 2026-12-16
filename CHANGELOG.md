# Changelog

All notable changes to Sculk Studio are documented here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added

- Experimental `sculk-licensing` checks paid plugin licences at startup, keeps a lease for offline restarts and
  renews it in the plugin scope. Owners get setup instructions, a shareable support line, per-host connection
  guidance and signed notices. Plugins can supply a fallback key and code-specific help links. Includes
  Doctor diagnostics and testkit fakes (ADR-0065). Startup retries temporary name lookup failures within
  the same 15 seconds, respects each host's retry delay and uses a saved licence after two unsuccessful
  rounds. Concurrent starts share an installation ID without a file lock. A verified licence starts
  the plugin even if saving the receipt has to wait until the next renewal.

## [6.4.0]

Sculk 6.4 is about reliability. The whole library was reviewed for races, lost data and wrong-thread access, and the
release fixes what turned up: in player data across stops and server switches, in payouts, and in games, menus and
scenes, on Folia and Canvas too. It also adds what plugins asked for: items without Minecraft's own lines, a config
editor in your language, holograms with their own values and votes behind a proxy. Nothing stable changed shape. A few
calls now refuse what used to go wrong silently; they are listed under Changed.

### Security

- **Support bundles could hold most of a private key.** Since 6.3.0, `Doctor.supportBundle` masked only the first line
  of a secret that spans several lines, unless it was written as a `|` or `>` block. Sculk saves such values in
  quotes, so the rest of a key could be read in the zip. If you shared a bundle made with 6.3.0 from a plugin with a
  multi-line secret in a file it includes, replace that secret.
- **Support bundles and failure reports miss fewer credentials.** YAML is now masked where a YAML reader finds the
  secret, so a comment, a wrapped map, an anchor or a key such as `play.example.org` no longer ends it early. Values
  in JSON (`"password": "x"`), names such as `DB_PASSWORD` and `accessToken`, `.properties` files, backups such as
  `config.yml.v1.bak`, settings commented out with `#` and files cut at the size limit are masked too. A file that is
  not valid YAML can lose settings around a secret. `sculk-doctor` now depends on snakeyaml-engine (Apache-2.0), which
  `sculk-config` already uses.

### Added

- **Hide only Minecraft's lines.** `hideVanillaLines` keeps an item's name and lore and hides every line Minecraft
  adds: attributes, enchantments, potion effects, trim, bundle contents. `hide-vanilla-lines` does the same in item
  and menu configs. A few items, such as smithing templates, have text Minecraft cannot hide; the guide shows the way
  around. See [Items](https://docs.sculk.studio/guides/items/#hiding-tooltip-parts).
- **A config editor in your language.** `words` rewords every phrase in the editor's lore, such as what each click
  does, and `ConfigAdminMessages` has the titles of its questions. `sections` gives a section, list or map its own
  item, `EntryLooks` also dresses sections, and long comments wrap. See
  [Config admin](https://docs.sculk.studio/guides/config-admin/#restyling-the-menu).
- **Open the editor on one section.** `ConfigAdmin.show(player, file, section = "wheel.rewards")`. See
  [Config admin](https://docs.sculk.studio/guides/config-admin/#opening-on-one-section).
- **Values in scene text.** `text`, `lines` and `page` take `value("owner", name)`, so a hologram over one shop or
  generator shows its own owner and level without a placeholder for each. Text is never parsed as markup, a component
  keeps its colours, and a changed value sends only the text that shows it. See
  [Holograms and displays](https://docs.sculk.studio/guides/scenes/#values-of-one-scene).
- **Votes behind a proxy.** `VoteReceiverSettings.proxies` names the addresses or ranges of a proxy that sends the
  PROXY protocol, version 1 or 2, such as HAProxy or nginx. Limits and rejections then use the address its header
  names; a header from anyone else is never believed. See
  [Votes](https://docs.sculk.studio/guides/votes/#behind-a-proxy).
- **Text whatever its case, and distinct counts.** `name eqIgnoreCase "steve"` and `name isInIgnoreCase names` match
  text ignoring the case of A to Z on all four databases, and `countDistinct` counts the distinct values of a field
  per group.
- **PlaceholderAPI exports.** `unescaped = setOf("title_mini")` hands over single values as MiniMessage and keeps the
  rest escaped, a hole written `{id+}` in a `PlaceholderAlias` may hold `_`, and an export can accept its name and
  aliases whatever their case.
- **MiniPlaceholders exports follow the registry.** A placeholder registered later joins the export.
  `PlaceholderRegistry.onRegister` tells any bridge about it.
- **Findings for server owners.** A Doctor finding says whether it is for the server's owner or for the plugin's
  author.
- **Secret paths with a star.** `Redactor.withSecretPaths(listOf("sites.*.key"))` masks the key of every entry an
  owner adds.
- **Gates that answer in any text.** A command gate can be closed with an Adventure component.
- **Greetings from a reloaded config.** The update notice reads its greeting when it is due, and one that could not be
  sent is tried again on the next join.
- **Checks inside versioned jars.** The release checks can cover `META-INF/versions`.
- **Menus that end without closing, in tests.** `FakeMenu.leaveWithoutClose` covers the ends where a server never runs
  `onClose`.
- **`PlayerDataSettings.savesAtOnce`** sets how many players an autosave, `saveAll` and closing save at the same time.

### Changed

- **Config files refuse what they used to guess.** A key written twice in one section, and a version that is not a
  valid number or is newer than the plugin knows, fail the load with the path and line before anything is migrated or
  written. A save or upgrade also fails when the file was edited since it was read, instead of overwriting the edit.
- **Saving a profile inside a transaction.** `PlayerData.save`, `saveAll`, `edit` and `increment` fail inside an open
  transaction on the same database, where a rollback used to lose the change. Call them after it returns.
- **Changing a profile while the plugin stops.** A change still being computed when player data closes is refused:
  `update` throws and `edit` returns `Closed`. It used to be accepted and lost.
- **A refused write fails its transaction.** A block that ignored a write Sculk refused used to commit the rest; it
  now rolls back. On MySQL and MariaDB, opening a repository inside a transaction fails with `SchemaRefused` when its
  table has to be created or changed, since those engines would commit everything written before it.
- **An unknown payout stays unknown.** `Economy.transfer` fails with `Timeout` or `OperationFailed` when nobody can
  tell whether the deposit arrived; `EconomyFailure` now always means the provider refused. `PendingGrants.redeem`
  does not queue such a grant again and returns `GrantNotRequeued` with its row.
- **One server per network name.** Over Valkey, a node closes with a clear failure when another server has taken its
  name. Answers to an idempotency key are kept for ten minutes after the request ended or until 10,000 later keys were
  answered, and a new key is refused while 10,000 requests are still running.
- **Commands.** Among optional arguments at the end of a chain, a word fills the first one that reads it, on every
  platform alike. A word and an argument of one name at one position, and an argument called `flags` beside real
  flags, are refused when the command is built.
- **Uploads wait for the checks.** The Gradle plugin's upload tasks run `check`, the Doctor and the probe on the
  finished jar first. Dry runs still need no token, and a `file` you set yourself is yours to check.
- **Dialogs and Bedrock forms.** An `amount` input whose initial value cannot be written exactly in 64 characters is
  refused when it is declared. Text a player types loses `§`, control characters and, on one line, line breaks.
- **A `name` you set always shows.** Minecraft names heads, potions and written books from what they hold, which hid
  `name`. On those, and on a stack from `ItemSpec.from` that was renamed, it is now written as the custom name too. A
  later rename in an anvil still replaces it.
- **Very large block edits are refused.** `Worlds.edit` returns `InvalidInput` for edits that touch more than 262,144
  chunks, each edit counted on its own, instead of using up the server's memory. Split larger ones.
- **Cron steps in a day field.** When the day of month or of week starts with `*`, both must match, as in other crons.
  `0 9 */2 * *` used to run every day and now runs on odd days, and `0 9 */2 * mon` only on Mondays that are odd days.
  Check schedules that use a step there.
- **Nothing new starts in a closing scope.** Once a scope or one above it begins to close, coroutines, children and
  event handlers are refused and no event reaches its handlers, so nothing changes what the last saves write. A close
  waits at most 35 seconds.
- **Stricter leak checks in tests.** `FakeRuntime.assertClean()` also reports game tasks that closing used to run. A
  test that fails now really leaks one.
- **Event nodes end with their scope.** Observers on a session's or round's node stop when it closes.
- **The in-game config editor** moves a list entry past the next one it shows, and refuses a copy, rename or move that
  would carry a hidden setting into view.
- **Game handlers.** `listen` handlers of a game run as its other handlers do and are skipped once their state was
  left. A cancellation a handler throws is reported as a failure, and the game goes on.
- **Stricter build checks.** The Doctor names every original class missing under a kept package, wildcards included,
  and Velocity metadata refuses an optional `pluginDependency("sculk")`; declare it required.
- **Old text columns are reported.** On MySQL and MariaDB a text column still held as `VARCHAR`, as tables made before
  Sculk 6 have, is `SchemaDrift` when nothing indexes it; longer values used to fail later with "Data too long". A
  plugin that refuses to start on drift refuses such a table until the column is changed.
- **Nothing launches from a menu while the plugin stops.** `launch` in a menu handler then throws
  `IllegalStateException`; hand suspending work to `sculk.scope.onClose { }` instead.
- **Plugin jars without test fakes.** The Gradle plugin leaves Sculk's test fakes out of the shaded jar unless the
  plugin uses one. With Maven, run `mvn sculk:relocations` again and paste the result.
- **PacketEvents 2.15.1.** Sculk is tested with it; it fixes packets lost when ViaVersion is installed. 2.15.0 is
  still accepted.
- **Recompile if you build or copy these yourself.** The constructors of the experimental `MenuItemConfig`,
  `ConfigAdminMenuConfig`, `ConfigAdminMessages`, `TextNode` and `VoteReceiverSettings`, and `copy` on the data
  classes among them, gained parameters. Named arguments need no source change. An exhaustive `when` over
  `VoteRejection.Reason` needs the new `BAD_PROXY_HEADER`.
- **The config editor protects what it leaves out.** A setting your `editable` filter keeps out, or one read from the
  environment, keeps its value and its text in the file whatever an operator does, also when the file is reloaded in
  between. Deleting an entry that holds one is refused, and no text names it or quotes its value: while a filter hides
  something, messages of your `validate` rules are replaced by `words.problemElsewhere`.
- **Files that hold only an empty list or map.** The config editor opens them in the chest menu instead of refusing
  them.
- **Paths of nested keys.** `InvalidConfig.path` quotes a key that contains a dot, as `ConfigField.path` does.
- **`FakePlaceholderApi` refuses what the server refuses.** An export namespace holds only lower-case letters, digits
  and `-`; another one now throws in tests too.

### Fixed

- **Databases.** A SQLite transaction that had already committed could run a second time, and one that ended in an
  `Error` could commit half its work. A transaction's timeout now includes the wait for a connection. On MySQL and
  MariaDB, `upsert` no longer overwrites another row that holds the same unique value: it fails with
  `ConstraintViolated`. MariaDB's snapshot conflict (error 1020) is retried like every other conflict. The
  documentation says which isolation MariaDB 11.6.2 and later needs for a row that many transactions change at once.
- **Player data between servers.** A slow message no longer lets another server take the profile of a player who is
  still online. Players are no longer disconnected when their profile arrives just as they join, a refused second
  login no longer leaves the first session without data, and `saveAll` names the profiles another server took over.
  That also holds when a full server turns the second login away.
- **Last saves of player data.** What an observer of `PlayerQuitEvent` changes is saved with the quit, also for players
  who were online before the data opened. A profile changed during its quit save is saved and handed over at once. One
  profile whose store or counter throws no longer stops the others' saves or keeps their leases, and the autosave no
  longer ends when the last profile leaves memory as it starts.
- **Closing player data.** Closing on the thread that just asked for a save no longer keeps the last save from running,
  a round of saves still under way can no longer overwrite what the next owner saved, whoever waits for a load that
  closing stopped gets `Closed` instead of waiting for ever, and its lease is released at once.
- **Payouts and leaderboards.** Only a deposit the provider refused is refunded, an economy that throws gives a failed
  result, and a leaderboard never ranks a player below their own new score. A cancelled purchase is refunded in
  `Async`, and a refund that fails is logged with the amount owed, also when the buyer is cancelled while it runs.
- **Locks, networks and logins.** A Valkey lock is never counted as held past the time Valkey keeps it: `withLock`
  fails when the lease ran out first, even if its block finished. Messages sent while another server held the name are
  dropped. Data loaded for a player who leaves during login is always released. A plugin that is shutting down no
  longer lets players past its gates, and a cookie read that times out says so instead of reporting no cookie.
- **Menus.** Dying with a menu open returns the items in it, a title follows its placeholders, a menu that fails to
  reopen keeps the player's items, and a change made while a menu was opening is drawn. Open menus end before the
  plugin's stores close, so `onLeave` with `SHUT_DOWN` can still change player data.
- **Config editor.** A question that cannot start or a window that closes while one is open no longer leaves the
  editor stuck, and entries moved, filtered or renamed at the same time stay the right ones. An item dropped on a
  section no longer changes a setting the `editable` filter keeps out: it is refused, and a new entry then starts from
  its defaults.
- **Config files.** Environment placeholders, quoting and the note beside the version survive a save, a failed reload
  of several files puts back those already written, and reading a setting no longer waits for a save in progress. A
  migration that turns a number into text keeps it text, and an edit that would also change another alias is refused.
- **Resource packs.** A new offer for a pack replaces one still waiting, each pack's join timeout counts from its own
  offer, and a late step can no longer release the player's next login.
- **Scoreboards and names.** A sidebar that gave way to another plugin's comes back, lines that reappear show current
  values, replacing HUD rules removes the old rules' layouts, and per-viewer names keep their animations.
- **Names, sidebars and scene texts that reach everyone.** Text whose packet could not be sent is sent again, a player
  who reconnects never sees text made for their last connection, and one player whose text fails to render no longer
  keeps it from the others. Names and below-name lines give way to the server's own also while someone joins, and a
  slow scene text never replaces a newer one.
- **Menus that change size.** A menu whose size changed for a moment keeps its buttons, and its items are up to date.
- **Chat.** A message that could not be checked for a mute is blocked, the link filter reads addresses as a browser
  does, and a slow load from an earlier login no longer overwrites a new one.
- **Items and recipes.** Names show on heads, potions and books, lore without a colour is gray instead of purple, item
  plugins' load events reach each listener once, and recipes closed from another thread are removed safely on Folia.
  Recipes and potion mixes survive `/minecraft:reload`, and `ItemSpec.value` shows a component with its own style
  instead of its debug text.
- **Commands.** Suggestions of arguments typed at the same place no longer cancel each other, a choice inside a flag
  waits for `start()`, and leaving out an optional argument still asks for its permission.
- **Guides and examples.** The finished plugin of "Your first plugin" and the lobby example start again, and asking
  for `commands()` too late says what to do. The purchase and vote examples no longer lose an item when the inventory
  is full.
- **Games and arenas.** A player joining while a game changes on another thread can no longer freeze the server,
  leaving right after joining no longer costs an inventory, the arena clean-up never deletes a copy in use, and a
  venue is given back exactly once. A `transition` asked for in an `after`, `every` or `timer` handler waits until it
  returns, and the place a player is sent back to is kept until they arrive.
- **Games that change each other.** Two games whose handlers change one another, or a pool closed from a handler, can
  no longer freeze the server: a change to a busy game is made right after the handler. `join`, `spectate` and
  `chooseTeam` need an answer at once, so they fail with `OperationFailed` then; ask again a tick later or use a pool.
  A pool gives an arena back only after everyone was released, and a game that fails to start releases its players.
- **Players in games.** Nobody can be in two games after rejoining while they are released, `eachPlayer` and
  `sendToSpawns` skip whoever left so a kit never lands in their own inventory, and a player whose way back was not
  finished is still sent back there after another game.
- **Arena copies.** Cleaning up old copies spares your template and another plugin's fresh copy, a copy that fails
  halfway is removed, and a world something else loaded in its place is never unloaded.
- **Copied arenas on Paper 26.1 and later, and on Canvas.** `Arenas.copies` could not create a world there, so its
  games never opened. `WorldSpec.name` is ignored from 26.1 on, where Paper refuses any name but the key's own. A copy
  whose folder cannot be deleted says why it failed.
- **Returning to a game on Canvas.** Canvas refuses a teleport during a join and then every later one of that player,
  which left them outside their game. Games wait for the next tick there, and `teleportTo` and `teleportThen` document
  the limit.
- **Worlds and regions.** A block batch that lost its world fails instead of reporting success, chunk tickets end with
  the world they were taken in, a WorldEdit paste lands where it was asked for, and enter and leave follow only moves
  that really happen. Areas at extreme coordinates are refused instead of slipping past the chunk limit. A region
  changed while a player walks into it still decides about them, a cancelled teleport no longer loses the walk around
  it, and a batch that stops halfway counts every block it wrote.
- **Changing worlds on Folia and Canvas.** Regions, boss bars, HUD rules, chat ranges, world permissions and
  everything drawn with packets follow a player into another world and through a respawn. Entering or leaving a region
  that way is reported as `RESPAWN` or `WORLD_CHANGE`, not as a later `MOVE`.
- **Entities, NPCs and scenes.** Hidden waypoints stay hidden, virtual entities in two worlds never share one id, a
  scene closed during a despawn leaves nothing behind, and an entity found gone is brought back.
- **NPC and scene spawns.** A spawn another plugin cancels leaves nothing behind: an NPC returns `OperationFailed`,
  and a scene tries that part again on its next update. A scene that was placed only in part fills in the rest and
  shows it to the right players, and one under load skips outdated moves and animation frames instead of falling
  behind.
- **Placed scenes follow their world.** They appear when a world loads late and come back after it is unloaded and
  loaded again, and a place that is not shown is logged when no `onProblem` is given.
- **Entities after a disable.** One drawing that fails to close no longer stops the rest from being removed, and
  entities still waiting to be removed go before the plugin is off. On Folia one in another region can stay until its
  chunk unloads.
- **Chunk tickets.** When another plugin or the server clears a chunk's tickets, the next hold on it puts them back.
- **Packets, virtual entities and client blocks.** What is sent from another thread no longer reaches a player in
  another world or after they rejoined; it is dropped, also when `send` had succeeded. Client blocks go away when the
  plugin is disabled, an entity is never spawned twice for one chunk, and a handler that a packet runs never runs
  under a lock.
- **Drawn NPCs and names.** NPCs keep their equipment when their chunk is sent again, and names and scene texts for
  one viewer are drawn again after a world change, a respawn or a failed placeholder.
- **Waypoints at a place.** They no longer stay on the locator bar after a rejoin, and one that failed to send is sent
  again.
- **Votes.** v1 votes get the same length and character checks as v2, and the connection limit counts a whole IPv6
  network as one sender.
- **Discord.** Tokens never appear in an error, and a rate limit longer than your `maxRetryWait` also holds back the
  sends after it.
- **Caches.** A put or an invalidation that happens while a stale value refreshes is kept, a cancelled refresh can run
  again, and a failed batch is reported once. With Valkey, a server filling its copy never brings back an entry that
  changed meanwhile or was just invalidated; every server needs this version for the last part.
- **Web.** Health checks run once for everyone asking at the same time, one that hangs reports down instead of piling
  up work, and a response that is never sent still runs its `whenSent`.
- **Profiles.** Every pause of a lookup while Mojang limits requests counts against `maxRateLimitWait`.
- **Tasks, scopes and files.** Work that races a closing scope is stopped or refused, never lost, a step in a cron day
  field such as `*/2` counts, two writers of one file never mix their contents, and large lists are batched without
  walking them again each tick. A cron job whose next run is more than five years away goes on.
- **Last saves.** Closing a plugin from one of its own coroutines or close actions no longer hangs or skips saves, a
  save that gets no thread or times out is logged, and coroutines that never stop do not use up the time of the saves.
  A cancelled save can no longer empty a file that cannot be renamed, such as a single file mounted in Docker. Saves
  in progress keep their resources until they end, and saves the platform can no longer run are reported.
- **A missing class no longer leaves a plugin half started.** An `Error` in `start()` disables the plugin on Paper and
  closes it on Velocity, as any exception does, and one while stopping no longer keeps the rest from closing.
- **Placeholders.** A value invalidated while it loads is loaded again, links between placeholders end with either
  side, a slow resolver never runs on the thread that renders, and closing a placeholder cancels its loads. A list of
  arguments changed after a placeholder was read no longer moves the value to other arguments.
- **Velocity.** A plugin whose `start()` fails shuts down at once and completely, also with a coroutine still running.
  `sculk` works inside `stop()`.
- **Tests with the fakes.** Closing a `FakeRuntime` retires pending work as a server does, and `assertClean` names
  only what really outlived the scope. `FakeMenu` cancels launched work when the player leaves or the plugin stops,
  `FakePrompts` replaces a player's open question, `FakeScene.click` ignores a player the scene is hidden from, and
  `FakeConnections` keeps cookies through a transfer.
- **Doctor and support reports.** Credentials in URLs and pairs are masked whole, also inside nested and one-line
  YAML, and the command check accepts an executable `confirm` child as the confirmation of a destructive command.
- **Paper plugins on 1.21.4 and 1.21.5.** The library loader our Gradle and Maven plugins generate needed a newer
  server, so a plugin that used it did not start there. Build your plugin again with this version.
- **Building plugins.** The generated Paper loader asks repo.sculk.studio for a Sculk release Paper's Central mirror
  does not have yet, so a plugin that uses it starts on release day. Classified libraries load, adapters are bundled
  once, obfuscation keeps service and serialization names, and generated files left over from another flavour are
  removed. The Maven Doctor fails on a missing jar, and two flags with the same short name are refused at compile
  time. Every Sculk jar carries its MIT licence, and a plugin that shades bStats through the Gradle plugin carries
  bStats' notice.
- **PlaceholderAPI.** An export whose arguments were refused asks `unknown` for its text.
- **Values and placeholders of one name.** An item's own `value`, and the values given with a menu title, a form, an
  action bar or a HUD title, win over a registered placeholder of the same name, as a message's do. Before, the
  placeholder replaced them. A Bedrock form button keeps the colours of a component value.
- **Clicks in the config editor.** A click acts on the entry that was drawn, or on nothing when the file changed
  since. Discard waits for a save that is still being written, and a very long comment no longer keeps the editor from
  opening.

### Faster

- **Player data saves side by side.** On a pooled SQL database up to four players are saved at once, so a stop with many
  players online fits in `closeTimeout`.
- **Fewer redraws.** A joining player gets only their own text of the names around them instead of redrawing everyone's
  HUD, scene texts that change together share one task per viewer, and a placeholder that changes rebuilds only the menu
  items that show it.
- **Less work per tick.** Block batches over 1,024 chunks are split off the tick threads, standing in many regions
  costs one comparison per region instead of one per pair, merging packs no longer boxes every byte, and packets look
  up one viewer per click. Drawn NPCs that do not look at players cost nothing between two range checks. A drawn NPC
  sends its head's turn again only when it changed, or after two seconds.
- **Placed scenes.** `PlacedScenes.refresh` reads the file's places once instead of once per scene.

## [6.3.0]

Sculk 6.3 is the release plugins asked for while moving onto 6.2: config files editable in game down to every list
and map entry, menus that know their whole life, commands that wait for `start()`, safer purchases and payouts, and
the tools to ship and support a plugin. Text renders up to 44 times faster. Every new API is experimental
(`@SculkExperimental`); nothing stable changed. The experimental signatures that need a recompile are listed under
Changed.

### Added

- **Edit lists and maps in game.** The chest config editor opens lists and maps as paged screens with breadcrumb
  titles. Server owners can open, add, duplicate, reorder, rename and delete entries (Q twice to delete), and every
  change in a session is saved in one write. A change to an entry that moved since the operator started it is
  refused with a clear message instead of changing the wrong entry, in the chest and the dialog editor alike, and
  a double click on Save writes once. Each setting shows the first sentence of its comment, its
  current value (marked when unsaved), problems in red and one hint per action, and every part can be restyled
  through the new `list`, `entry`, `unset`, `add`, `arrange`, `arranging` and `lines` menu keys. See
  [Config admin](https://docs.sculk.studio/guides/config-admin/).
- **Entry icons and items.** `EntryLooks` gives entries their own icon and summary and fills a value from the item
  a player holds or drops on a field. The editor only reads the item; it never takes or gives one. See
  [Entry icons and items](https://docs.sculk.studio/guides/config-admin/#entry-icons-and-items).
- **Config editor messages and open editors.** Every chat reply of `ConfigAdmin` is a template in
  `ConfigAdminMessages`, to reword or translate. `ConfigAdmin.openSessions(file)` lists who has the editor open, and
  an open editor redraws when its file changes and tells its player why. See
  [Config admin](https://docs.sculk.studio/guides/config-admin/#chat-messages).
- **Config editors reach into lists and maps.** `ConfigFile.fields()` lists the settings inside list and map
  entries, at paths such as `wheel-rewards[2].weight` and `site-rewards."vote.1"[0].chance`, and `collections()`
  describes each list, map and nullable section. `update(edits)` and `check(edits)` take a change set of
  `ConfigEdit`s (`Set`, `Replace`, `Insert`, `Copy`, `Remove`, `Move`, `Rename`, `Clear`, and `unchanged()` to
  refuse a stale index), saved all or nothing: each failure names its full path, the operator's comments and
  environment placeholders stay with their entries, a copied entry keeps its placeholders and secrets as written, and
  editor input is never read as an environment variable.
  `ConfigFile.get`, `holds` and `keysOf` read the value at a path. See
  [Editing lists and maps](https://docs.sculk.studio/guides/config/#editing-lists-and-maps).
- **Secrets typed as plain text.** Mark a property `@SecretValue` and its values, inside lists, maps and sealed
  subtypes too, are never echoed in an error, are hidden from the in-game editor and make the file owner-only.
  `secretPaths()` lists where they are, and `redactedText()` gives the file with each replaced. See
  [Configs](https://docs.sculk.studio/guides/config/#secrets).
- **Several files as one.** `ConfigSet.load { … }` reloads a plugin's files together, applies them only when all
  of them load, watches each one and tells you once per reload which file changed. See
  [Configs](https://docs.sculk.studio/guides/config/#several-files-as-one).
- **Shipped map entries.** A map marked `@MergeDefaults` gains, on load, the entries a new plugin version ships,
  keeping what the operator wrote. See [Configs](https://docs.sculk.studio/guides/config/#shipped-map-entries).
- **More config types and migrations.** `ZoneId`, `LocalTime` and `DayOfWeek` read and write as an operator types
  them, and `Violations.zone` checks a zone kept as text. Migrations reach many values at once with
  `transform("menus.*.item")`, `rewards[*].command` and `transformAll("icon")` at any depth, and `set(path, 54)` is
  typed. `SculkConfig.write(path, values, header)` writes plain values as YAML, atomically, for importers. See
  [Configs](https://docs.sculk.studio/guides/config/#upgrading-files-from-an-older-plugin).
- **Owner-only files on request.** `ConfigOptions.ownerOnly` makes any config file owner-only, and
  `AtomicFiles.replace(path, bytes or text, ownerOnly)` writes any file atomically and returns a `SculkResult`. See
  [Configs](https://docs.sculk.studio/guides/config/).
- **A view's whole life in one place.** Menus take `onTick { }`, `tickEvery { state -> }` (0 stops ticking), a
  title and `layout { }` from the state, and `onLeave { state, player, reason -> }`, which runs exactly once per
  view whether the player closed it, left, a click replaced it or the runtime shut down; a new title or size
  reopens the view without leaving it. A view that never opens, because the player quit, the server refused the
  hop or `show` threw, still ends once. See [Menus](https://docs.sculk.studio/guides/menus/#when-a-view-ends).
- **One purchase per click.** `launchExclusive` in a click handler starts its work only when no other guarded work
  of that key runs for the player, so two fast clicks can never both buy. `Menus.sessions(player)` and
  `MenuSession.spec` list what a player has open. See
  [Menus](https://docs.sculk.studio/guides/menus/#one-purchase-per-click).
- **Menus operators restyle.** `MenuItemConfig` resolves `nexo:` and `itemsadder:` ids through `CustomItems`,
  heads, custom model data and `&` colour codes; a bad item shows a `BrokenItems` marker and is reported once.
  `SlotMenuConfig` places named buttons by slot with an inactive item and a sound. See
  [Menus](https://docs.sculk.studio/guides/menus/#buttons-by-slot).
- **Menus for Bedrock players.** `menus.show(player, menu, state, bedrock = BedrockMode.FORM, prompts = prompts)`
  shows a chest menu as native forms to Bedrock players, and a choice question takes a `body`. See
  [Prompts](https://docs.sculk.studio/guides/prompts/#bedrock-players).
- **Menu and prompt tests without a server.** `FakePlayer` in `sculk-testkit-paper`, `FakeMenu(..., scope = ...)`
  for launched work, and `FakePrompts(bedrock = ...)`. See [Menus](https://docs.sculk.studio/guides/menus/#testing).
- **Commands declared before `start()` is ready.** `CommandSpec.gated(gate)` registers a command behind a
  `CommandGate`: until the plugin calls `gate.open()`, every form answers the gate's template and runs nothing, and
  its suggestions offer nothing. A refused start never opens the gate. It works on Paper, Folia, Canvas, Velocity
  and in `CommandTester`, and `doctor.command().gated(gate)` holds `/sculk doctor` the same way. See
  [Commands that wait for start()](https://docs.sculk.studio/guides/commands/#commands-that-wait-for-start).
- **Any of several permissions.** `PermissionCheck.anyOf(...)` and `group.anyChild()` pass for whoever holds one of
  them, so a command root shows to anyone who may use a branch. See
  [Permissions](https://docs.sculk.studio/guides/permissions/#any-of-several-permissions).
- **An update can return the rows it produced.** `Repository.updateAndGet(where, vararg assignments)` returns every
  matched row as the update left it, in one atomic step, so `updateAndGet(uuid eq player, votes plus 1)` gives
  each of any number of concurrent votes its own count. Driver authors declare the clause with
  `Dialect.updateReturning`. See
  [Read back what an update wrote](https://docs.sculk.studio/guides/databases/#read-back-what-an-update-wrote).
- **Counts, totals and rankings.** `repo.aggregate(Aggregation.of(...).groupBy(...))` groups rows and returns
  counts, sums, minimums and maximums, ordered and paged by them, in one query on every engine and the fake. See
  [Counts, totals and rankings](https://docs.sculk.studio/guides/databases/#counts-totals-and-rankings).
- **Insert once.** `repo.insertIfAbsent(entity)` adds a row only when its key and unique columns are free and says
  whether it did, safely when servers race; `TransactionRetry(onConstraint = true)` retries a transaction that lost
  such a race. See [Add a row only once](https://docs.sculk.studio/guides/databases/#add-a-row-only-once).
- **Tables by name.** `Database.tableExists`, `rowCount` and `renameTables(old to new, ...)`, which renames several
  tables and the indexes Sculk named for them all at once or not at all. See
  [Tables by name](https://docs.sculk.studio/guides/databases/#tables-by-name).
- **Pay later.** `PendingGrants` keeps rewards for players who are offline or on another server; whoever takes a
  grant first delivers it, and a grant is never paid twice. Deliver inside the same transaction and it is paid
  exactly once. See [Pay later](https://docs.sculk.studio/guides/databases/#pay-later).
- **Purchases with your own steps.** `purchase(charge, refund, deliver)` runs your own charge, a delivery that may
  suspend and return a `SculkResult`, and a refund from the receipt, and never both delivers and refunds: a step
  the platform stops part way returns an `UnsettledPurchase` that keeps the receipt and is never refunded. See
  [Purchases with your own steps](https://docs.sculk.studio/guides/integrations/#purchases-with-your-own-steps).
- **Claims, presence and reconnects on Valkey.** `ValkeyClaims.claim(key, ttl, hold)` answers `Won`,
  `HeldBy(holder)` or `Unavailable` and recognises its own write after a lost reply. `NetworkPresence` records
  which server each player is on, finds them with `serverOf` and messages their server with `sendToPlayer`.
  `ValkeyConnection.status` and `onReconnect { }` follow the connections Lettuce drops and restores. See
  [Networking](https://docs.sculk.studio/guides/networking/#claim-once-across-servers).
- **Last writes before a scope closes.** `SculkScope.onClose(timeout) { }` runs a suspending action after the
  scope's cancelled coroutines have finished their `finally` blocks and before any of its resources close, so a
  write-behind cache can be flushed on the way out. Each action has its own timeout (5 seconds by default, 30 at
  most) and a close never stalls a tick. See
  [Plugin lifecycle](https://docs.sculk.studio/concepts/lifecycle/#last-writes-before-resources-close).
- **Schedules that follow a reload.** `repeating(every = { ... })` and `cron({ ... }, { ... })` read their period,
  schedule and zone again at least once a second, so a schedule kept in a `ConfigFile` follows a reload. See
  [Tasks and scheduling](https://docs.sculk.studio/concepts/tasks/#schedules-that-follow-a-reload).
- **Await a lifecycle phase.** `Lifecycle.whenReached(phase) { }` in `sculk-core`, and
  `suspend fun Lifecycle.await(phase)` in `sculk-coroutines`, which is cancelled if the plugin stops before a
  startup phase. See [Lifecycle](https://docs.sculk.studio/concepts/lifecycle/).
- **Past leaderboard periods.** `Leaderboard.top(count, back)` reads last week's or last month's board while it is
  still kept; `LeaderboardPeriod.idOf(at, back)` and `window(id)` give a period's id and time range, and each
  `LeaderboardEntry` carries `reachedAt` when the tie order is time-based. See
  [Leaderboards](https://docs.sculk.studio/guides/leaderboards/).
- **Give without dropping.** `Inventories.tryGive` fills what fits and returns how many did not; nothing is dropped
  on the ground. `CustomItems.probe(ids)` sorts configured item ids into broken, untried and still loading, so a
  plugin can report a bad reward item at startup. See [Items](https://docs.sculk.studio/guides/items/).
- **Weighted tables from config input.** `WeightedTable.of(entries)` and `WeightedTable.of(weights)` return a
  `SculkResult` with the problem's location instead of throwing. See [Loot](https://docs.sculk.studio/guides/loot/).
- **Text helpers.** `Theme.collisions(names)` lists placeholder names that are also styles, and in development mode
  the first render that loses a style to a same-named placeholder logs a warning. `TextActions.link(url)` opens a
  URL on click and never fails: an invalid URL keeps the text and drops only the click. See
  [Text](https://docs.sculk.studio/guides/text/#themes).
- **PlaceholderAPI exports that answer for unknown names and missing players.**
  `export(..., unknown = { "" }, noAudience = { "0" })` keeps a migrating plugin's documented output, and
  `PlaceholderApiBridge.toTags` turns `%papi_x%` templates into tags. See
  [PlaceholderAPI](https://docs.sculk.studio/guides/integrations/#keeping-placeholderapi-names).
- **Log a problem once.** `QuietLog` adds `warnOnce`, `warnEvery` and a debug switch to any `SculkLog`, and `Outage`
  logs a dependency going down and coming back, never each failed attempt in between. A placeholder whose load fails
  logs once per outage, and `audienceSnapshot` lets many placeholders share one load per player. See
  [Results](https://docs.sculk.studio/concepts/results/).
- **Support bundles.** `doctor.supportBundle(files, extras)` writes one zip with the report, what is alive and the
  files you name, with credentials masked by the new `Redactor`. Each Doctor finding carries a `subject` and a
  `kind`, and an optional integration that is not installed is a note rather than a warning. See
  [Doctor](https://docs.sculk.studio/guides/doctor/#support-bundles).
- **Update checks that follow a reload.** `Updates.open` takes its settings as a function, each player hears about
  a version once, and the new `sculk-updates-paper` greets them with `greetOnJoin`. See
  [Update checks](https://docs.sculk.studio/guides/updates/).
- **Release-jar checks.** `sculk { doctor { } }` gains `keptNames`, `renamed`, `onlyPackages` and
  `metadataVersionNot`, `requireMetadataVersion` checks every metadata file, and `probe(className, "test")` runs a
  probe that never ships in the jar. See [Gradle plugin](https://docs.sculk.studio/start/gradle-plugin/#your-own-checks).
- **A docs manifest.** `sculk { docsManifest("…") }` writes `docs-manifest.json`: every config key with its type,
  default and comment, every permission, command form and placeholder, with `since` and `deprecated`. See
  [Docs manifest](https://docs.sculk.studio/guides/docs-manifest/).
- **Moving from NuVotifier.** `NuVotifierInstall.read(folder)` reads NuVotifier's host, port, tokens and keys, and
  `toReceiverSettings` puts them in place of yours; `VotifierKeys.matches` compares a key pair, and each
  `VoteRejection.Reason` carries a `remedy` sentence. Protocol v1 stays off when NuVotifier had disabled it. See
  [Votes](https://docs.sculk.studio/guides/votes/).
- **Bars that time out and queue.** `BossBars.show(template, duration)` closes a shared bar when the time runs out,
  and `ActionBars.queue` shows messages one after another. See [HUD](https://docs.sculk.studio/guides/hud/).
- **Scenes placed in game.** `scenes.placed(file, scope) { … }` keeps operator-placed scenes such as leaderboard
  holograms in a configuration file, with `create`, `move` and `delete` where a player stands, and
  `refreshEvery(ticks)` redraws only scenes whose chunk is loaded, Folia included. See
  [Scenes](https://docs.sculk.studio/guides/scenes/#scenes-placed-in-game).
- **Small helpers.** `SculkClock.asJavaClock(zone)` hands a Sculk clock to `java.time` code,
  `SculkResult.toFuture()` bridges to `CompletableFuture`, and `Profiles.offlineId(name)` gives the id an
  offline-mode server uses.
- **Testing helpers.** `FakeCommandSource.deny(node)` is an explicit `false` that beats a default, a granted parent
  and `*`, and `registered` makes a granted parent reach the children it declares. `FakeExecutor` ticks while a
  closing root scope waits.

### Changed

- **Faster text.** Rendering a themed template is about 44 times faster than in 6.2 (6.8 µs to 154 ns), a scene's
  text redraw about 22 times and a HUD with everything changed about 17 times. Comparing two equal item specs is
  about twice as fast, and running a command is about twice as fast and allocates about 40% less, since the nearest
  "did you mean" word is worked out only for input that cannot be read.
- **Settings inside a null section** are no longer listed by `fields()`, and load error paths quote unusual map
  keys.
- **`setIfAbsent` without a ttl.** `ValkeyKeys.setIfAbsent`'s `ttl` defaults to null, as `set`'s does.
- **The config editor's save reply** always says "Saved N change(s).", and `&` colour codes in menu config items are
  converted by `toSpec()` and `menuFrom`.
- **Experimental signatures that need a recompile.** `LeaderboardEntry` and `StoredScore` gained `reachedAt`;
  `MenuItemConfig`, `ConfigAdmin` and `ConfigAdminMenuConfig` gained constructor parameters and `Finding` gained
  `subject` and `kind`, each with a default, so named calls compile unchanged. The old three-argument `FakeMenu`
  constructor now takes a scope. `ActionBars` and `SharedBossBar` gained members, so a class of your own
  implementing either must add them; tests should use the published fakes. `Repository` gained `updateAndGet`,
  `insertIfAbsent` and `aggregate`, which a repository of your own must add; tests should use `FakeDatabase`.
  `UpdateChecker` gained `lastFailure` with a default, so a checker that delegates to another and declares its own
  `lastFailure` must mark it `override`. `PlaceholderApiBridge.export` gained
  `unknown` and `noAudience`; code compiled against 6.2 still links, through a hidden overload, and an
  implementation of the bridge must add them. The internal `Redaction` is replaced by the public `Redactor`.

### Fixed

- **A purchase whose buyer left still knows whether it was paid.** `Balance.purchase` keeps the withdrawal's answer
  even when the caller's context is gone, so a buyer who left is refunded. The Vault economy keeps a provider's
  answer the same way, so on Folia a legacy `transfer` whose caller quit mid-call still lands its deposit instead
  of taking the money and never paying it in.
- **Lifecycle phases are never missed.** A task registered just as the plugin reached a phase could be skipped;
  `whenReached` checks and registers under one lock, and the doctor's startup run uses it.
- **Config files that hold secrets are owner-only.** `generate` and `save` create a file whose schema holds a
  `Secret`, at any depth, readable and writable by its owner alone on POSIX systems. Existing files keep their
  permissions.
- **`doctor.json` is redacted and written atomically.** The doctor masks tokens, passwords and keys in
  `doctor.json` and in SD109's quoted log line, and a crash never leaves the file half-written.
- **Blank webhook overrides.** A blank `username` or `avatarUrl` in `WebhookOptions` means "no override" instead
  of being sent to Discord and rejected.
- **A `SculkResult` is no longer rendered as text.** `Text.render` refuses one as a placeholder value and says to
  unwrap it, where it printed `Success(…)` in chat.
- **Obfuscating a plugin that shades an integration module.** `sculk { obfuscate { } }` no longer warns about the
  packages an integration's plugin provides, so `sculk-floodgate` and `sculk-prompts-floodgate` need no
  `-dontwarn` rules of your own, and SD005 refuses a jar that carries them.
- **Bedrock forms when Floodgate enables after your plugin.** The prompts surface looks for Floodgate again 30
  seconds after a miss instead of never asking Bedrock players.
- **A replaced or shut-down menu view ends with a reason** for `onLeave`, where `onClose` alone missed it.

## [6.2.1]

### Fixed

- **A lock claim that fails no longer blocks the lock until its lease runs out.** When `SET NX` reached Valkey
  but its reply timed out, failed or was cancelled, `ValkeyLocks` gave up the attempt and left the key holding a
  token nobody kept, so every server waited out the whole lease. The attempt now deletes its own token at once;
  a lock another server holds is never touched.
- **`LocalEventBus` decides Bukkit and Velocity events as the server does.** It read only Sculk's
  `Cancellable`, so a plugin's own Bukkit event that a handler cancelled passed in tests while Paper reported it
  cancelled. `call` and handlers registered without `includeCancelled` now honour Bukkit's
  `org.bukkit.event.Cancellable` too. A Velocity `ResultedEvent` whose result is denied now reads as cancelled as
  well, as it does on the proxy.
- **A misspelt column name is an error on SQLite.** `Database.quote` and every statement Sculk builds put
  SQLite names in double quotes, and SQLite reads a double-quoted name that matches no column as a string. So
  `WHERE ${db.quote("plyer")} = ?` ran without an error and compared two strings, matching every row or none.
  SQLite names are now quoted in backticks, as on MySQL and MariaDB, and a name no column has fails with
  "no such column". Tables 6.2.0 created keep working as they are: nothing is migrated, re-created or
  reported as drift.
- **Doctor's report failure reads as a sentence.** A `doctor.json` that cannot be written is reported as
  "Could not write doctor.json" instead of "Could not Writing doctor.json".
- **Javadoc jars rebuild byte for byte on any machine.** Dokka wrote an identity hash into the class of every code
  span inside a KDoc table, which changes between two JVM runs, so the 6.2.0 rebuild on a second runner image
  produced a different `sculk-data` javadoc jar. The hash is now stripped from every module's pages. Dokka also
  lowercased page names in the machine's locale, so a Turkish locale wrote `table-ındexes.html`; it now always
  runs in English.

## [6.2.0]

Sculk 6.2 adds what plugins kept building for themselves: player data, votes, leaderboards, regions, minigames,
warmups and shared bars, cross-server keys and locks, and safer schemas. Every new module and API is
experimental (`@SculkExperimental`); `sculk { optInExperimental() }` opts a whole plugin in at once. Nothing
stable changed. Start from [Where to start](https://docs.sculk.studio/start/where-to-start/).

### Added

- **Player data.** `sculk-playerdata` keeps one typed profile per player. It loads while the player logs in, and a
  load that fails or times out refuses the login instead of letting them play on a blank profile. While they are
  online, `profiles[player]` is in memory and `update(player) { copy(...) }` changes it safely from any thread.
  Changed profiles are saved on an interval, on quit and at shutdown, one save at a time per player; `load` and
  `edit` work for offline players too. Profiles are stored as JSON in one row per player, mapped to the columns of
  an existing table, or kept in files. `PlayerData.onReady(scope) { playerId, profile -> }` runs join logic once
  the profile is in memory, on the player's own thread. `sculk-playerdata-paper` and `sculk-playerdata-velocity`
  wire it in, and `FakePlayerData` tests it. See [Player data](https://docs.sculk.studio/guides/player-data/).
- **Player data on a network.** `PlayerDataSettings.handoff = PlayerHandoff(...)` lets backends that share a
  database pass a profile from one to the next under a lease. A player switching servers through Velocity or
  BungeeCord joins at once and their profile follows as soon as the old server has saved it, usually well under a
  second later, with nothing installed on the proxy. A save from a server that lost its lease fails with
  `ProfileOwnedElsewhere` instead of overwriting, and a crashed server's leases run out after `lease` (30 s).
  `PlayerCounter` and `PlayerData.increment` add to a `Long` column whether the player is online here, elsewhere
  or nowhere. See [Switching servers](https://docs.sculk.studio/guides/player-data/#switching-servers) and
  [Counters](https://docs.sculk.studio/guides/player-data/#counters).
- **Votes without a Votifier plugin.** `voteReceiver(sculk, settings)` on Paper, Folia, Canvas and Velocity, or
  `VoteReceiver.open(scope, settings)`, runs a Votifier server inside your plugin that speaks protocol v1 (RSA)
  and v2 (NuVotifier's tokens). `VotifierKeys` reads and writes NuVotifier's `rsa/` key files, so existing keys
  and tokens keep working. Every connection is bounded by a timeout, a size limit, a per-address rate limit and a
  connection cap; rejections are reported with their reason, off the accepting thread, and `health()` gives a
  snapshot for diagnostics; `VoteReceiverLimits.backlog` (50) sets the listen backlog. v2 token names match without
  regard to case, so a token under `topg` serves a list that sends `TopG`, and two names that differ only by case
  fail to open with `InvalidInput`. While some lists have tokens of their own, a vote checked against the `default`
  token instead is reported once per service name, never with the token. `FakeVoteReceiver` and `VotifierTester`
  cover tests. See [Votes](https://docs.sculk.studio/guides/votes/).
- **Votes from NuVotifier.** `sculk-votifier-paper` and `sculk-votifier-velocity` give the votes NuVotifier, or a
  fork that keeps its API, receives as the same typed `Vote`s to `listen` and suspending `observe` handlers, so
  handlers don't change between the bridge and the receiver. Queuing, cooldowns and rewards stay with your plugin.
  See [The NuVotifier bridge](https://docs.sculk.studio/guides/votes/#the-nuvotifier-bridge).
- **Store a vote before the list is told it arrived.** `VoteReceiver.acknowledge { vote -> VoteAck.Accept }`
  registers one suspend handler, started in `Async` while the connection waits, whose answer becomes the v2 reply:
  `Accept` answers `ok` and then runs the listeners and observers, `Refuse(reason)` answers NuVotifier's error with
  that reason. A handler still running at `readTimeout` is cancelled and one that throws is reported; both answer
  an error and, like a refusal, are counted in `health()` as `REFUSED`, `HANDLER_TIMEOUT` or `HANDLER_FAILED`. v1
  has no answer, and the NuVotifier bridge has no `acknowledge`, since NuVotifier answers before its event fires.
  `FakeVoteReceiver.send` runs the handler and returns the answer as `VotifierTester.sendV2` reads it. See
  [Storing a vote before the list is answered](https://docs.sculk.studio/guides/votes/#storing-a-vote-before-the-list-is-answered)
  and [Delivery guarantees](https://docs.sculk.studio/guides/votes/#delivery-guarantees).
- **Leaderboards.** `sculk-leaderboards` ranks players, or any key, by score: `top`, `rank`, `around`, `page`,
  `add` and `recordBest`, with daily, weekly and monthly boards in their own time zone. Scores live in memory or in
  one indexed SQL table on SQLite, MySQL, MariaDB or PostgreSQL; `sculk-leaderboards-valkey` keeps them in Valkey
  sorted sets shared by every server. `LeaderboardSettings(ties = ...)` ranks equal scores by key, by who reached
  them first or by who reached them last. `LeaderboardStore.query(...)` ranks straight from a table your plugin
  already keeps, without copying a score, above an optional `scoreAbove` threshold and with an optional `name`
  column that entries carry as `LeaderboardEntry.name`. `LeaderboardPlaceholders` gives `<top_kills_1_name>`-style tags and
  hologram lines; `FakeLeaderboard` is the fake. See [Leaderboards](https://docs.sculk.studio/guides/leaderboards/).
- **Regions.** `sculk-regions` gives a plugin its own areas without WorldGuard: `Cuboid`, `Sphere`, `Cylinder`
  and `Polygon` shapes; named regions with a priority and typed flags in a chunk-bucketed `RegionIndex` safe from
  any thread; YAML load and save. `RegionEntered` and `RegionLeft` fire as players move, teleport, ride, join,
  respawn, change world or quit, on their own thread, and a handler can refuse the move. A selection wand outlines
  its cuboid or polygon in particles only its player sees. `FakeRegions` and `FakeSelections` test it. See
  [Regions and selections](https://docs.sculk.studio/guides/regions/).
- **Minigames.** `sculk-games` runs a game as typed states, each with its own scope, so listeners, timers and
  tasks end when the game leaves the state. It brings visible countdowns with a minimum-player rule, joins and
  spectators with typed refusals, rejoin policies, balanced teams with scores, and pools that run several games
  from a queue. `GameTester` plays a game on a fake clock. `sculk-games-paper` saves and restores players on their
  own thread, shows countdowns on a shared boss bar and titles, keeps team chat in the team and blocks friendly
  fire; arenas use loaded worlds or copies of a template world on Paper and Canvas. See
  [Minigames](https://docs.sculk.studio/guides/games/).
- **Warmups and countdowns.** `Countdowns(sculk)` in `sculk-presentation` gives a suspending
  `warmup(player, 5.seconds)` that moving, taking damage, attacking, quitting or a closed scope cancels, and a
  `countdown(10.seconds) { players }` with titles and a tick sound; each returns how it ended. `FakeCountdowns`
  runs the same timing in tests. See [Warmups and countdowns](https://docs.sculk.studio/guides/countdowns/).
- **Shared boss bars and action bar messages.** `BossBars` shows one bar to everyone, to chosen players or to those
  a test accepts, kept in step as they join, change world and leave, Folia included. `ActionBars` shows a timed
  message with a priority; HUDs, messages, warmups and countdowns share one action bar order per player, so they no
  longer draw over each other. `FakeBossBars` and `FakeActionBars` test both. See
  [Scoreboards and HUD](https://docs.sculk.studio/guides/hud/#a-boss-bar-for-everyone-and-short-action-bar-messages).
- **Durations, countdowns and ordinals in text.** `sculk-text` writes durations as `2h 5m` or `2 hours, 5 minutes`
  (`Duration.humanize()`, `DurationFormat`), clocks as `04:59` (`Duration.toClock()`), relative times as
  `3 minutes ago` (`RelativeTime`), ordinals as `1st` (`Ordinals`, with CLDR rules for translations) and Roman
  numerals (`RomanNumerals`). See [Text](https://docs.sculk.studio/guides/text/#durations-countdowns-and-ordinals).
- **Mixed legacy and MiniMessage text.** `LegacyText.mixedToTemplate` converts `&`, `§` and hex codes outside tags
  and keeps every tag as written; both converters can turn `{name}` and `%name%` into placeholders you list, and
  `<click:open_url:'{url}'>…</click>` becomes `<url>…</url>` for a listed placeholder. See
  [Legacy colour codes](https://docs.sculk.studio/guides/text/#legacy-colour-codes-in-old-configuration).
- **Player profiles.** `sculk-profiles` looks up a name's UUID, a UUID's name and signed skin, and many names at
  once from Mojang, cached, with timeouts and back-off when rate-limited; `sculk-profiles-paper` answers from the
  server's player cache first. `FakeProfiles` is the fake. See [Player profiles](https://docs.sculk.studio/guides/profiles/).
- **Atomic Valkey keys and cross-server locks.** `ValkeyKeys` runs `find`, `set`, `setIfAbsent`, `delete`,
  `expire`, `increment` and compare-and-delete or compare-and-expire under a plugin prefix, so a vote or reward is
  claimed once however many servers receive it. `ValkeyLocks` hands out leased locks a watchdog renews and only the
  holder's token can release; `withLock { }` cancels its block if the lease is lost. Single node, not Redlock.
  `FakeValkey` models expiry on a test clock. See
  [Claim once across servers](https://docs.sculk.studio/guides/networking/#claim-once-across-servers).
- **Indexes.** `database.repository<Vote, Long>("votes") { unique("player", "site"); index("votedAt") }` creates
  each index the table lacks on every engine and never drops one. A write that repeats a unique index's values
  fails with `ConstraintViolated`, on `FakeDatabase` too. An index wider than MySQL's 3072 bytes is refused, and so
  is a unique index over values the table already repeats, before anything runs. An index the table already has
  over the same columns, order and uniqueness counts as present under any name, so one made by hand or by an older
  plugin is not built twice. On MySQL and MariaDB an indexed text column is first narrowed to `VARCHAR(255)` when
  every value fits. `RepositoryOptions(indexes = tableIndexes { … })` declares them beside other options. See
  [Indexes and unique columns](https://docs.sculk.studio/guides/databases/#indexes-and-unique-columns).
- **Schema plans and inspection.** `database.inspect(table)` returns a table's columns, key and indexes, and
  `database.plan<T, K>(table, options)` lists what a repository would run without running it, with guessed renames
  in `possibleRenames` apart from `drift`, so a plugin can refuse real drift and still accept a new column.
  `RepositoryOptions` chooses `SchemaMode.EVOLVE` (the default) or `SchemaMode.STRICT`, which refuses to change a
  table that differs from the entity, and `ColumnNaming.SNAKE_CASE` maps properties onto an existing snake_case
  table. See [Tables you did not create](https://docs.sculk.studio/guides/databases/#tables-you-did-not-create).
- **Conditional updates.** `caseWhen(condition, then, otherwise)` in `sculk-data` sets a property one way or another
  in the engine, as `CASE WHEN`, so a daily counter rolls over in one statement with no read first, however many
  servers write at once. It runs the same on every engine and on `FakeDatabase`; see
  [Counters and conditional updates](https://docs.sculk.studio/guides/databases/#counters-and-conditional-updates).
- **Backfills for added columns.** `RepositoryOptions(backfills = ...)` gives the rows already in a table their own
  value in a column schema evolution adds, built from fields, conditions and `caseWhen` with `Backfill.of`, or from
  trusted SQL with `Backfill.sql`. `AddedColumns.NULLABLE`, or `Backfill.leaveNull` for one column, leaves them null
  for the plugin's own migration. On MySQL and MariaDB a server stopped part-way backfills the remaining rows on its
  next start rather than keeping the default; see
  [Values for rows already there](https://docs.sculk.studio/guides/databases/#values-for-rows-already-there).
- **Engine and identifier quoting.** `Database.engine` says which engine runs a database's SQL, and
  `Database.quote(name)` quotes a table or column name as that engine does, refusing anything but a plain
  identifier. `FakeDatabase(engine = ...)` reports the engine you give it; see
  [Raw SQL](https://docs.sculk.studio/guides/databases/#raw-sql).
- **Config migrations that reshape old files.** `migration { transform("sites") { old -> new } }` replaces a value
  with one worked out from it, keeping comments and placeholders. `assumeVersion` says which version a file without
  `config-version` is at, so a plugin can upgrade files from before it used Sculk. See
  [Upgrading files from an older plugin](https://docs.sculk.studio/guides/config/#upgrading-files-from-an-older-plugin).
- **The config editor in a chest menu.** `ConfigAdmin` takes an ordered `surfaces` list, `ConfigAdminSurface.MENU`
  and `DIALOG`, as `Prompts` does. The chest menu pages every setting and opens nested sections, shows each value
  with its comment, bounds and a click hint, toggles, cycles choices both ways, steps numbers (shift for ten steps,
  Q to type one) within their range, and asks for text through `Prompts` or an anvil. Every change is checked when
  it is made and written at once by Save, with the dialog's permission check and reload listeners; Discard drops
  them. Server owners restyle it from config with `ConfigAdminMenuConfig`, and `onSaved` reports who changed what.
  `ConfigFile.check(changes)` runs the checks `update` would without writing, and `MenuItemConfig.toSpec()` makes
  one `ItemSpec` from an item an operator wrote. See [In-game config editor](https://docs.sculk.studio/guides/config-admin/).
- **Read a config file as plain values.** `SculkConfig.read(path)` returns a file's sections, lists and values as
  plain Kotlin values in file order, with `${}` placeholders as written, and never writes, so an importer can
  inspect another plugin's file before deciding how to upgrade it. See
  [Configs](https://docs.sculk.studio/guides/config/#reading-a-file-before-you-upgrade-it).
- **Links and hovers from values.** A `TextAction` or `TextHover` passed as a value to `render`, `mm`, `send` or a
  translation wraps the text between its tags, as in `"Vote <link>here</link>"`, so a URL from configuration
  reaches a click without entering the template; only http and https URLs are accepted. See
  [Text](https://docs.sculk.studio/guides/text/#links-and-hovers-from-values).
- **Self-documenting database settings and TLS.** Every `DatabaseConfig` and `PoolConfig` key is generated with a
  comment, and the new `tls` key (`default`, `disabled`, `preferred`, `required`, `verify-ca`, `verify-full`) sets
  MySQL's and MariaDB's `sslMode` and PostgreSQL's `sslmode`; `default` leaves each driver as it was. See
  [Databases](https://docs.sculk.studio/guides/databases/#encrypted-connections).
- **Reloading off the tick thread.** `ConfigFile.reloadOffThread()` reads and validates the file in the async
  context, then runs the listeners where it was called. See [Reload command](https://docs.sculk.studio/guides/config/#reload-command).
- **Durations for tasks.** `repeating(every = …)`, `delayed(after = …)`, `Debouncer` and `Throttler` take a
  `kotlin.time.Duration` beside their tick counts, rounded up to whole ticks; `Duration.toTicks()` gives the same
  conversion. See [Tasks and scheduling](https://docs.sculk.studio/concepts/tasks/#spans-as-durations).
- **Folia-safe loops.** `scope.repeating(entity, …)` runs on the entity's thread and ends when it is removed, and
  `sculk.everyPlayer(every = 1.seconds) { player -> }` runs on each online player's thread, spread over the period.
  See [Loops on entities and players](https://docs.sculk.studio/concepts/tasks/#loops-on-entities-and-players).
- **Bounded blocking calls.** `withBlockingCall(operation, timeout) { }` runs a call that ignores cancellation on
  its own thread, returns `SculkFailure.Timeout` on time and reports the call if it finishes later. See
  [A blocking call that cannot be bounded](https://docs.sculk.studio/concepts/execution/#a-blocking-call-that-cannot-be-bounded).
- **Console commands with a result.** `sculk.dispatch("give Steve diamond 1")` runs a line as the console on the
  global thread and returns a `SculkResult`. See
  [Running a console command](https://docs.sculk.studio/guides/commands/#running-a-console-command).
- **Offline players in commands.** `offlinePlayer("player", lookup)` takes the name of anyone who has joined:
  online players and the user cache first, then a `PlayerLookup` over your own data, never Mojang. See
  [Offline players](https://docs.sculk.studio/guides/commands/#offline-players).
- **Calling your own events.** `events.call(event)` fires a plugin's own event to every handler on the server, on
  the right thread, and says whether it went ahead. See
  [Calling your own Bukkit event](https://docs.sculk.studio/guides/events/#calling-your-own-bukkit-event).
- **Fireworks.** `FireworkSpec`, in code or from a config line, and `effects.launch` / `effects.burst` fly or
  detonate a firework on the right region thread. It never damages anything, is never saved with its chunk and
  goes when its scope closes. See [Fireworks](https://docs.sculk.studio/guides/effects/#fireworks).
- **Offline placeholders and kept PlaceholderAPI names.** `audience(..., offline = true)` placeholders answer
  PlaceholderAPI requests for players who are not online, and `PlaceholderApiBridge.export` takes
  `PlaceholderAlias` patterns such as `top_{period}_{rank}_{field}`, so old names like
  `%daisyvotes_top_monthly_1_name%` keep working. See [PlaceholderAPI](https://docs.sculk.studio/guides/integrations/#placeholderapi).
- **Purchases that refund.** `Balance` (`studio.sculk.economy`, in `sculk-coroutines`) is anything players spend:
  Vault money through `economy.toBalance()`, or a plugin's own points, tokens or currency in the amount type its
  ledger keeps. `balance.purchase(player, price) { … }` (`sculk-paper`), or `purchase(account, holder, price)` from
  code that holds no `Player`, withdraws the price, delivers on the buyer's thread, and gives the price back when
  the buyer is gone, the delivery throws or the purchase is cancelled first, returning an `UndeliveredPurchase`
  that says whether the refund went through. `FakeBalance` in `sculk-testkit` stands in for tests. See
  [Economy](https://docs.sculk.studio/guides/integrations/#economy-vaultunlocked-and-vault) and
  [Purchases with your own currency](https://docs.sculk.studio/guides/integrations/#purchases-with-your-own-currency).
- **Weighted tables with published odds.** `WeightedTable` (`studio.sculk.random`, in `sculk-core`) draws one of
  several items by weight for prize wheels, crates and gacha; `odds()` are exactly the chances `pick()` uses. It
  also picks without replacement, and `pickWithPity` with a `PityRule` guarantees one of some items within a number
  of picks while your plugin keeps the count. See
  [One of several, with published odds](https://docs.sculk.studio/guides/loot/#one-of-several-with-published-odds).
- **LuckPerms writes.** `LuckPermsBridge` changes a user, online or offline, with no `lp` console command:
  `setPermission`, `unsetPermission`, `addGroup` and `removeGroup`, each with an optional context and, for additions,
  an expiry. They save through LuckPerms's own storage without blocking a tick, tell other servers through its
  messaging service, and return a `SculkResult`; `FakeLuckPerms` applies writes to its users so tests can check
  them. See [Changing permissions and groups](https://docs.sculk.studio/guides/integrations/#changing-permissions-and-groups).
- **Floodgate username prefix.** `BedrockPlayers.usernamePrefix` reads Floodgate's prefix from its API, so plugins no
  longer parse its `config.yml`; `isBedrockName` and `stripPrefix` match a name against it. See
  [Floodgate](https://docs.sculk.studio/guides/integrations/#floodgate).
- **Update checks for paid plugins.** `UpdateSource.Json` reads the version and download page from a JSON
  document you publish, and `UpdateSource.PlainText` from a file that is just the version. See
  [A store without an API](https://docs.sculk.studio/guides/updates/#a-store-without-an-api).
- **Your plugin's checks in the Doctor.** `doctor.register(listOf(check)) { myFacts() }` adds your own checks with
  namespaced ids to the same report, `/sculk doctor` and `doctor.json`. See
  [Your plugin's own checks](https://docs.sculk.studio/guides/doctor/#your-plugins-own-checks).
- **Quiet start refusal.** `refuseStart(reason, hint)` ends `start()` with one log line and no stack trace, and so
  does a failed `getOrThrow()`; `PaperRuntime.failStart(failure)` does the same for `Sculk.attach`. See
  [When start() fails](https://docs.sculk.studio/concepts/lifecycle/#when-start-fails).
- **Scope-owned registrations and `openAsync` for Java.** Commands take `register(spec, scope)`, `Scenes.spawn`
  takes an owning scope, and `Npcs.spawn(spec, at)` takes the spec first. `Network`, `WebServer`, `DiscordBot`,
  `ValkeyConnection`, `ValkeyCaches` and `EmbeddedPackHost` open from a plain `JavaPlugin` with `openAsync`,
  returning `CompletableFuture<SculkResult<T>>`. `TabListEntries.name` and `ViewerText.send` take trusted
  templates with unparsed values.
- **Obfuscate paid plugins.** `sculk { obfuscate { … } }` renames only your plugin's own classes, under every
  packaging, with built-in keep rules for the main class, the metadata, listeners, enums, kotlinx-serialization
  and classes loaded by name. ProGuard is resolved in your build and run as a separate program, so its GPL-2.0
  licence never reaches your jar; keep the mapping file for every release. See
  [Obfuscate a paid plugin](https://docs.sculk.studio/start/gradle-plugin/#obfuscate-a-paid-plugin).
- **Your own build-time checks and a jar probe.** `sculk { doctor { check("ns:id") { jar -> … } } }` runs over the
  final jar, with helpers for forbidden packages and strings, required strings, relocation, the class-file version
  and the metadata version. `probe("com.example.MyProbe")` loads the built jar in an isolated JVM and fails the
  build with a deobfuscated stack trace. See [Your own checks](https://docs.sculk.studio/start/gradle-plugin/#your-own-checks).
- **Opt in once.** `sculk { optInExperimental() }` opts every Kotlin compilation in to `@SculkExperimental`. See
  [The Gradle plugin](https://docs.sculk.studio/start/gradle-plugin/#use-experimental-api-without-optin).
- **Minimised shaded jars.** `sculk { minimize() }` leaves out shaded classes a `SHADE` plugin never reaches, and
  keeps Kotlin, kotlinx, service providers, generated serializers and every Sculk integration adapter the plugin
  can load; `minimize("group:name")` keeps more. See [Minimise the jar](https://docs.sculk.studio/start/gradle-plugin/#minimise-the-jar).
- **Docs.** [Where to start](https://docs.sculk.studio/start/where-to-start/) lists every module by what it does
  and leads the usual search terms (boss bar, hologram, scoreboard, warmup, minigame, votes, player data) to their
  guides; the [cheat sheet](https://docs.sculk.studio/reference/cheat-sheet/) covers every 6.2 feature;
  `examples/lobby` combines player data, a leaderboard, a warmup, a shared boss bar, a region and vote rewards in
  one tested plugin; and `COMPATIBILITY.md` lists each 6.2 module's platform limits.

### Changed

- **One cuboid.** `sculk-worldedit` takes its selections, copies and fills as `studio.sculk.region.Cuboid`;
  `studio.sculk.worldedit.Cuboid` is a deprecated alias, so source compiles unchanged, but code compiled against
  the experimental 6.1 class must be recompiled.
- **Schemas are planned before they change.** A repository plans every change first and applies it in one
  transaction on PostgreSQL and SQLite. A required column added to a table with rows is refused before anything
  runs, and the table is left unchanged.
- **Rename guesses apart from drift.** `SchemaDrift` has a `kind`: `DIFFERENCE` for a difference the table
  certainly has, `POSSIBLE_RENAME` for a column added beside one the entity no longer has; see
  [Renamed properties](https://docs.sculk.studio/guides/databases/#renamed-properties).
- **Experimental 6.1 signatures that need a recompile.** `DatabaseConfig` takes `tls` before `pool`, so a
  positional call must name `pool`; `PlaceholderApiBridge.export` gained `aliases`, `DatabaseFailure.SchemaDrift`
  gained `kind` and `FakeDatabase` gained `engine`, each with a default, so their callers compile unchanged. Code
  compiled against 6.1 must be recompiled, and an implementation of `PlaceholderApiBridge` must add the
  parameter. `LuckPermsBridge` gained its writes and `BedrockPlayers` its username-prefix members, so a class of
  your own implementing either must add them; tests should use `FakeLuckPerms` and `FakeBedrockPlayers`.
  `sculk-data` now depends on `sculk-config`.
- **The config editor's fallback.** On servers without dialogs, `ConfigAdmin` built with the existing constructors
  now shows the chest editor. It stages changes behind Save and Discard where it used to save every click, and edits
  text in an anvil where it used to send the operator to the file.
- **Prompts in chests first.** The [Prompts](https://docs.sculk.studio/guides/prompts/#chest-menus-first) guide shows
  how to ask yes or no and choice questions in chest menus before dialogs.
- **A better first plugin.** The tutorial opts in with `optInExperimental()`, uses world keys instead of Bukkit
  lookups, logs when the sidebar is unavailable, notes Folia's limits and adds a reload command.
- **Execution contexts stated.** Prompts, player views, rays, explosions, dialogs, menus, boss bar progress, scene
  anchors, damage and custom item reads say which thread they run on.
- **Smaller jars.** Plugin jars and the `sculk-velocity-runtime` jar leave out the Android shrinker rules and the
  coroutines debug agent's `DebugProbesKt.bin`, which no server reads.
- **Build hygiene.** Dokka 2.3.1 clears the Gradle 10 deprecation it caused; the remaining one comes from
  kotlinx-benchmark and goes with its next release.

### Fixed

- **Text written from code reads back as text.** `save` and `update` wrote empty text, and
  text such as `null`, so that the file failed its next load with "expected text, found null". Such text is now
  quoted wherever YAML would read it as something else, as generation already did (including `yes`, `no`, `on`
  and `off`), and a list written again keeps each item's comments by position.
- **Backups and rewrites keep a file's permissions.** A `.v<N>.bak` backup, and the file itself each time Sculk
  rewrites it, now keep the original's POSIX permissions, so a file holding tokens or keys is never left readable
  by other users.
- **Increments on rows older than their column.** A column added by schema evolution was nullable with no default,
  so rows already in the table held null and `plus` or `minus` on them stayed null: every increment was lost. An
  added column now gives those rows the property's default, or a value of their own from a backfill, and `plus` and
  `minus` count a null as zero. A column is `NOT NULL` only together with a `DEFAULT`, so an older plugin version or
  another server mid-update can still insert without it, under MySQL's strict mode too; text defaults use MySQL's
  expression form. Rows an earlier version left null are filled when the repository opens, and
  `SchemaPlan.filledColumns` says how each column is filled; see
  [Migration](https://docs.sculk.studio/guides/databases/#migration).
- **Entity work no longer depends on thread timing.** If a `withEntity` block removes its own entity and then calls
  `delayTicks`, `withGlobal`, `withRegion`, `withAsync` or `withEntity` again, it now always ends there with
  `EntityResult.Gone`. Before, it sometimes kept running against the removed entity and returned `Ran`, depending on
  which thread finished first; on Paper's main thread it always did. A block that removes its entity and returns
  straight away still returns `Ran`. See [Execution](https://docs.sculk.studio/concepts/execution/).
- **Duplicate logins.** When a player logged in again while their old connection was still open, closing the old
  connection released what the new login had preloaded. Preloads are now released per login attempt on Paper and
  Velocity.
- **Result-set metadata from a lent connection.** `ResultSet.metaData` and the other JDBC objects of a lent
  connection no longer throw `ClassCastException`.
- **Config files.** A config file Sculk did not write is backed up before its first rewrite; a migration's
  `rename` or `remove` drops the parent sections it empties; moving a file's first key keeps its header comment
  at the top. See [Backups and layout](https://docs.sculk.studio/guides/config/#backups-and-layout).
- **Licences in shaded jars.** Shaded libraries whose `META-INF/LICENSE` or `NOTICE` texts differ all keep their
  text, merged once each, where only the first library's used to survive.
- **The Maven plugin's javadoc jar rebuilds byte for byte.** Dokka ordered the inheritors of the internal
  `AbstractSculkMojo`, and the page it linked each member inherited from Maven's `AbstractMojo` to, by how the
  file system listed the sources, so a rebuild on another runner image differed. The pages no longer list
  inherited members or the internal base class.

## [6.1.0]

### Added

- **Plain text.** `Component.toPlainText()` in `sculk-text` gives a component's words without styles, so plugins
  and tests no longer import Adventure's plain-text serializer.
- **Placeholders in quick messages.** `Audience.send(template, resolver, vararg values)` and
  `String.mm(resolver, vararg values)` take any `TagResolver`, such as a `PlaceholderRegistry`'s, beside the
  `Pair` values; a value of the call wins over the resolver's tag of the same name and stays unparsed.
- **A shared Sculk for Velocity.** `sculk-velocity-runtime` is a Velocity plugin, id `sculk`, that carries
  Sculk, Kotlin and kotlinx once per proxy (ADR-0063); download its `plugin` jar from Maven Central or
  repo.sculk.studio. The Gradle plugin's experimental `packaging = Packaging.VELOCITY_RUNTIME` builds a Velocity
  plugin against it: the jar leaves out what the runtime carries, depends on `sculk` and installs it in
  `runVelocity`. Build-time check SD009 fails a jar that would carry a second copy. Shading and relocating stays
  the default; see [Velocity](https://docs.sculk.studio/start/velocity/#share-one-sculk-per-proxy).
- **Annotated commands and listeners.** `sculk-codegen-annotations` (`@Command`, `@Executes`, `@Subcommand`,
  `@Permission`, `@Cooldown`, argument annotations, `@Listen`, `@Observe`) and the KSP processor
  `sculk-codegen-ksp` write the same `command(...)` and `events.listen(...)` calls the DSL takes, with no
  reflection; a declaration the DSL would refuse fails the build on its line (ADR-0064). Turn it on with
  `sculk { codegen() }` beside `id("com.google.devtools.ksp")` 2.3.15; Gradle only, experimental. See
  [Annotated commands and listeners](https://docs.sculk.studio/guides/codegen/).

### Changed

- **Settings naming.** The guides and examples load a plugin's file into `Settings` and hold it as `settings`,
  never `config`, which in a `JavaPlugin` is Bukkit's `getConfig()`; [Configs](https://docs.sculk.studio/guides/config/)
  records the convention.
- **Server anchors.** Tested on Paper 1.21.11 build 133, 26.3 build 277 and 26.4 build 67 (alpha), Folia 26.3
  build 31, Canvas 26.3 build 1063 and Velocity 4.4.0, the first stable Velocity release that proxies 26.4
  clients. Velocity plugins still compile against `velocity-api` 4.3.1, so they keep loading on Velocity 4.3.

### Fixed

- **Doctor test fakes.** `FakeFactSource.healthyPaper()` and `healthyVelocity()` take their server from the
  bundled tested anchors, so they stay healthy, as documented, when the anchors move.

## [6.0.0]

Sculk 6 is a ground-up rewrite of Sculk 5 with new coordinates, packages and APIs; nothing of 5.x is kept as
a compatibility layer (ADR-0017). [`MIGRATION_5_TO_6.md`](MIGRATION_5_TO_6.md) maps modules, symbols and
behaviour changes, and the Gradle plugin's `sculkMigrate` rewrites imports and coordinates.

### Install

Every artifact is `studio.sculk:<module>:6.0.0` on Maven Central, mirrored at `https://repo.sculk.studio`, and
signed by the key `6F128C3A9B1013A0D311202DD1CB3D94A75B9306` (Sculk Studios Releases). The Gradle plugins
`studio.sculk` and `studio.sculk.init` are on Central, not on the Gradle Plugin Portal:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

Maven needs no repository entry. The 5.x JitPack coordinates do not apply. See
[installation](https://docs.sculk.studio/start/installation/).

### Added

- **Platforms.** One jar runs on Paper 1.21.4, 1.21.11, 26.1.2, 26.2 and 26.3, and on Paper 26.4 build 50, its
  first release build, still on Paper's alpha channel; on Folia and Canvas, and a Velocity 4.3 module covers proxies. Artifacts are JVM 21 bytecode; features report
  whether the running server supports them instead of version checks.
- **Execution ownership.** Work states what it touches (an entity, a location, the world, nothing) and runs on
  the thread that owns it, the main thread on Paper and the owning region on Folia and Canvas (`THREADING.md`).
- **Modules.** Commands on the platforms' Brigadier, text and translations on Adventure, configuration,
  menus, HUDs and scoreboards, placeholders, items, recipes, registries, loot and advancements, dialogs and
  prompts, scenes, NPCs, effects, world tools, entities, chat, packets over PacketEvents 2.15.0 or newer or ProtocolLib,
  resource packs, SQL data with SQLite, MySQL, MariaDB and PostgreSQL, caches, a cross-server network, an
  embedded web server, Discord, connection-level APIs, a runtime Doctor and plugin integrations. `MODULES.md`
  lists every module.
- **Build tooling.** `sculk-bom`, the version catalog `sculk-catalog` and the aggregate `sculk-paper-all`;
  the Gradle plugin `studio.sculk` (metadata, library loading or shading, run tasks, resource packs, the
  compatibility report, bStats, translations, migration and the build Doctor); the project generator
  `studio.sculk.init`; and `sculk-maven-plugin`.
- **Testing.** Every interface a plugin calls ships a published fake; `sculk-testkit` and
  `sculk-testkit-paper` hold the shared ones.
- **Supply chain.** Signed artifacts, a CycloneDX SBOM per module and for the release, dependency
  verification and a licence allow-list.

## [5.2.0] — "Bridged, wired" — 2026-08-13

### Changed

- **`greedy(name)` is now `greedy(name, optional = false)`.** Source-compatible, but the old
  single-argument method is gone from the bytecode, so a consumer compiled against 5.1.0 and run
  against this needs a recompile. 5.1.0 never reached jitpack, so in practice nothing is affected —
  recorded because the API dump changed shape, not because anyone is expected to be caught by it.

### Added

- **`greedy(name, optional)`** — the trailing-string argument was the only one of the fourteen that
  could not be optional, which made the ordinary chat-command shape (`/sc` toggles, `/sc hello` sends)
  impossible to express as one node.
- **`LuckPermsIntegration.groups(uuid)` and `hasPermission(uuid, node)`** — suspending reads that load
  the user when they are not cached, so the answer is correct for someone who is offline. `groups`
  returns what LuckPerms itself would say the player has, with inheritance, contexts, temporary grants
  and negations already applied; reading `InheritanceNode`s off a user and taking their names looks
  equivalent and ignores all four. Both suspend rather than blocking, because LuckPerms may be backed
  by a remote database and a `.get()` from a join listener stalls the server tick for as long as it
  takes to answer. Method handles are now resolved from the declaring interfaces rather than from the
  implementation object, whose class is not public — invoking a method resolved that way throws
  `IllegalAccessException` on some JVMs.

## [5.1.0] — "Bridged" — 2026-08-12

### Added

- **`DiscordRole` and role reads on `GuildService`** — `role(guild, id)` and `roles(guild)`, plus
  `DiscordActor.highestColoredRole(guildRoles)`. `DiscordActor.roles` carried ids and nothing else, so
  a bridge that wanted to tint a relayed line the way Discord tints the sender's name could not: the
  colour, name and position were all discarded in translation. `roles(guild)` returns the whole list
  highest-first so a sync over thousands of members fetches once rather than per role per member.
- **`GuildService.members(guild, users)`** — bulk member lookup, batched to Discord's hundred-per-request
  limit. The single-member call in a loop is one round trip per member, which over a linked-account
  table is thousands of requests and slow enough that a reconcile can still be running when the next
  one is due.
- **`BotConfig.cacheAllMembers`** — opt into holding every member in memory for the sync-heavy case.
  Off by default; ignored with a log line when `Intent.GuildMembers` was not requested, because
  without that intent Discord never sends the members to cache.
- **`DiscordGateway.closeAwaiting(timeout)`** — closes and waits for what was already sent to leave.
  `close()` returns as soon as it has asked the backend to stop, which drops precisely the shutdown
  announcement posted immediately before it.
- **The rest of Components V2** — `Section` (up to three lines of text with one accessory), `Thumbnail`,
  `MediaGallery`, `Container.spoiler`, `SelectOption.emoji`, and `EntitySelect` over Discord's own
  users, roles and channels. A section with a thumbnail is the layout a chat bridge actually wants —
  a relayed line with the speaker's face beside it — and an embed could only fake it with the
  author-icon slot, which is one per embed and cannot repeat down a message.
- **`DiscordGateway.onMessageEdit`, `onMessageDelete` and `onMemberChange`** — a bridge that relays the
  original and ignores the edit shows Minecraft a version of the conversation that exists nowhere, and
  the edit is usually the correction. `onMemberChange` covers joins, departures and role changes, so a
  role sync reacts instead of re-reading every linked member on a timer. A bulk purge is fanned out to
  one deletion each, so the single-message path is the only one a consumer has to write.
- **`DiscordGateway.sendTyping`** — the standard affordance while a slow command runs.
- **`DiscordCommandSpec.signature()` and `signatureOf(commands)`** — a stable fingerprint of everything
  Discord is actually told, so a bot can skip the destructive, heavily rate-limited registration PUT
  when nothing changed. It excludes the executor: changing what a command does changes nothing Discord
  stores, and hashing the lambda would make every restart look like a change.
- **`OptionValue.asMentionable` and `asAttachment`, and a `mentionable(...)` option** — `attachment(...)`
  previously declared an option whose value could not be read at all.
- **Six more `DiscordPermission` entries** — ManageChannels, ViewAuditLog, MentionEveryone,
  ManageNicknames, ManageRoles, ManageWebhooks.
- **Inbound message fidelity** — `DiscordChatMessage` gained `displayContent` (mentions resolved to
  names; the raw form put a bare `<@493…>` in front of players) and `reply`, and `DiscordActor` gained
  `username`, `nickname` and `avatarUrl` kept apart from the display `name`. Collapsing the handle and
  the display name into one field lost the only half that is stable across guilds and renames.
- **`sculk-discord` and `sculk-discord-jda`** — a backend-neutral Discord API. Messages are a
  component tree as data, slash commands are a spec mirroring the Brigadier side, and Discord's
  timing rules are types: `replyModal` exists only before acknowledgement, and deferring hands back a
  different type whose replies go to the follow-up hook. Everything suspends; there is no action to
  build and forget to queue.
- **`Mentions`** — an allow-list, `None` by default and opt-in per message. The Discord equivalent of
  the `Placeholder.unparsed` boundary, replacing the practice of editing a message body to defuse a
  ping, which misses `<@&roleId>` and corrupts the text a moderator reads as evidence.
- **`ComponentId`** — namespaced component state with Discord's 100-character budget enforced at
  build time. Over-budget fails rather than truncating: a shortened UUID still parses and then matches
  no record.
- **`awaitComponent`** — wait for a click on a message, optionally from one user, with a timeout. The
  discord.js collector JDA has no equivalent for.
- **`DiscordWebhook`** — the zero-gateway path, on serialized payloads rather than a hand-built JSON
  string.
- **`FakeDiscordGateway`** — a published test fixture that refuses what a real gateway refuses.

`sculk-discord` imports no Bukkit and no JDA, enforced by a build check that scans compiled classes.
The same API writes a standalone bot and a plugin-owned one.

- **`SculkPlugin.banner` and `bannerArt()`** — the start-up banner can now be turned off, or given a
  plugin's own art. `onEnable` is final and printed Sculk's mark unconditionally, which put the
  framework's branding in the console of anyone paying for a plugin built on it, and made a plugin
  with a banner of its own print two.

- **`ItemDescriptor` is `@Serializable`.** It is the config-shaped item type, `items/config-items`
  documents putting one in a settings class, and `sculk-config` decodes through the
  compiler-generated descriptor — so the one thing the type exists for did not compile. A plugin
  embedding one had to hand-write a `KSerializer` for a framework type, or mirror the class.
  `sculk-items` cannot depend on `sculk-config` to prove the two agree, so the round-trip is
  asserted against kaml configured exactly as `SculkConfig` configures it.

- **Custom items from Nexo, Oraxen and ItemsAdder.** Anywhere a material key is read — `item(String)`,
  `SculkMessages.item(String)`, `ItemDescriptor.material` — a value of `nexo:ruby_sword`,
  `oraxen:ruby_sword` or `itemsadder:mypack:ruby` now resolves to that plugin's item, and the rest of
  the descriptor (name, lore, amount, enchantments, persistent data) is written on top of the stack it
  hands back. `ItemBuilder` gained an optional `base: ItemStack` for that: a custom item's model and
  components *are* the item and cannot be re-expressed as a `Material`. `SculkIntegrations.customItems()`
  is the start-up presence check; `CustomItems` itself is reachable statically, because a config value
  resolves through a top-level DSL function with no plugin in scope.

  **Reached by reflection, and that is a licence decision rather than a style one.** Nexo and ItemsAdder
  ship with no licence file at all — all rights reserved by default — and Oraxen carries a custom
  proprietary one. None of them is on the compile classpath, none is bundled, and no repository was
  added. The class is loaded from the plugin's own class loader rather than through `Class.forName`,
  since Paper only lets one plugin see another's when the dependency is declared and a framework cannot
  declare a `softdepend` on behalf of the plugin embedding it. Only the reflected `Method` handles are
  cached: all three APIs return a freshly built stack, so caching one would only reintroduce the
  question of when to invalidate it, and all three register items late, asynchronously, and reload them
  on command.

  Nothing that resolved before changes meaning. `Material.matchMaterial` strips a literal `minecraft:`
  and then deletes non-word characters, so `nexo:ruby_sword` was already `NEXORUBY_SWORD` and already
  null — there is no key to take away from anything. A test pins that. Failure is now three different
  sentences, logged once per key: an unknown material, a plugin that is not installed, and a plugin that
  has no such item are three things a server owner fixes three different ways, and a GUI slot resolving
  a config item with `getOrNull()` used to show none of them.

  `SculkSeries.material` is deliberately *not* the hook. `SculkRegistry.resolve` memoises misses
  forever, so a start-up lookup against a plugin that registers its items later would cache a permanent
  negative — and it returns `Material`, which cannot represent a custom item at all.

### Fixed

- **A thread, an announcement channel or a forum post is a valid target.** Sends resolved only a plain
  `TextChannel`, so every other kind of message channel reported "not visible to the bot" — sending an
  operator to check permissions on a channel whose id was perfectly correct.
- **`channelExists` says which of three things is wrong.** It answered a bare `false` for "not
  connected", "no such channel" and "the bot cannot post there" alike, which are fixed in three
  different places by three different people. It now distinguishes them, and never reports a
  disconnected gateway as a missing channel.
- **An autocomplete supplier that throws is logged.** It produced an empty list, which in the Discord
  client is indistinguishable from "nothing matches what you typed".
- **`awaitComponent` no longer leaks an entry per message id.** Removing the collector and dropping the
  empty list were two steps that could interleave with a concurrent registration; they are now one
  operation under the same lock.
- **Relayed messages keep their order, and a blip no longer drops one.** Sends were bare rest actions:
  two messages dispatched a millisecond apart raced through the rate-limit buckets, which for a chat
  bridge means an exchange that reads backwards. Sends are now serialised per channel — different
  channels stay independent, so a slow console relay cannot hold up chat — and a transient failure
  (an `IOException`, a 5xx, a rate limit) is retried once. Anything unrecognised is not retried, so a
  permissions mistake costs one dropped message rather than a burst of requests.
- **A send during a reconnect says the gateway is down.** `send` never consulted `state.usable`, and
  the dead client was cleared inside the delayed retry coroutine rather than when the disconnect was
  noticed — so for the length of the backoff a send was dispatched into a dead JDA and failed with
  whatever it threw.
- **Two disconnects a millisecond apart no longer start two reconnect loops.** The check on the retry
  job was an unguarded check-then-set reachable from a JDA event thread, a coroutine and the connect
  path at once.
- **The member cache actually caches.** `MemberCachePolicy.DEFAULT` is `VOICE.or(OWNER)`, and the
  voice-state cache flag it depends on was disabled two lines later — so the setting looked like it
  cached members and held approximately the guild owner. Now explicitly all-or-nothing, driven by
  `BotConfig.cacheAllMembers`, with the chunking filter set to match.
- **A rate-limited webhook is retried at the time Discord asked for.** A 429 carries `Retry-After`,
  and treating it as an ordinary rejection discarded the one piece of information that would have let
  the message through — during exactly the burst that caused the limit. Retried once, not in a loop.
- **The webhook fallback stops dropping content in silence.** A row of link buttons and any row at the
  top level vanished from the rendered payload with no diagnostic; link buttons now survive as
  markdown links. The unused `flags` field, which documented Components V2 support that was never
  implemented, has been removed rather than left implying it.
- **`DiscordCommandSpec.ephemeral` does something.** It was written by the builder and read by nothing:
  the router's auto-defer hardcoded `ephemeral = true`, so a command declared public still went out
  ephemeral whenever its handler was slow enough for the watchdog to acknowledge first.
- **A nested container fails where it is built.** `Container(children = listOf(Container(...)))`
  constructed happily and threw during rendering at send time, so the failure named an HTTP call
  instead of the line responsible — and only for messages that were actually sent.
- **Items build on every 1.21.x server, not just the newest.** `api-version: '1.21'` loads a plugin on
  the whole 1.21 line, but Paper only gained the data-component API partway through it and then
  reshaped two components again: `UNBREAKABLE` is `Valued` on 1.21.4 and `NonValued` from 1.21.5, and
  `TOOLTIP_DISPLAY` does not exist below 1.21.5. A JVM field reference carries its type descriptor, so
  the 1.21.11-compiled `UNBREAKABLE` reference did not resolve on 1.21.4 — `NoSuchFieldError`, thrown
  the first time it ran. `ItemDescriptor.toItemStack` reached it unconditionally by calling
  `unbreakable(false)` for the default, so on 1.21.4 *every* item built from config threw, and a
  plugin's rewards silently stopped being handed out. `ItemBuilder` now writes components where they
  exist and the equivalent `ItemMeta` calls where they do not; each component that changed shape is
  probed by reflection and isolated, so an old server loses one property rather than the item. The
  probes assert against the compiled API in `ItemCompatTest` — a typo in one would otherwise route
  every server down the legacy path and nothing would notice. No public signature changed.
- **A GUI slot that supplies its own stack now takes the name and lore written beside it.**
  `GuiItemBuilder.build` returned `explicitStack?.clone()` untouched, so `stack(head); name = "..."`
  silently dropped the name — and supplying a stack is the *only* way to build a player skull
  carrying a profile, or a config-backed `ItemDescriptor`. The slots that most need a name were
  exactly the ones that could not have one: every player head in every DaisyStaff staff menu reached
  a moderator as a bare "Player Head", from a block of code that reads as though it sets both.
  Nothing threw and nothing logged; it was visible only by opening the menu. Written through
  `setData(CUSTOM_NAME/LORE)` rather than `editMeta`, matching `ItemBuilder` — mixing the two APIs on
  one stack is how a name set here reads back as null from the component the rest of the library asks
  for.
- **GUI item names and lore now render through the plugin's theme.** A `Gui` is defined by `gui { }`
  long before anything knows which `SculkMessages` will open it, and items were built there and then
  — against a default renderer carrying `SculkTheme.EMPTY`. So a semantic tag in an item name reached
  the player as the literal text `<danger>`, while the GUI *title*, which `Gui.buildInventory` renders
  with the real renderer, came out themed. `GuiItem` now carries a render function instead of a
  finished `ItemStack`, and the registry's renderer is applied when the menu opens — including for
  `stack { }`, `dynamicContent`, and `refresh`. No public signature changed; every affected member is
  `@SculkInternal`.
- **Boss bars are hidden when the HUD closes.** `HudService.close()` cleared its map without hiding
  anything, so on plugin disable or `/reload` every bar stayed on every viewer's screen with nothing
  left that knew how to remove it — surviving the plugin that created it until the player reconnected.
  `forget(player)` had the same gap.

### Changed

- **`ItemBuilder`'s constructor gained a third parameter, `base: ItemStack? = null`.** Source-compatible
  for Kotlin, which resolves the default; a Java caller holding `new ItemBuilder(material, messages)`
  has to be recompiled, as the two-argument constructor no longer exists in the bytecode.
- **The startup banner names a packet backend only when one loaded**, instead of reporting `none`.
  Accurate, but most plugins use no packet features, so their owners read `none` on an otherwise
  healthy startup and ask what is broken. A plugin that depends on a backend can say so in
  `bannerFacts()`, where it knows whether the absence matters.

- **A generated config no longer stops parsing on the second boot.** A `${VAR:-}` default rendered as
  a plain scalar, and environment substitution runs over the text before it is parsed — so an unset
  variable left `password:` with nothing after it, which is a null. `storage.yml` ships that default,
  so every consumer of `sculk-data` wrote a working file on the first boot and failed to read it on
  every one after. Values containing a placeholder are now quoted when written.
- **`@Comment("a\nb")` no longer corrupts the file it documents.** Only the first line was prefixed
  with `#`, leaving the rest as bare lines that do not parse. The `\n` form has been documented since
  4.x without ever working.
- **Schema migration reports a probable rename instead of silently emptying the table.** 5.0 derives
  column names from the property verbatim where 4.5 converted them to `snake_case`. Migration is
  additive, so on a 4.5 table the new column was added beside the populated old one and every row
  read back as its Kotlin defaults, with nothing thrown and nothing logged. When new columns appear
  beside columns the entity does not model, both sets are now named in a warning.
- **Banner facts past the last line of art are no longer dropped.** `show()` iterated the art and
  read facts by index, so a plugin adding two facts of its own silently lost the framework's own
  "Started in" row.
- **Table setup no longer fails on every genuine MySQL server.** `SchemaMigrator` emitted `CREATE
  INDEX IF NOT EXISTS`, which is a MariaDB extension that SQLite and Postgres also have and **no
  MySQL release does**. One `SqlDialect.MYSQL` covers MySQL and MariaDB alike, because the MariaDB
  driver talks to both, so nothing could branch on it. The migrator now asks the database which
  indexes exist and creates only the missing ones, which needs no dialect branch at all.

### Testing

- **CI runs the data layer against real MySQL, MariaDB and PostgreSQL servers.** The `CREATE INDEX
  IF NOT EXISTS` failure above reached customers because the suite's idea of MySQL was H2's MySQL
  mode, which accepts the syntax — the embedded database is not the production database, and a green
  suite meant nothing about the engine anyone actually runs. A `Real Databases` job now starts
  `mysql:8` (never MariaDB in that slot: MariaDB accepts the broken statement and would have passed
  before the fix), `mariadb:11` and `postgres:16` as service containers and fills the URL variables
  the integration tests are gated on. Each engine runs the second-boot path where every failure in
  this layer has been: a schema that already exists, an index that is already there, a column the
  entity has gained since, and an upsert issued by an entity that predates it. The job also fails if
  any of the three suites reports itself skipped, because a gate that silently disables its own tests
  is the same hole one level up.

### Documentation

- The config, data, packets, integrations, architecture and recipe pages taught APIs that no longer
  exist — `@param:Min`, `@PrimaryKey`, `limit()`, `data.cached(delegate =)`, `commands.registerAll`,
  `packetsResult`, and a `SculkPlugin({ gui(); data() })` constructor that takes no arguments. A
  migration onto 5.0 had to be told to distrust the docs and read the `.api` dumps instead. The
  `storage.yml` sample is now the file the generator actually writes.

## [5.0.0] — "Rebuilt" — 2026-07-31

A full rebuild. 5.0 is not a migration from 4.5; it is the same ideas rewritten with the benefit of
having used them. Every module was touched, six were merged or removed, and two were added.

### Security

- **Placeholder values can no longer inject MiniMessage.** `SculkMessenger` and `SculkText` both
  substituted values into templates with `text.replace("<key>", value)` *before* parsing, in two
  separate modules. Anything that could influence a value reaching a message — a player name, an
  anvil-typed item name, a database string — could inject `<red>`, a fake staff prefix, or a
  `<click:run_command:…>` that fires as whoever *reads* the message. `SculkMessages` is now the
  only place a String becomes a Component, and every value enters through `Placeholder.unparsed`.
- **A packet handler that throws no longer kicks the player.** PacketEvents treats an exception
  escaping a listener as a malformed packet and disconnects the client; all four handler call sites
  were unguarded. `PacketGuard` wraps every one, catches `Throwable`, leaves the packet alone, and
  rate-limits logging to one trace per five seconds.
- **Config rewrites can no longer destroy data.** A rewrite now only ever *adds*: keys the data
  class does not model, and comments a server owner wrote, are preserved byte for byte.

### Added

- **`sculk-hud`** — sidebar, action bar, tab list and boss bars, all driven by one task rather than
  one per element per player. Flicker-free sidebar, action-bar priority arbitration with expiry,
  per-viewer placeholders.
- **`ServiceRegistry`** — type-keyed, explicitly not DI, reverse-order shutdown.
- **Theme system** — messages written against meaning (`<danger>`) rather than colour, expanded
  before parse so a style can be a scoped gradient. Plus `MinecraftFont`, which measures real glyph
  widths so centred text is actually centred.
- **Nametags** — multi-line displays ridden as a passenger so the client interpolates them.
- **`VirtualEntityService`** — backend-neutral spawn/update/teleport/mount/despawn for display
  entities.
- **PostgreSQL** as a first-class storage backend, alongside SQLite and MySQL/MariaDB. The Redis
  cache works against Valkey through the same client and URI.
- **`ClientBlockService.setAll`** — multi-block changes packed by chunk section.
- **Test fixtures** — `FakeScheduler` and `FakeVirtualEntityService` ship as published
  `testFixtures` so consumers test against the same fakes Sculk does.
- **Committed `.api` dumps** with `apiCheck` in CI.

### Changed

- **Kotlin-only.** Every Java-parity overload, `@JvmStatic`/`@JvmOverloads`/`@JvmName` facade and
  `CompletableFuture` bridge is gone, along with `examples/java-basic-plugin`. The one survivor is
  `CompletableFuture.await()`, for Paper APIs that hand Kotlin callers futures.
- **`sculk-config`** rebuilt on kotlinx-serialization + kaml. No `kotlin-reflect`. The defaults are
  the shipped file; validation walks the parsed tree so a violation reports `mysql.port` rather than
  `port`; comments are matched by path so nested keys keep theirs.
- **`sculk-data`** rebuilt. `RowCodec` replaces the reflective mapper. Identifiers are quoted, so an
  entity with a column called `order` or `key` works. `REPLACE INTO` is gone — it was a delete and
  insert that wiped columns outside the statement. Query gains OR, IN, multi-column ordering and
  OFFSET; `@Index` ends full scans; `topBy` sorts in SQL. Every failure is logged before it is
  returned.
- **`sculk-commands`** split into `CommandSpec` (data, no Brigadier, no Bukkit) and one adapter.
  Fixes dispatch: a node declaring both `player {}` and `console {}` previously never reached the
  console branch. Suggestions come from a lambda, so they do not go stale after a config reload.
  Generated permission-filtered `/help`.
- **`sculk-gui`** — the global `GuiRegistry` object becomes a platform-owned `MenuRegistry` keyed by
  inventory identity. The listener is registered unconditionally; previously a plugin that skipped
  `gui()` got an uncancelled, fully lootable inventory. Clicks cancel before dispatch.
- **`PaperScheduler`** is one code path instead of branching on Folia in twelve methods. Non-positive
  delays and periods are normalised; the entity scheduler's retired callback runs the task instead
  of dropping it silently.
- **Subsystems are lazy**, not opt-in flags on a builder. Shutdown never opens something that was
  never used.
- **Items** move to `ITEM_MODEL` and `TOOLTIP_DISPLAY`; `ItemFlag` is gone. `item(String)` returns a
  `SculkResult` rather than null, matching `ItemBuilder` instead of contradicting it.
- **`giveOrDrop` reports what was actually delivered.** `given` previously carried the whole input,
  so a delivery into a full inventory returned the same stack in both `given` and `dropped` and
  anything logging or charging for a reward counted items lying on the floor. The two lists are now
  disjoint, a partly-accepted stack appears in each at its own amount, and `fullyDelivered` answers
  the common case.
- **`enchant(key)` no longer throws on an unknown key.** A material key returns a failure and a
  model key is dropped; an enchantment key killed the whole item build — three answers to one typo
  in a config file. It now costs the enchantment, logs the key, and builds the item.
- **Examples** cut from 13 to 6.

### Removed

- `sculk-content` — 76 lines of pure delegation to an already-public API.
- `sculk-adventure` — merged into `sculk-text`.
- `sculk-effects` and `sculk-holograms` — merged into `sculk-visual`.
- `sculk-events` — folded into `sculk-platform`; it cannot work without a `Plugin`.
- `sculk-tasks` — folded into `sculk-common` as `studio.sculk.task`.
- `SculkRuntime` — a stable-marked interface with no implementations and no call sites.
- `SculkTaskGroup` — `SculkHandle.all()` is the same thing, done correctly.
- `SculkTextStyle` — a mutable global two plugins on one server could not share.
- The four migration guides for versions nobody outside the repo ran, and `REVIEW.md`, a snapshot
  whose accuracy decayed and which nothing regenerated.
