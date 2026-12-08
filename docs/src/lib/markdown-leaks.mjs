// Shared by the Markdown export and the post-build check. Plain JavaScript, because the Astro config
// imports the check, and a TypeScript import there closes Vite's module runner before Pagefind runs.

export const SITE = 'https://docs.sculk.studio';

export const FENCE = /^\s*(`{3,}|~{3,})/;
export const IMPORT = /^import\s+.+\s+from\s+['"][^'"]+['"];?\s*$/;

/**
 * The URL of a page's Markdown export.
 * @param {string} id
 * @returns {string}
 */
export function markdownUrl(id) {
	return `${SITE}/${id}.md`;
}

/**
 * Alternating prose and code spans: even indexes are prose.
 * @param {string} line
 * @returns {string[]}
 */
export function splitCodeSpans(line) {
	return line.split(/(`+[^`]*`+)/);
}

/**
 * @param {string} line
 * @returns {string}
 */
export function withoutCodeSpans(line) {
	return splitCodeSpans(line)
		.filter((_, i) => i % 2 === 0)
		.join('');
}

/**
 * Problems an export must never have: JSX, an import line or an MDX comment outside code.
 * @param {string} markdown
 * @returns {string[]}
 */
export function leaks(markdown) {
	/** @type {string[]} */
	const found = [];
	/** @type {string | null} */
	let fence = null;
	for (const line of markdown.split('\n')) {
		const marker = FENCE.exec(line);
		if (fence !== null) {
			if (marker && marker[1][0] === fence[0] && marker[1].length >= fence.length && /^\s*[`~]+\s*$/.test(line)) fence = null;
			continue;
		}
		if (marker) {
			fence = marker[1];
			continue;
		}
		const prose = withoutCodeSpans(line);
		if (IMPORT.test(line)) found.push(`import line: ${line.trim()}`);
		if (/<\/?[A-Z][A-Za-z]*[\s/>]/.test(prose)) found.push(`JSX: ${line.trim()}`);
		if (/\{\/\*/.test(prose)) found.push(`MDX comment: ${line.trim()}`);
	}
	return found;
}
