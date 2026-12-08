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
