// Turns an MDX page into plain Markdown for /<page>.md, the llms files and the Copy page button.
// Pure and line-based: fenced code passes through untouched, and any JSX the map below does not know
// fails the build, so a new component can never leak into what an assistant reads.
import { PLATFORM_LABELS, PLATFORMS, type Platform, type SupportLevel } from './nav';
import { FENCE, IMPORT, markdownUrl, SITE, splitCodeSpans, withoutCodeSpans } from './markdown-leaks.mjs';
import { RUNS_CAPTIONS, type Runs } from './runs';

export { leaks, markdownUrl, SITE } from './markdown-leaks.mjs';

export interface PageSource {
	id: string;
	title: string;
	description: string;
	module?: string;
	since?: string;
	runs?: Runs;
	support?: Record<Platform, { level: SupportLevel; note?: string }>;
	compiled?: boolean;
	body: string;
}

export interface ExportOptions {
	/** Every published page id, so site links to them can point at their Markdown. */
	pageIds: ReadonlySet<string>;
	/** Markdown for components that render generated content, keyed by component name. */
	generated?: Readonly<Record<string, () => string>>;
}

const ASIDE_LABELS: Record<string, string> = { note: 'Note', tip: 'Tip', caution: 'Caution', danger: 'Danger' };
const LEVEL_WORDS: Record<SupportLevel, string> = { full: 'supported', partial: 'in part', none: 'not supported', 'n/a': 'not applicable' };

/** The whole export of one page: a header carrying the page's metadata, then its body. */
export function pageMarkdown(page: PageSource, options: ExportOptions): string {
	const header = [`# ${page.title}`, '', `> ${page.description}`, '', `Source: ${SITE}/${page.id}/`];
	if (page.module) header.push(`Module: ${page.module}`);
	if (page.since) header.push(`Since: ${page.since}`);
	if (page.runs) header.push(`Runs on: ${RUNS_CAPTIONS[page.runs].lead} ${RUNS_CAPTIONS[page.runs].rest}`);
	if (page.support) {
		const support = page.support;
		header.push(`Support: ${PLATFORMS.map((platform) => `${PLATFORM_LABELS[platform]}: ${support[platform].note ?? LEVEL_WORDS[support[platform].level]}`).join('; ')}`);
	}
	if (page.compiled) header.push('Examples: the Kotlin examples are compiled against Sculk on each build, except those shown as wrong or written for another library');
	return `${header.join('\n')}\n\n${mdxToMarkdown(page.body, options, page.id)}\n`;
}

interface Frame {
	name: string;
	attributes: Record<string, string>;
	lines: string[];
}

const OPEN = /^\s*<([A-Z][A-Za-z]*)((?:\s+[a-zA-Z]+=(?:"[^"]*"|'[^']*'))*)\s*(\/?)>\s*$/;
const CLOSE = /^\s*<\/([A-Z][A-Za-z]*)>\s*$/;

/** The body of an MDX page as Markdown. [where] names the page in errors. */
export function mdxToMarkdown(body: string, options: ExportOptions, where = 'page'): string {
	const root: Frame = { name: '', attributes: {}, lines: [] };
	const stack: Frame[] = [root];
	let fence: string | null = null;
	let comment = false;
	const lines = body.replace(/\r\n/g, '\n').split('\n');
	for (const [index, line] of lines.entries()) {
		const top = stack[stack.length - 1];
		const fail = (problem: string): never => {
			throw new Error(`Markdown export of ${where}, line ${index + 1}: ${problem}\n  ${line.trim()}`);
		};
		if (fence !== null) {
			top.lines.push(line);
			if (new RegExp(`^\\s*${fence[0] === '`' ? '`' : '~'}{${fence.length},}\\s*$`).test(line)) fence = null;
			continue;
		}
		const opensFence = FENCE.exec(line);
		if (opensFence) {
			fence = opensFence[1];
			// The snippet check's markers mean nothing to a reader.
			top.lines.push(line.replace(/\s+(?:nocompile|foreign|group=[\w-]+|host=\w+)/g, ''));
			continue;
		}
		if (comment) {
			if (line.includes('*/}')) comment = false;
			continue;
		}
		if (/^\s*\{\/\*/.test(line)) {
			if (!line.includes('*/}')) comment = true;
			continue;
		}
		if (stack.length === 1 && IMPORT.test(line)) continue;
		const open = OPEN.exec(line);
		if (open) {
			const [, name, rawAttributes, selfClosing] = open;
			const attributes = Object.fromEntries([...rawAttributes.matchAll(/([a-zA-Z]+)=(?:"([^"]*)"|'([^']*)')/g)].map((m) => [m[1], m[2] ?? m[3]]));
			if (selfClosing) {
				const render = options.generated?.[name];
				if (!render) fail(`<${name} /> has no Markdown equivalent; add one to the export's generated map.`);
				else top.lines.push(...render().split('\n'));
				continue;
			}
			stack.push({ name, attributes, lines: [] });
			continue;
		}
		const close = CLOSE.exec(line);
		if (close) {
			const frame = stack.pop();
			if (!frame || frame === root || frame.name !== close[1]) fail(`</${close[1]}> does not close the open component.`);
			else stack[stack.length - 1].lines.push(...renderComponent(frame, fail));
			continue;
		}
		const prose = inlineComponents(line);
		if (/<\/?[A-Z][A-Za-z]*[\s/>]/.test(withoutCodeSpans(prose))) fail('JSX the Markdown export does not understand.');
		if (/^\s*\{/.test(prose)) fail('an MDX expression the Markdown export does not understand.');
		top.lines.push(rewriteLinks(prose, options.pageIds));
	}
	if (stack.length > 1) throw new Error(`Markdown export of ${where}: <${stack[stack.length - 1].name}> is never closed.`);
	if (fence !== null) throw new Error(`Markdown export of ${where}: a code fence is never closed.`);
	return collapseBlankLines(root.lines).join('\n').trim();
}

function renderComponent(frame: Frame, fail: (problem: string) => never): string[] {
	const content = trimBlank(dedent(frame.lines));
	switch (frame.name) {
		case 'Aside': {
			const label = frame.attributes.title ?? ASIDE_LABELS[frame.attributes.type ?? 'note'] ?? 'Note';
			const [first = '', ...rest] = content;
			const merges = first.trim() !== '' && !FENCE.test(first) && !/^\s*([-*+]|\d+\.)\s/.test(first);
			const quoted = merges ? [`**${label}:** ${first}`, ...rest] : [`**${label}:**`, '', ...content];
			return ['', ...quoted.map((line) => (line.trim() === '' ? '>' : `> ${line}`)), ''];
		}
		case 'Steps':
		case 'Tabs':
		case 'CardGrid':
			return ['', ...content, ''];
		case 'TabItem':
		case 'Card':
			return ['', `**${frame.attributes.label ?? frame.attributes.title ?? ''}**`, '', ...content, ''];
		default:
			return fail(`<${frame.name}> has no Markdown equivalent; map it in src/lib/markdown-export.ts.`);
	}
}

/** Inline components that read as plain words. */
function inlineComponents(line: string): string {
	return line.replace(/<Badge\s+text=(?:"([^"]*)"|'([^']*)')[^>]*\/>/g, (_, double, single) => double ?? single);
}

/** Site links point at the Markdown export of the page they name, as absolute URLs. */
function rewriteLinks(line: string, pageIds: ReadonlySet<string>): string {
	return splitCodeSpans(line)
		.map((part, i) =>
			i % 2 === 1
				? part
				: part.replace(/\]\((\/[^)\s#]*)(#[^)\s]*)?\)/g, (_, path: string, hash = '') => {
						const id = path.replace(/^\/|\/$/g, '');
						return pageIds.has(id) ? `](${markdownUrl(id)}${hash})` : `](${SITE}${path}${hash})`;
					}),
		)
		.join('');
}

function dedent(lines: string[]): string[] {
	const indents = lines.filter((line) => line.trim() !== '').map((line) => /^\s*/.exec(line)?.[0].length ?? 0);
	const cut = indents.length > 0 ? Math.min(...indents) : 0;
	return lines.map((line) => line.slice(Math.min(cut, /^\s*/.exec(line)?.[0].length ?? 0)));
}

function trimBlank(lines: string[]): string[] {
	let start = 0;
	let end = lines.length;
	while (start < end && lines[start].trim() === '') start++;
	while (end > start && lines[end - 1].trim() === '') end--;
	return lines.slice(start, end);
}

function collapseBlankLines(lines: string[]): string[] {
	return lines.filter((line, i) => line.trim() !== '' || i === 0 || lines[i - 1].trim() !== '');
}
