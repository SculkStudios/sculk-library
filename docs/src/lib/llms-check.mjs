// After the build: every published page has its Markdown export, no export leaks MDX, and llms.txt
// links every page. A failure here fails `bun run build`.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { leaks, markdownUrl } from './markdown-leaks.mjs';

const CONTENT = 'src/content/docs';

/**
 * Published page ids, from the content files: a page is published unless its frontmatter says draft: true.
 * @returns {string[]}
 */
function publishedIds() {
	/** @type {string[]} */
	const ids = [];
	/** @param {string} dir */
	const walk = (dir) => {
		for (const entry of readdirSync(dir, { withFileTypes: true })) {
			const path = join(dir, entry.name);
			if (entry.isDirectory()) walk(path);
			else if (/\.mdx?$/.test(entry.name)) {
				const frontmatter = /^---\r?\n([\s\S]*?)\r?\n---/.exec(readFileSync(path, 'utf8'))?.[1] ?? '';
				if (!/^draft:\s*true\s*$/m.test(frontmatter)) ids.push(relative(CONTENT, path).replace(/\\/g, '/').replace(/\.mdx?$/, ''));
			}
		}
	};
	walk(CONTENT);
	return ids.sort();
}

/**
 * Whether a module has Kotlin sources and a non-empty committed ABI dump: a module whose public types are all
 * @SculkInternal dumps nothing and has nothing to index.
 * @param {string} module
 */
function hasPublicKotlinApi(module) {
	const api = join(module, 'api');
	if (!existsSync(join(module, 'src/main/kotlin')) || !existsSync(api)) return false;
	return readdirSync(api).some((file) => file.endsWith('.api') && readFileSync(join(api, file), 'utf8').trim() !== '');
}

/** @returns {import('astro').AstroIntegration} */
export function llmsCheck() {
	return {
		name: 'sculk-llms-check',
		hooks: {
			'astro:build:done': ({ dir, logger }) => {
				const site = fileURLToPath(dir);
				/** @type {string[]} */
				const problems = [];
				const ids = publishedIds();
				for (const id of ids) {
					const file = join(site, `${id}.md`);
					if (!existsSync(file)) {
						problems.push(`${id}: no ${id}.md`);
						continue;
					}
					const markdown = readFileSync(file, 'utf8');
					if (!markdown.startsWith('# ')) problems.push(`${id}.md does not start with the page title`);
					for (const leak of leaks(markdown)) problems.push(`${id}.md: ${leak}`);
				}
				const indexFile = join(site, 'llms.txt');
				const index = existsSync(indexFile) ? readFileSync(indexFile, 'utf8') : '';
				if (!index) problems.push('llms.txt was not written');
				else for (const id of ids) if (!index.includes(`(${markdownUrl(id)})`)) problems.push(`llms.txt does not link ${id}`);
				for (const file of ['llms-full.txt', 'llms-small.txt']) if (!existsSync(join(site, file))) problems.push(`${file} was not written`);
				// The API index must hold every published module, or an assistant reads a missing module as a missing API.
				const apiIndexFile = join(site, 'api-index.txt');
				const apiIndex = existsSync(apiIndexFile) ? readFileSync(apiIndexFile, 'utf8') : '';
				const root = join(site, '..', '..');
				const modules = readdirSync(root).filter((name) => name.startsWith('sculk-') && hasPublicKotlinApi(join(root, name)));
				for (const module of modules) {
					if (!apiIndex.includes(`\n# ${module} (`)) problems.push(`api-index.txt has no ${module}`);
					if (!existsSync(join(site, 'api-index', `${module}.txt`))) problems.push(`api-index/${module}.txt was not written`);
				}
				if (problems.length > 0) throw new Error(`The Markdown exports are incomplete:\n  ${problems.join('\n  ')}`);
				logger.info(`Markdown: ${ids.length} pages exported, each linked from llms.txt; API index covers ${modules.length} modules.`);
			},
		},
	};
}
