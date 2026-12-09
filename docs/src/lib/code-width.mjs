// Code blocks render about 80 columns wide; a longer line soft-wraps mid-statement and reads as broken.
// Plain JavaScript, because the Astro config imports the check.
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';

export const MAX_COLUMNS = 80;

/** Fence meta that allows lines past the limit, for a line that cannot be broken, such as a URL. */
export const OPT_OUT = 'long-lines';

const OPEN = /^(\s*)(`{3,}|~{3,})(.*)$/;

/**
 * The rendered width of a line: a tab counts as four columns, any other code point as one.
 * @param {string} line
 */
export function columns(line) {
	let width = 0;
	for (const char of line) width += char === '\t' ? 4 : 1;
	return width;
}

/**
 * Problems of the fences in one MDX or Markdown text: a fence without a language, or a line past
 * {@link MAX_COLUMNS} in a fence that does not carry {@link OPT_OUT}. Widths are counted after the
 * fence's own indentation, which the page strips.
 * @param {string} text
 * @returns {{ line: number, problem: string }[]}
 */
export function fenceProblems(text) {
	/** @type {{ line: number, problem: string }[]} */
	const found = [];
	const lines = text.replace(/\r\n/g, '\n').split('\n');
	for (let i = 0; i < lines.length; i++) {
		const open = OPEN.exec(lines[i]);
		if (!open) continue;
		const [, indent, fence, meta] = open;
		const language = meta.trim().split(/\s+/)[0] ?? '';
		if (language === '' || /[=`"]/.test(language)) found.push({ line: i + 1, problem: 'a fence without a language' });
		const optOut = new RegExp(`(^|\\s)${OPT_OUT}(\\s|$)`).test(meta);
		const close = new RegExp(`^\\s*${fence[0] === '`' ? '`' : '~'}{${fence.length},}\\s*$`);
		for (i++; i < lines.length && !close.test(lines[i]); i++) {
			const body = lines[i].startsWith(indent) ? lines[i].slice(indent.length) : lines[i].trimStart();
			const width = columns(body);
			if (!optOut && width > MAX_COLUMNS) found.push({ line: i + 1, problem: `${width} columns, over ${MAX_COLUMNS}` });
		}
	}
	return found;
}

/**
 * Every fence problem under a content directory, as `path:line: problem`.
 * @param {string} root
 * @returns {string[]}
 */
export function contentProblems(root) {
	/** @type {string[]} */
	const found = [];
	/** @param {string} dir */
	const walk = (dir) => {
		for (const entry of readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
			const path = join(dir, entry.name);
			if (entry.isDirectory()) walk(path);
			else if (/\.mdx?$/.test(entry.name)) {
				const name = relative(root, path).replace(/\\/g, '/');
				for (const { line, problem } of fenceProblems(readFileSync(path, 'utf8'))) found.push(`${name}:${line}: ${problem}`);
			}
		}
	};
	walk(root);
	return found;
}

/** @returns {import('astro').AstroIntegration} */
export function codeWidthCheck() {
	return {
		name: 'sculk-code-width',
		hooks: {
			'astro:build:start': ({ logger }) => {
				const problems = contentProblems('src/content/docs');
				if (problems.length > 0) {
					throw new Error(
						`Code blocks must fit ${MAX_COLUMNS} columns and name a language ` +
							`(mark a fence \`${OPT_OUT}\` only for an unbreakable line):\n  ${problems.join('\n  ')}`,
					);
				}
				logger.info(`Code blocks: every line fits ${MAX_COLUMNS} columns and every fence names a language.`);
			},
		},
	};
}

// `bun src/lib/code-width.mjs` lists the problems without building.
if (import.meta.main) {
	const problems = contentProblems('src/content/docs');
	for (const problem of problems) console.log(problem);
	console.log(`${problems.length} problems`);
}
