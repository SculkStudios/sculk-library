# Documentation Architecture

The documentation site lives in `docs/`. It is a custom Astro 7 site without Starlight (ADR-0031,
which supersedes the Starlight choice in ADR-0016), built with Bun and deployed as static assets on
Cloudflare Workers. Research behind the choice: `docs/research/g-docs-spike.md`,
`docs/research/h-docs-design.md`, `docs/research/j-custom-astro-stack.md`. Design direction and
product brief: `docs/DESIGN.md` and `docs/PRODUCT.md` (internal notes, not published).

## Layout

| Path | Holds |
| --- | --- |
| `docs/src/content/docs/` | Every page, as MDX, in one `glob()` content collection. The path is the URL: `start/first-plugin.mdx` is `/start/first-plugin/`. |
| `docs/src/content.config.ts` | The frontmatter schema: `title`, `description`, and optionally `module`, `since`, `runs` (where the API runs, `THREADING.md`), `support` (per-platform level and note) and `draft`. |
| `docs/src/lib/nav.ts` | The sidebar, in reading order. |
| `docs/src/lib/repo-tables.ts`, `docs/src/components/ModuleRoadmap.astro` | The roadmap page's module tables, read from `MODULES.md` at build time. |
| `docs/src/components/` | The site's own components (`Legend`, `Support`, `WhereItRuns`, `Search`, `Toc`, ...) and, under `mdx/`, `Aside`, `Steps`, `Card`, `CardGrid` and `Badge` with Starlight's names. |
| `docs/src/layouts/Site.astro`, `docs/src/pages/` | The shell, the home page and the page route. |
| `docs/astro.config.mjs` | MDX on the Sätteri processor, Expressive Code (Catppuccin Mocha), the sitemap, Pagefind and redirects for moved pages. |
| `docs/public/api/` | The generated API reference, copied in before a build; ignored by git. |

## Navigation

The sidebar is written by hand in `nav.ts`, so its order is a reading order rather than an alphabet.
It cannot drift from the content: the build fails when a published page is missing from it or when
it names a page that does not exist. A page with `draft: true` is not published and must not be
listed.

## Generated content

- **Roadmap.** `ModuleRoadmap` renders the module tables of `MODULES.md` with their status
  (`done`, `in progress`, `planned`), so the public roadmap is the file. A `MODULES.md` with no
  module tables fails the build.
- **API reference.** `./gradlew syncApiReference` (`sculk.api-reference.gradle.kts`) builds one
  Dokka HTML site from the code modules the BOM lists (every project that applies `sculk.publish`)
  and copies it to `docs/public/api`, which git ignores. The sidebar links to it as `/api/`.

## Markdown for assistants

One transform, `src/lib/markdown-export.ts`, turns each page into plain Markdown: import lines and MDX
comments are dropped, `Aside` becomes a labelled blockquote, `Steps`, `Tabs` and `CardGrid` unwrap,
`TabItem` and `Card` become a bold label, `Badge` becomes its text and `ModuleRoadmap` becomes the
roadmap tables. A component it does not know fails the build. Site links point at the linked page's
`.md`, and a header carries the page's `module`, `since`, `runs` and `support`.

| URL | Content |
| --- | --- |
| `/<page>.md` (beside `/<page>/`) | One page. The Copy page button copies the same text; each page links it with `<link rel="alternate" type="text/markdown">`. |
| `/llms.txt` | The llmstxt.org index: a summary, the rules to read first, then every page by sidebar section with its description. |
| `/llms-full.txt` | Every page in sidebar order. |
| `/llms-<section>.txt` | One sidebar section, named by its id in `nav.ts`. |
| `/llms-small.txt` | The pages to read before writing Sculk code (`SMALL_SET` in `src/lib/llms.ts`). |
| `/api-index.txt` | Every public declaration of every module as a one-line Kotlin signature, members indented under their type, with `[experimental]` flags and the first KDoc sentence (`src/lib/api-index.ts`). |
| `/api-index/<module>.txt` | One module's part of the API index. |

`src/lib/llms-check.mjs` runs after the build and fails it when a published page has no `.md`, an
export still holds JSX, an import or an MDX comment, `llms.txt` does not link a page, or the API index
misses a module whose ABI dump is not empty.
`public/_headers` serves `.md` as `text/markdown` and adds a `Link` header pointing at `llms.txt`.
`bun run test` runs the transform's, the API scanner's and the code width check's unit tests.

The API index reads the module sources, not the ABI dumps: explicit API mode makes `public` mandatory,
a member inherits its type's stability marker, and `@SculkInternal` declarations are left out.

`context7.json` and `.devin/wiki.json` at the repository root tell Context7 and DeepWiki which folders
to read and what to skip (`docs/research`, build output).

## Compiled examples

A page with `compiled: true` in its frontmatter has its Kotlin and Java fences compiled by
`:tooling:docs-snippets`, which is part of `./gradlew build`. The root `README.md` is always compiled.

- A fence marked `nocompile` (an example of what not to do), a fence marked `foreign` (code for another
  library that a migration page compares) and a fence titled `*.kts` are skipped.
- A Java fence is a whole class titled `Name.java`.
- A fence made only of declarations is compiled as a file. A fence of `override` members is the body of
  a `SculkPaperPlugin` subclass; anything else, plain `val`s included, is the body of a `suspend`
  function in that subclass, so it reads as code inside the plugin (`logger`, `server`, `sculk`).
- Fragments may use `sculk`, `dataPath`, `player`, `entity` and `location` without declaring them
  (`tooling/docs-snippets/src/main/kotlin/docs/given/Given.kt`); a page that uses them says so.
- Each page has a prelude, `tooling/docs-snippets/src/main/kotlin/docs/pages/<page>/`, where `<page>` is
  its path with `/` and `-` as `_` (`guides_commands`). Its imports and `@file:` lines are copied into
  every fence of the page, and its declarations (the values the prose says you already hold, such as
  `menus` or `balances`) are visible to them, so a fence shows its point without setup.
- A prelude that declares `typealias SnippetHost`, or a fence marked `host=<Class>`, compiles fragments in
  another plugin class with a no-argument constructor, as Velocity examples need.
- Experimental API needs no opt-in in a fence; the page says which calls are experimental.
- Fences marked `group=<name>` with `title="path/File.kt"` are one project shown in steps: each `##`
  section compiles with the latest version of every file shown so far, as in *Your first plugin*.

A compiled page shows "Compiled on every build" in its margin and its Markdown header says the same.
Nothing else may claim an example is tested. The classpath is every published library, the test kits,
and the plugin and library APIs those modules compile against (Velocity, LuckPerms, JDA, Ktor and the
rest), except Canvas's API, a second copy of Bukkit.

## Code block width

A code block shows about 80 columns of Geist Mono in the reading column; a longer line soft-wraps
mid-statement. `src/lib/code-width.mjs` fails `bun run build` before anything renders, and its test
fails `bun run test`, when a page has a fence line wider than 80 columns (after the fence's own
indentation, a tab counting four) or a fence without a language (`sh` for shell commands).
`bun src/lib/code-width.mjs` lists the problems without building.

Examples follow the Kotlin style guide within that width: leading-dot chains one call per line,
long argument lists one per line with trailing commas, a long value built on a line of its own
rather than a string split mid-word, and a comment on its own line above its statement unless the
line still fits with one space before `//`. Comments are never column-aligned.

A line that cannot be broken is allowed only in a fence marked `long-lines`, which exempts that
whole fence: a long URL or class name, or program output quoted verbatim, which hand-wrapping would
misquote. Use it for nothing else.

## Search

Pagefind indexes the built site (`src/lib/pagefind-integration.mjs`) and is opened from the site's
own Ctrl K dialog.

## Build and deploy

`.github/workflows/docs.yml` runs on pushes to `main` that touch `docs/**` or module sources, and on
demand: it generates the API reference, runs `bun install --frozen-lockfile` and `bun run build` in
`docs/`, and deploys `docs/dist` with `wrangler deploy` (`docs/wrangler.toml`). The `dev` branch is
not deployed and the site is not built on pull requests.

## Not built yet

- **Compiled snippets on every page.** Only pages marked `compiled: true` are checked (Why Sculk, Your
  first plugin, Folia, Using Sculk from Java, the cheat sheet, common mistakes, Bukkit to Sculk and Coming
  from XSeries) and the README; the guides, concepts and other migration pages are not yet, and Velocity examples need a proxy-side
  classpath. A documentation snippet that fails to compile is a 6.0 release blocker (`REBUILD.md`).
- **Versioned docs.** Only the current major is built; archived majors from git tags and a version
  switcher are not.
- **Symbol manifest.** Stability, platform and since data per symbol are carried by page
  frontmatter (`module`, `since`, `runs`, `support`), not generated from the `.api` dumps.
