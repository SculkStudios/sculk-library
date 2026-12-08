# R5: Making Sculk the best library for AI-assisted development

Research date 2026-12-08, against `dev` at 08e5ed98. Read-only audit plus a build plan. Nothing here is
built yet. Sources are listed at the end; claims marked "unverified" came from memory or a page that did
not confirm them, and need a check before they become code.

## 1. Summary

An assistant writes good Sculk code only if three things hold: it can fetch the exact docs for the Sculk
version in the project, it is told on every turn that its training data is wrong about Sculk, and the
library itself corrects it when it still gets something wrong. The best-evidenced result in this area is
Vercel's eval: a compressed docs index in `AGENTS.md` pointing at version-matched docs passed 100%, against
53% with no docs and 53% for a skill that the agent did not invoke (79% when explicitly told to). Passive
context beats on-demand tools.

Sculk today has a good human docs site and good typed failures, and almost none of the agent surface:
no `llms.txt`, no per-page Markdown, a "Copy page" button that copies raw MDX with JSX in it, no agent
files in generated projects, no Context7 or DeepWiki configuration, no cheat sheet, no common-mistakes
page, no machine-readable API index, and snippets that are not compiled.

Ranked plan (details in section 5):

1. Docs build emits `/llms.txt`, `/llms-full.txt`, sectioned `llms-*.txt` and a `.md` for every page from one
   MDX-to-Markdown transform; fix the Copy page button to use it. Small, mechanical, highest reach.
2. Generator writes `AGENTS.md` (managed block), `CLAUDE.md` and a Cursor rule into new plugins, plus a
   `sculkAgentDocs` Gradle task that unpacks version-matched docs into the project. Highest measured effect.
3. Cheat sheet, "Use Sculk, not Bukkit" translation table and "Common mistakes" page, as hand-written
   source pages that feed the AGENTS.md block and `llms-small.txt`.
4. Compiled snippets and a cookbook of complete runnable recipes (already a 6.0 blocker; this makes it
   pay twice).
5. Error-message pass: a fix hint on every failure a user can hit, and per-error pages.
6. Machine-readable API index (symbols, signatures, stability, platform, since) generated at release.
7. Context7 and DeepWiki registration (blocked on repo visibility, see 3.4), with the website route as the
   workaround.
8. MCP server (search docs, get symbol, snippet) and a Claude Code skill/plugin, only after 1 to 6 exist.

## 2. What the best do

| Practice | Who | Evidence |
| --- | --- | --- |
| `llms.txt` index as H1, blockquote, H2 sections of `[title](url.md): description` links | Stripe, Bun, Next.js, Mintlify sites | llmstxt.org spec; Bun's file is two H2s ("Docs", "Optional") with nearly every link ending `.md`; Mintlify takes descriptions from frontmatter, truncated at 300 characters |
| Split by size tier | Svelte: `llms-full.txt` (everything), `llms-medium.txt` (examples trimmed), `llms-small.txt` (smallest), plus per-package `/docs/<pkg>/llms.txt` | svelte.dev/llms.txt. All generated from the same source as the site |
| Split by product | Cloudflare: root `llms.txt` lists per-product `llms.txt` files and a "Docs for agents" page | developers.cloudflare.com/llms.txt |
| Agent instructions inside `llms.txt` | Stripe opens with "Start here" text: use skills, never trust remembered version numbers, run `npm view stripe version` | docs.stripe.com/llms.txt (97 KB; the large index is the cost of one flat file) |
| `.md` for every page, plus `Accept: text/markdown` | Next.js (`/docs/.../page.md`, header negotiation, per-error pages under `/docs/messages`); Mintlify (`Link` header advertising `llms.txt`, `rel="alternate"; type="text/markdown"` in HTML) | Next.js AI agents guide; Mintlify llms.txt docs |
| Index overflow rule | Mintlify splits an index over 100,000 characters into `/_llms/`; marks `llms-full.txt` over 100 KB as possibly truncated | Mintlify docs |
| Audience filters in generated files | Mintlify `for="agents"` / `for="humans"` content blocks | Mintlify docs |
| Version-matched docs shipped in the package | Next.js 16.2+ ships `node_modules/next/dist/docs/` with its own `llms.txt` | Next.js AI agents guide |
| Managed `AGENTS.md` block | Next.js: `create-next-app` and `next dev` write a block between `BEGIN:nextjs-agent-rules` / `END` markers saying "This is NOT the Next.js you know ... read the guide in node_modules/next/dist/docs/ before writing any code"; updates only inside the markers | Next.js AI agents guide |
| Passive context over skills | Vercel eval: 53% baseline, 53% skill (never invoked in 56% of cases), 79% skill with explicit instructions, 100% AGENTS.md index; index compressed 40 KB to 8 KB with no loss | Vercel blog |
| Skills for workflows, not lookups | Next.js ships `next-dev-loop`, cache-components adoption and similar via `npx skills add vercel/next.js --skill ...`; Stripe ships "Agent skills" and `stripe agent setup` | Next.js guide; Stripe llms.txt |
| Errors that carry the fix | Next.js prints labelled fixes with a "Learn more" link to a per-error page written for agents; the overlay has a "Copy prompt" button | Next.js guide |
| MCP over the running tool | Next.js MCP at `/_next/mcp` exposes routes, logs, compile issues | Next.js guide |
| Docs MCP and indexes | Mintlify hosts an MCP server for every site; Context7 and DeepWiki index repos | Mintlify, Context7, DeepWiki docs |

Not verified: Astro's `docs.astro.build/llms.txt` returned 404 on fetch, and Kotlin's docs showed no
`llms.txt` and `.html` links only (the page fetched was large and only its first 100,000 characters were
read). Anthropic's and Supabase's files were not fetched; they follow the same Mintlify-style layout
as far as is known (unverified). Treat Kotlin's docs as a gap Sculk can leave behind rather than copy.

Lessons that shape the plan:

- Passive beats active. Put the index and the rules in a file the agent always reads; offer MCP and skills
  as extras.
- Generate everything from one source. Svelte and Mintlify derive every variant from the same content.
- Size tiers matter. Sculk's content is about 74,000 words in 62 pages (about 396 code fences). That is
  roughly 100k to 130k tokens as a single file (estimate), too big to load whole, so tiers are needed.
- The index description is the retrieval key. Descriptions already exist in frontmatter for every page.

## 3. Sculk today, with file:line

### 3.1 Docs site (`docs/`)

| Capability | State | Evidence |
| --- | --- | --- |
| `llms.txt`, `llms-full.txt` | Absent. `docs/public/` holds only `favicon.svg` and fonts | `git ls-files docs/public` |
| Per-page `.md` | Absent. Only HTML pages are generated | `docs/src/pages/[...slug].astro:10-13` is the only content route |
| Copy page button | Present but copies raw MDX: `# title` plus `entry.body`, so `import { Aside } ...` lines and `<Aside>`, `<Steps>`, `<Card>` JSX go to the clipboard | `docs/src/pages/[...slug].astro:37-39`, handler at `:71-83` |
| Open in Claude / ChatGPT | Absent | same file |
| Page metadata for agents | Frontmatter is rich: `module`, `since`, `runs`, `support` per platform; it is not carried into the copied text | `docs/src/content.config.ts:11-40` |
| Reading-order source of truth | `CATEGORIES` in `nav.ts`, validated at build against the content | `docs/src/lib/nav.ts:22`, `:131-136` |
| API reference | Dokka HTML at `/api/`, generated by `syncApiReference`, git-ignored, linked from nav | `build-logic/src/main/kotlin/sculk.api-reference.gradle.kts`, `nav.ts:102` |
| Machine-readable API index | Absent. Committed ABI dumps (`<module>/api/*.api`) exist but hold JVM descriptors (`public final fun getMax ()Ljava/math/BigDecimal;`), unreadable as Kotlin signatures and with no stability, platform or since | `sculk-commands/api/sculk-commands.api:1-6` |
| Versioned docs | Not built: only the current major | `DOCS_ARCHITECTURE.md:50-` ("Not built yet") |
| Compiled snippets | Not built, and a 6.0 release blocker | `DOCS_ARCHITECTURE.md:50-`, `REBUILD.md:99` |
| Docs honesty problem | Pages say "The examples on this page are taken from the module's tests, which run them on every build" while the architecture note says snippets are hand-written and not compiled. An agent cannot tell which is true | `docs/src/content/docs/guides/commands.mdx:28`, `guides/events.mdx:73`, `guides/placeholders.mdx:29` vs `DOCS_ARCHITECTURE.md:50-` |
| Cheat sheet, common mistakes, cookbook | None. `guides/recipes.mdx` is the vanilla crafting-recipe API, not a cookbook (name clash to avoid) | `docs/src/content/docs/guides/recipes.mdx:2-3` |
| Migration material an agent can use | Good: `migrate/*.mdx` (commands, config, menus, scheduling, scoreboards) map Bukkit idioms to Sculk, and `MIGRATION_5_TO_6.md` maps Sculk 5 symbols to 6 | `docs/src/content/docs/migrate/`, `MIGRATION_5_TO_6.md:1-20` |
| Search | Pagefind, body marked `data-pagefind-body`; code blocks excluded from excerpts | `docs/src/lib/pagefind-integration.mjs:14-20` |
| Deploy | Cloudflare Workers static assets, `html_handling = "auto-trailing-slash"` | `docs/wrangler.toml:5-8` |

The Copy page defect matters beyond tidiness: it is the one agent-facing feature that exists, and it
hands an assistant JSX it must guess at.

### 3.2 Generator

`ProjectGenerator.generate` builds `GeneratedProject(files: Map<path, content>)` from Mustache-like
templates (`sculk-tooling-core/src/main/kotlin/studio/sculk/tooling/init/ProjectGenerator.kt:111`, `:175-201`).
It already writes `settings.gradle.kts`, `gradle.properties`, `.gitignore`, `README.md`, optional CI, build
files, a plugin class, `Commands.kt` and an optional test. Templates live in
`sculk-tooling-core/src/main/resources/studio/sculk/tooling/init/templates/` (12 files). Adding agent files is
a handful of `add(...)` lines and templates. Values already available to templates: Sculk, Kotlin, Paper and
Velocity versions, platform flags, module list, package. `verifyGeneratedProjects` builds every generated
shape, so a new file is covered by an existing gate. Tasks `sculkInit`, `sculkDoctor` and `sculkMigrate`
live in `sculk-gradle-plugin/src/main/kotlin/studio/sculk/gradle/` (`SculkInit.kt`, `SculkDoctor.kt`,
`SculkMigrate.kt`). No file in the generator mentions `AGENTS`, `CLAUDE` or `.cursor`
(grep, 2026-12-08).

### 3.3 Errors

`SculkFailure` states the contract well: every failure answers what happened, what can be done (`hint`) and
what caused it (`sculk-core/src/main/kotlin/studio/sculk/SculkFailure.kt:6-23`). Stock subtypes carry good
defaults (`MissingIntegration` says install and restart, `Closed` says reopen in a live scope, `:34-38`,
`:75-80`). The weakness is coverage: `hint` is optional and defaults to null.

Counts from a grep of `*/src/main` (approximate, grep-based): 221 `InvalidInput(` constructions, about 652
`require`/`check` messages, 40 explicit `hint = "..."` strings, and 3 mentions of `docs.sculk.studio`, all
in Doctor code. Doctor already has the right pattern, ids (`SD001`...) with a docs anchor
(`sculk-core/.../diagnostics/DoctorCatalogue.kt:44-58`), but ordinary failures have no id or link.

Twenty sampled messages (A names the fix or the exact bound and the received value; B states the rule but
not the remedy or which object; C is a bare assertion):

| # | Location | Message | Grade |
| --- | --- | --- | --- |
| 1 | `sculk-commands/.../CommandBuilder.kt:91` | "A branch has one requires block; combine the conditions." | A |
| 2 | `CommandBuilder.kt:196` | "<name> has min X above max Y." | B |
| 3 | `CommandBuilder.kt:318` | "Two arguments on one path are both named <name>." (no command named) | B |
| 4 | `sculk-config/.../YamlDecoder.kt:51` | env var unset, hint "Set NAME or give a default: ${NAME:-value}." | A |
| 5 | `YamlDecoder.kt:242` | missing key, hint "Add 'key' to the file." | A |
| 6 | `sculk-data/.../JdbcDatabase.kt:250` | pool timeout, hint "shorten transactions or raise maximumPoolSize." | A |
| 7 | `sculk-advancements/.../Advancements.kt:71` | hint says registerAdvancements needs a PluginBootstrap in a paper-plugin.yml plugin | A |
| 8 | `SculkFailure.kt:37` (`MissingIntegration`) | "X is not installed or not enabled." + "Install and enable X, then restart." | A |
| 9 | `sculk-coroutines/.../SculkExecution.kt:77` | "This code is not running in a Sculk scope; launch it from the runtime's scope." | A |
| 10 | `SculkExecution.kt:121` | "delayTicks needs a Sculk scope." | C |
| 11 | `sculk-coroutines/.../SculkExecutor.kt:77` | "<op> requires a region thread, but the calling thread does not own it." (names the need, not the API to get there) | B |
| 12 | `sculk-core/.../ResourceScope.kt:29` | "Scope 'x' is closed; the resource was closed instead of registered." | B |
| 13 | `sculk-chat/.../ChatEngine.kt:97` | "Two channels are named 'x'." | B |
| 14 | `sculk-data/.../Paging.kt:17` | "A page is 1 to N rows, not X." | A |
| 15 | `sculk-items/.../ItemSpec.kt:218` | "an item shows at most N lore lines, the spec has X" (no item named) | B |
| 16 | `sculk-dialogs/.../DialogSpec.kt:51` | "$key: the range must not be empty" | C |
| 17 | `sculk-loot/.../Loot.kt:86` | "a rule that adds to loot has at least one entry" (which rule?) | C |
| 18 | `sculk-items/.../ItemRef.kt:40` | InvalidInput "item", expected "an item id such as diamond or nexo:ruby", found 'text' | A |
| 19 | `sculk-core/.../Lifecycle.kt:71` | "Cannot move from X back to Y." | C |
| 20 | `sculk-registry/.../RegistryContent.kt:177` | UnsupportedCapability, hint "See COMPATIBILITY.md." (a file name, not a link or an action) | B |

Tally: A = 9 (1, 4, 5, 6, 7, 8, 9, 14, 18), B = 7 (2, 3, 11, 12, 13, 15, 20),
C = 4 (10, 16, 17, 19). About 45% of the sample is directly actionable, and the A grades cluster in
`SculkFailure` subtypes and config/data, the C grades in builder `require` calls. The shape is good;
the gap is that programmer-error `require`/`check` messages often omit which object and what to do.
This is a sample, not a measurement.

### 3.4 Indexes and consumer files

- No `context7.json`, `.devin/wiki.json`, root `AGENTS.md` for consumers, or `llms.txt` anywhere.
  The repo's own `CLAUDE.md` is for contributors, not consumers.
- Visibility: the repository has been private since 2026-12-07 (project memory). Context7's public
  indexing and DeepWiki's free tier work on public GitHub repos; private repos need a Context7 teamspace
  or a Devin account. Until the repo is public, the route that works is indexing the docs website.
  The edit link in `[...slug].astro:20` points at `SculkStudios/sculk-library`, a different slug from
  the checkout name, worth confirming before registering.

## 4. Design decisions

### 4.1 One content pipeline

Everything below derives from the content collection and `nav.ts`. No hand-maintained duplicate.

```
src/content/docs/**/*.mdx  ──►  lib/markdown-export.ts  ──►  clean Markdown string per page
nav.ts CATEGORIES (order)  ─┐                                      │
frontmatter (title,desc..) ─┴──► endpoints:  /<id>.md   /llms.txt   /llms-full.txt   /llms-<section>.txt
                                  /llms-small.txt   /sitemap.md   copy-page button data attribute
```

`markdown-export.ts` (new, pure function, unit-testable with Bun's test runner, already the docs
package manager):

- Input: collection entry (`id`, `data`, `body`). Output: Markdown with a stable header.
- Header block, before the body:

  ```
  # Commands

  > Declare a command once with typed arguments, and Sculk compiles it into the Brigadier tree of ...

  Source: https://docs.sculk.studio/guides/commands/
  Module: sculk-commands, sculk-commands-paper, sculk-commands-velocity
  Since: 6.0
  Runs on: the sender's context
  Support: Paper full, Folia full, Canvas full, Velocity full
  ```

  This puts `module`, `since`, `runs` and `support` (today shown only in the page margin) in front of the
  model, which is where hallucinated platform support is prevented.
- Strip `import` lines. Map components: `<Aside type="caution">` to `> **Caution:** ...`, `<Steps>` to the
  ordered list it wraps, `<Card>`/`<CardGrid>` to a bullet list of links, `<Badge>` to inline text.
  Components in `src/components/mdx/` are five, so the map is small. Unknown JSX fails the build, so a
  new component cannot silently leak into agent output.
- Rewrite site links (`/guides/text/`) to `.md` absolute URLs in the Markdown export, keep fenced code
  untouched, and keep the code-fence `title="..."` meta (it names the file, which is useful).
- Honour `<Human>` / `<Agent>` wrapper components (modelled on Mintlify's `for="agents"` / `for="humans"`)
  so a page can add "agents: prefer X" notes without cluttering the human page. Optional, phase 2.

Endpoints (Astro 7 static endpoints, same `getStaticPaths` filter as the page route,
`!entry.data.draft`):

| File | URL | Content |
| --- | --- | --- |
| `src/pages/[...slug].md.ts` | `/guides/commands.md` | one page |
| `src/pages/llms.txt.ts` | `/llms.txt` | index, see 4.2 |
| `src/pages/llms-full.txt.ts` | `/llms-full.txt` | every page, `---` separated, each with its header block |
| `src/pages/llms-[section].txt.ts` | `/llms-guides.txt`, ... | one `CATEGORIES` group |
| `src/pages/llms-small.txt.ts` | `/llms-small.txt` | cheat sheet, common mistakes, start, concepts, no long guides |
| `src/pages/sitemap.md.ts` | `/sitemap.md` | optional tree view, as Next.js links one |

Points to verify in a spike before committing (flagged, not assumed): that a `[...slug].md.ts` endpoint
coexists with `trailingSlash: 'always'` and `format: 'directory'` in `astro.config.mjs:10-11` and emits
`guides/commands.md` rather than a directory; and that Cloudflare's `auto-trailing-slash` does not redirect
`.md` URLs. If either misbehaves, fall back to an `astro:build:done` integration like
`pagefind-integration.mjs`, which writes straight into `dist/`.

Serving details on Workers (`wrangler.toml`): `Content-Type: text/markdown; charset=utf-8` for `.md`,
`text/plain; charset=utf-8` for `llms*.txt` (via `public/_headers`, supported by Workers static assets);
a `Link: </llms.txt>; rel="describedby"` header on HTML pages and `<link rel="alternate" type="text/markdown"
href="...md">` in `Site.astro` (llmstxt.org discovery rules). `Accept: text/markdown` negotiation needs a
small Worker in front of assets (`run_worker_first`); do it only after the static files exist, it is a
nicety (Next.js does it, Bun does not need it).

### 4.2 `llms.txt` shape

Follow llmstxt.org: H1, blockquote, then H2 groups in `CATEGORIES` order, links to `.md`, description from
frontmatter. Add a short agent preamble in the Stripe style, because the preamble is read first:

```
# Sculk Studio

> Sculk Studio is a Kotlin library for Paper, Folia, Canvas and Velocity plugins (version 6). Modules
> are published under studio.sculk; the BOM is studio.sculk:sculk-bom.

Read this first:
- Sculk 6 is a rewrite. Sculk 5 and Bukkit idioms in your training data are mostly wrong here; see
  [Cheat sheet](https://docs.sculk.studio/reference/cheat-sheet.md) and
  [Common mistakes](https://docs.sculk.studio/reference/common-mistakes.md).
- Do not guess versions. Latest: <injected at build from gradle.properties>. Check Maven Central.
- Never call the Bukkit scheduler; use Sculk execution contexts ([Execution](...)).
- Values enter MiniMessage as placeholders, never by string concatenation ([Text](...)).

## Start
- [Why Sculk](https://docs.sculk.studio/start/why-sculk.md): ...
## Core concepts
...
## Optional
- [Full docs in one file](https://docs.sculk.studio/llms-full.txt): about N tokens
- [Short docs](https://docs.sculk.studio/llms-small.txt): cheat sheet, mistakes, start, concepts
- [API reference (HTML)](https://docs.sculk.studio/api/)
- [API index](https://docs.sculk.studio/api-index.txt)
```

Rules: keep `llms.txt` under about 12 KB (62 links with descriptions is about 8 KB); the "Optional" H2 is
the spec's convention for skippable material, as Bun uses it; the preamble's rule list is generated from
`reference/common-mistakes` front rows so it cannot drift; the version string is injected from the
Gradle project version at build, since the docs site cannot be versioned yet.

### 4.3 What the generator writes into new plugins

New files in `GeneratedProject`, rendered by existing templates machinery, platform-aware via the existing
`{{#if paper}}` flags:

| File | Content | Why |
| --- | --- | --- |
| `AGENTS.md` | Managed block (markers `<!-- BEGIN:sculk-agent-rules -->` ... `END`) with: "This is Sculk 6, not Sculk 5 or plain Bukkit", read-order for docs, 12 to 20 hard rules, build and test commands, and the platform this project targets. Text outside the markers is the user's. Target under 8 KB (Vercel's compressed index was 8 KB with no loss) | Read by Codex, Cursor, Copilot, Gemini CLI and others (the Next.js guide states this for Claude Code, Codex, Cursor and Copilot) |
| `CLAUDE.md` | One line, `@AGENTS.md`, so Claude Code loads the same content (unverified that Claude Code reads `AGENTS.md` natively; the import line is safe either way) | Single source of truth |
| `.cursor/rules/sculk.mdc` | Front matter `description`, `globs: "**/*.kt"`, `alwaysApply: false`, body: five-line pointer to `AGENTS.md` plus the translation table | Cursor still honours project rules; exact front-matter keys unverified, confirm against Cursor docs |
| `.github/copilot-instructions.md` | Pointer to `AGENTS.md`, optional | Older Copilot setups |
| `.gitignore` entry | `.sculk/` | the unpacked docs are generated, not committed |

Block content outline (hard rules drawn from rules the repo already enforces on itself, `CLAUDE.md` in the
repo root "Rules review enforces"):

1. Read `.sculk/docs/llms.txt` (offline, matches `{{sculkVersion}}`) before writing Sculk code; if absent run
   `./gradlew sculkAgentDocs`.
2. Entry point is `Sculk.attach(plugin)` / the platform plugin base class from `sculk-paper`; commands are
   declared with `command("name") { ... }`, never `plugin.yml` command entries or `CommandExecutor`.
3. Execution contexts, not `Bukkit.getScheduler()`, `BukkitRunnable` or `runBlocking`. World access states its
   context (`THREADING.md`).
4. Values go into MiniMessage as placeholders; never string-concatenate or `replace()` into a template.
5. Fallible I/O and user input return `SculkResult`; branch on it, do not catch exceptions around it.
6. No `!!`; no `GlobalScope`.
7. Use `sculk-testkit` fakes in tests; do not mock Sculk interfaces.
8. Run `./gradlew build` (includes `sculkDoctor`); a Doctor id `SDnnn` links to its fix.
9. Never invent a module or function: search `.sculk/docs/api-index.txt`; if absent from it, it does not exist.
10. Platform support: check the "Support" line of the docs page before using a feature on Folia or Velocity.

`sculkAgentDocs` (new task in `sculk-gradle-plugin`, wired like `sculkInit`): resolves a new published
artifact `studio.sculk:sculk-docs:<version>` (zip: all `.md` pages, `llms.txt`, `llms-small.txt`,
`api-index.txt`) and unpacks it to `.sculk/docs/`, using the same Sculk version the build resolves, so docs
match the code (the Next.js `node_modules/next/dist/docs` model). A second task `sculkAgentFiles` rewrites
only the managed block between the markers when the Sculk version changes, the way `next dev` does. Doctor
gets a build-time check, the next free `SDnnn` in the `SD0xx` range (`DoctorCatalogue.kt:48-52`), warning when the
block's version differs from the build's. Without the artifact, the block falls back to the website URLs, so
the files are useful even before the artifact exists. `sculkInit` and the published
settings plugin already prove generation end to end, and `verifyGeneratedProjects` will build with the new
files present.

Maven: `sculk-maven-plugin` currently has no generator; the file set is plain text, so the same templates
can be shared when a Maven template lands (`REBUILD.md:70` lists it as open).

### 4.4 Context7 and DeepWiki

- Context7: add `context7.json` at the repo root once it is claimable. Confirmed fields on the claiming page
  are `url` (`https://context7.com/{owner}/{repo}`) and `public_key` (`pk_...`); the indexing-control
  fields I remember (`projectTitle`, `description`, `folders`, `excludeFolders`, `excludeFiles`, `rules`,
  `previousVersions`) were not confirmed by the pages fetched, and the page says rules are set in the admin
  UI (up to 50 rules of 255 characters) and versions in an admin Versions tab (up to 17, tags or branches).
  Plan: restrict indexing to `docs/src/content/docs` and `docs/adr`, exclude `docs/research`, and write
  rules such as "Sculk 6 values enter MiniMessage as placeholders", "Never use the Bukkit scheduler",
  "Use SculkResult, do not catch". Private repos are claimed through a teamspace, not `context7.json`.
  The "Website or llms.txt" source on the add flow is the workaround while the repo is private: point it at
  `docs.sculk.studio` after `llms.txt` ships (the claiming page lists a website route; the add-library
  details were not confirmed, so verify before relying on it). A GitHub Action can refresh the index on
  every push to the default branch (Context7 docs).
- DeepWiki: free for public repos only. When the repo goes public, add `.devin/wiki.json` with
  `repo_notes` (max 10,000 characters per note) and at most 30 `pages`, each with `title` and `purpose`; "only
  the pages you define will be generated". Use it to describe module ownership from `MODULES.md`. Until then
  nothing can be done; do not spend effort here first.

### 4.5 KDoc, errors, and examples shaped for LLMs

- Sources jars and javadoc jars are already published (`sculk.publish-kotlin.gradle.kts:55`), so an IDE
  assistant sees KDoc. The repo's rule "KDoc states the contract, never the identifier" is right for
  models too. Add two tag conventions and a lint: `@sample` pointing at a compiled example (also feeds the
  docs snippet pipeline) on every entry-point type (the 30 or so a plugin author touches first), and a
  one-line "Requires: <execution context>" in KDoc for every world-touching function, mirroring
  `THREADING.md`. Dokka renders `@sample` natively.
- Error messages: apply four rules, enforce with a small test that scans `src/main` for `require(`/`check(`
  messages shorter than a threshold or lacking a received value.
  1. Name the object (command name, item key, rule key), not only the rule.
  2. Say what was received.
  3. Say the fix in the imperative, or the API that does it ("Use `withRegion(location) { ... }`").
  4. For anything a server owner or plugin author can hit at runtime, add an id and a link
     (`https://docs.sculk.studio/errors/<id>/`), reusing the Doctor id scheme (`SD` for checks, a new `SE`
     range for failures). Adding a `docsId` to `SculkFailure` is a public change (`@SculkStable`), so make it an
     `open val` with a null default, the way `hint` is, and run `updateKotlinAbi`.
  Next.js's per-error pages are the model: one page per error, with the canonical fix, the trade-offs and the
  gotchas. Generate the stub pages from the catalogue so the id set and the pages cannot drift.
- Recipes: stable, complete, compiled. Create `docs/src/content/docs/cookbook/` (not "recipes", which
  clashes with `guides/recipes`), each page one task: "Add /pay with a typed amount", "Save a player's balance
  in SQLite", "Open a paged menu", "Send a Discord embed on join", "Run a task on a player's region thread",
  "Reload config safely". Each is a full file set (build snippet, class, test) imported from a compiled
  `examples/*` source by region marker, so the page cannot rot. Start with the five existing `examples/`
  projects (economy, hud, network, shop, staff).

### 4.6 Cheat sheet, common mistakes, translation table

Three short pages, all hand-written and short enough to inline into `llms-small.txt` and the AGENTS.md block:

- `reference/cheat-sheet.mdx`: one screen per module family: the entry call, the 3 to 5 functions you use
  90% of the time, the dependency coordinate, the platform support line. Format is a dense list of
  `task -> code` rows, not prose. Target under 6k tokens.
- `reference/common-mistakes.mdx`: `WRONG` / `RIGHT` pairs with one-line reasons, seeded from facts the repo already knows:
  Bukkit scheduler vs execution contexts (`migrate/scheduling.mdx`), `plugin.yml` commands vs `command {}`
  (`migrate/commands.mdx`), `ChatColor`/legacy codes vs MiniMessage placeholders (`guides/text.mdx`),
  `FileConfiguration` vs `sculk-config` (`migrate/config.mdx`), `Inventory` listeners vs menus
  (`migrate/menus.mdx`), `Scoreboard` API vs HUDs (`migrate/scoreboards.mdx`), Sculk 5 names
  (`MIGRATION_5_TO_6.md`: `sculk-common`, `ItemBuilder`, `SculkPlugin`), main-thread-only assumptions on Folia,
  `runBlocking`, `!!`, catching around `SculkResult`. This page is also the hallucination backstop: add every
  mistake found in an agent session here.
- `reference/use-sculk-not-bukkit.mdx` (or a section of the cheat sheet): the translation table that the
  `migrate/` pages already imply, one row per common Bukkit task.

### 4.7 API index (the anti-hallucination spine)

Dokka HTML is the wrong shape for a model, and the ABI `.api` dumps are JVM descriptors without Kotlin
signatures, stability, platform or since. Produce `api-index.txt` (and the same file per module) at release:

```
# studio.sculk:sculk-commands 6.0.0  (since 6.0, SculkStable)
studio.sculk.command.CommandBuilder
  fun word(name: String): ArgumentHandle<String>        [SculkStable] since 6.0  runs: sender
  fun double(name: String, min: Double? = null, max: Double? = null): ArgumentHandle<Double>
```

Candidate generators, in order of effort (not verified here): Dokka's Markdown/GFM output plugin
(experimental), a small Gradle task using the Kotlin compiler's PSI or the Analysis API over `src/main`
that prints public declarations with their `@Sculk*` marker and the first KDoc sentence, or reading Dokka's
own JSON model. The project already tags every public declaration with exactly one stability marker
(`CLAUDE.md`, "Rules the build enforces"), so the marker is reliably available. Ship it in the `sculk-docs`
artifact and link it from `llms.txt`. This also serves "versioned docs": index and docs are versioned by
the artifact version even before the site is.

### 4.8 MCP server (worth it, but late)

Worth building because it is cheap once the above exists and it lets Claude Code, Cursor and Copilot query
precisely. Passive files come first because of the eval result; do not put effort into MCP before them.

Design: a stateless Cloudflare Worker (same account and deploy as the docs; Cloudflare's Agents SDK is
available in this environment) serving remote MCP over HTTP at `https://docs.sculk.studio/mcp`, reading the
static artifacts the docs build already produces, so there is no database.

| Tool | Input | Output |
| --- | --- | --- |
| `search_docs` | `query`, optional `section`, `limit` | ranked page ids, titles, descriptions, URLs (index built from the same Pagefind or a simple BM25 over `llms-full`) |
| `get_page` | `id` | the page's `.md` |
| `get_symbol` | `name` (`CommandBuilder.word`) | signature, stability, since, runs, support, KDoc, link, from `api-index.txt` |
| `list_modules` | none | modules, coordinates, platform support (from `MODULES.md` data the roadmap already parses) |
| `explain_error` | message text or id | matching error page and fix |
| `generate_snippet` | `task`, `platform` | the closest cookbook page's compiled code (retrieval only, no free generation) |

Also expose `llms.txt` as a resource. Keep it read-only, no auth, rate limited. Optional local variant
(stdio) packaged with the Gradle plugin for offline use. Do not build an MCP that wraps the build or runs
the server; a Next.js-style "running app" MCP is a separate, later idea (a Sculk Doctor MCP over
`doctor.json`, which already exists as machine-readable output, `DoctorReport.kt:65`).

### 4.9 Skills and plugin

Stripe and Next.js publish skills; Vercel's eval says skills are for workflows, not lookups. So ship few,
workflow-shaped skills in a `skills/` folder of the repo (installable with `npx skills add`), and a Claude
Code plugin bundling them with the MCP server config:

- `sculk-new-plugin`: runs `sculkInit`, then builds and runs Doctor.
- `sculk-migrate-5-to-6`: runs `sculkMigrate`, then works through its residual list with
  `MIGRATION_5_TO_6.md`.
- `sculk-port-bukkit-feature`: turns a Bukkit listener, scheduler or command into Sculk, using the translation
  table.
- `sculk-doctor-fix`: reads `doctor.json` and applies each finding's documented fix.

## 5. Build plan, ranked by impact

Impact judged by reach (every assistant, every user) and measured effect, then by cost.

| Rank | Work | Where | Size | Notes |
| --- | --- | --- | --- | --- |
| 1 | MDX-to-Markdown transform; `.md` per page; `llms.txt`, `llms-full.txt`, sectioned and small variants; `Link`/`<link>` discovery; fix Copy page to use the transform; add "Open in Claude/ChatGPT" links (`https://claude.ai/new?q=...`, `https://chatgpt.com/?q=...` with the page's `.md` URL, formats unverified) | `docs/src/lib/markdown-export.ts`, `docs/src/pages/*.ts`, `[...slug].astro:37-39`, `Site.astro`, `public/_headers`, `docs/DOCS_ARCHITECTURE.md` | 1 to 2 days | Do the endpoint spike first (4.1). Add a build assertion: no `import ` or `<Aside` survives in any `.md` output |
| 2 | Generator writes `AGENTS.md` (managed block), `CLAUDE.md`, `.cursor/rules/sculk.mdc`, `.gitignore` entry; `sculkAgentFiles` and `sculkAgentDocs` tasks; Doctor freshness check | `ProjectGenerator.kt:175-201`, `templates/`, `sculk-gradle-plugin`, `sculk-tooling-core` | 2 to 3 days (files), 2 more (docs artifact and tasks) | Fallback to website URLs when the artifact is absent. `verifyGeneratedProjects` covers it |
| 3 | `cheat-sheet`, `common-mistakes`, `use-sculk-not-bukkit` pages; wire into nav, `llms-small.txt` and the AGENTS.md block | `docs/src/content/docs/reference/`, `nav.ts` | 1 to 2 days | Must be accurate to the code; review with the architecture owner. Maintain from real agent failures |
| 4 | Compiled snippets (already a 6.0 blocker) and a `cookbook/` of 10 to 15 runnable recipes from `examples/*`; reconcile the "taken from the module's tests" claims | `DOCS_ARCHITECTURE.md:50`, `REBUILD.md:99`, `examples/*` | 1 to 2 weeks | The honesty fix alone is cheap: either make the claim true or remove it |
| 5 | Error-message pass: grade B/C messages, add hints and object names; `SE` ids and `errors/` pages from a catalogue; lint on `require`/`check` messages | modules (the C grades in 3.3 first), `SculkFailure.kt`, `DoctorCatalogue.kt` | 3 to 5 days for the pass, 2 for ids | Public API change: `updateKotlinAbi` in the same commit |
| 6 | `api-index.txt` per module at release, shipped in `sculk-docs` and linked from `llms.txt`; `@sample` and "Requires" KDoc convention on entry points | `build-logic`, `tooling/`, `sculk.api-reference.gradle.kts` | 3 to 5 days (spike which generator) | Highest-value anti-hallucination artifact after rank 2 |
| 7 | Context7 and DeepWiki registration; `context7.json`, `.devin/wiki.json`, admin rules | repo root | hours | Blocked while the repo is private (3.4); use the website route for Context7 |
| 8 | Remote MCP Worker (6 tools) and Claude Code plugin with 4 skills | new `tooling/mcp` or separate repo; `skills/` | 3 to 5 days | After 1, 3, 6 exist; stateless, reads static artifacts |

Quality gates to add so this does not rot: a docs-build check that every page has a description (the
index and `.md` header depend on it), a test that `llms.txt` lists exactly the published pages
(`nav.ts` validation already ensures this for the sidebar), a test that every code block in the cheat
sheet compiles (rank 4), and an agent eval: a fixed set of 10 to 20 tasks ("add a /pay command", "save data to
SQLite on Folia") run against a generated project with and without the agent files, pass rate tracked as
Vercel did. The eval is also how rank 3's "common mistakes" gets fed.

## 6. Open questions

- Does `@SculkInternal` tooling (`sculk-tooling-core`) get agent-file templates as public API? ADR-0049 keeps
  it internal, which is fine: templates are resources, not API.
- Docs versioning: until archived majors exist, `llms.txt` describes only the current version; the artifact
  route (4.3) gives version-matched docs without waiting for the site.
- Repo slug mismatch between the checkout and the edit link (`SculkStudios/sculk-library`, 3.4).
- Which of the unverified claims need a check before building: Cursor `.mdc` keys, Claude Code's `AGENTS.md`
  handling, the "Open in" URL formats, `context7.json` indexing fields, Astro endpoint behaviour with
  `trailingSlash: 'always'`, and Kotlin docs having no `llms.txt`.

## Sources

- llms.txt specification: https://llmstxt.org/
- Next.js, "How Next.js supports AI coding agents": https://nextjs.org/docs/app/guides/ai-agents
- Vercel, "AGENTS.md outperforms skills in our agent evals": https://vercel.com/blog/agents-md-outperforms-skills-in-our-agent-evals
- Stripe llms.txt: https://docs.stripe.com/llms.txt
- Svelte llms.txt: https://svelte.dev/llms.txt
- Cloudflare llms.txt: https://developers.cloudflare.com/llms.txt
- Bun llms.txt: https://bun.com/llms.txt
- Mintlify, llms.txt and llms-full.txt: https://www.mintlify.com/docs/ai/llmstxt
- Context7, adding libraries and claiming: https://context7.com/docs/adding-libraries and https://context7.com/docs/howto/claiming-libraries
- DeepWiki / Devin docs: https://docs.devin.ai/work-with-devin/deepwiki
- Kotlin docs (checked for llms.txt, none seen): https://kotlinlang.org/docs/
