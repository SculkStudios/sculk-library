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

`src/lib/llms-check.mjs` runs after the build and fails it when a published page has no `.md`, an
export still holds JSX, an import or an MDX comment, or `llms.txt` does not link a page.
`public/_headers` serves `.md` as `text/markdown` and adds a `Link` header pointing at `llms.txt`.
`bun run test` runs the transform's unit tests.

## Search

Pagefind indexes the built site (`src/lib/pagefind-integration.mjs`) and is opened from the site's
own Ctrl K dialog.

## Build and deploy

`.github/workflows/docs.yml` runs on pushes to `main` that touch `docs/**` or module sources, and on
demand: it generates the API reference, runs `bun install --frozen-lockfile` and `bun run build` in
`docs/`, and deploys `docs/dist` with `wrangler deploy` (`docs/wrangler.toml`). The `dev` branch is
not deployed and the site is not built on pull requests.

## Not built yet

- **Compiled snippets.** Code on the pages is written by hand and is not compiled. The plan is to
  import regions from compiled sources under `examples/*` (fences such as
  ` ```kotlin snippet=examples/<project>/src/main/kotlin/<File>.kt#<region> `, a missing file or
  region failing the build) or to compile marked fences in a Gradle task. A documentation snippet
  that fails to compile is a 6.0 release blocker (`REBUILD.md`), so this must exist before 6.0.
- **Versioned docs.** Only the current major is built; archived majors from git tags and a version
  switcher are not.
- **Symbol manifest.** Stability, platform and since data per symbol are carried by page
  frontmatter (`module`, `since`, `runs`, `support`), not generated from the `.api` dumps.
