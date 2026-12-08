# Sculk documentation site

The source of the Sculk documentation site: a custom Astro 7 site (ADR-0031), built with Bun and
deployed to Cloudflare Workers from `main`. How it fits together is in
[`DOCS_ARCHITECTURE.md`](../DOCS_ARCHITECTURE.md).

## Build and preview

```sh
cd docs
bun install --frozen-lockfile
bun run dev      # local preview with reload
bun run build    # what CI builds, into dist/
bun run preview  # serves dist/
```

The build reads `MODULES.md` from the repository root, so run it inside a full checkout. The API
reference is not committed: run `./gradlew syncApiReference` from the repository root first if you
want `/api/` to resolve locally.

## Add a page

1. Create the MDX file under `src/content/docs/`; its path is its URL. Copy the frontmatter of a
   sibling page: `title` and `description` are required, `module`, `since`, `runs` and `support`
   are described in `src/content.config.ts`.
2. Add its id (the path without `.mdx`) to the right category in `src/lib/nav.ts`. The build fails
   if a published page is missing from the sidebar or the sidebar names a page that does not exist.

## Generated parts

- The roadmap page's module tables come from `MODULES.md` (`src/components/ModuleRoadmap.astro`
  and `src/lib/repo-tables.ts`). Change a module's status there, not on the page.
- The API reference under `/api/` is Dokka output copied into `public/api/` by `syncApiReference`.

## Internal notes

`PRODUCT.md` (the product brief) and `DESIGN.md` (the design system) are working notes for the
site's authors. They are not content pages and are not published. `research/` holds the research
reports behind the ADRs in `adr/`.
