// The agent-facing files, all from the content collection and the sidebar order in nav.ts.
import { getCollection, type CollectionEntry } from 'astro:content';
import { renderIndex, repositoryIndexes } from './api-index';
import { markdownUrl, pageMarkdown, SITE } from './markdown-export';
import { CATEGORIES } from './nav';
import { latestRelease, readRepoDoc, roadmapMarkdown } from './repo-tables';

export interface ExportedPage {
	id: string;
	title: string;
	description: string;
	markdown: string;
}

const GENERATED = { ModuleRoadmap: roadmapMarkdown };

let cache: Promise<Map<string, ExportedPage>> | undefined;

/** Every published page's Markdown export, keyed by page id. */
export function exportedPages(): Promise<Map<string, ExportedPage>> {
	cache ??= getCollection('docs', (entry) => !entry.data.draft).then((entries) => {
		const pageIds = new Set(entries.map((entry) => entry.id));
		return new Map(entries.map((entry) => [entry.id, exportEntry(entry, pageIds)]));
	});
	return cache;
}

function exportEntry(entry: CollectionEntry<'docs'>, pageIds: ReadonlySet<string>): ExportedPage {
	const { title, description } = entry.data;
	const markdown = pageMarkdown({ id: entry.id, ...entry.data, body: entry.body ?? '' }, { pageIds, generated: GENERATED });
	return { id: entry.id, title, description, markdown };
}

/** The latest released version, from CHANGELOG.md: the coordinates the agent files print must resolve. */
export function releasedVersion(): string {
	return latestRelease(readRepoDoc('CHANGELOG.md'));
}

/** A sidebar category's pages, in reading order, as exports. Links to non-pages are left out. */
export async function categoryPages(categoryId: string): Promise<ExportedPage[]> {
	const pages = await exportedPages();
	const category = CATEGORIES.find((candidate) => candidate.id === categoryId);
	if (!category) throw new Error(`No sidebar category ${categoryId}`);
	return category.pages.flatMap((page) => ('id' in page && pages.has(page.id) ? [pages.get(page.id) as ExportedPage] : []));
}

/** Several pages as one file: each page's export, separated by a rule. */
export function concatenate(pages: ExportedPage[]): string {
	return pages.map((page) => page.markdown.trimEnd()).join('\n\n---\n\n') + '\n';
}

/** The short set an assistant can load whole: what Sculk is, how to start, the rules and the reference pages. */
export const SMALL_SET: readonly string[] = [
	'start/why-sculk',
	'start/new-project',
	'start/first-plugin',
	'concepts/execution',
	'concepts/results',
	'reference/cheat-sheet',
	'reference/common-mistakes',
	'reference/bukkit-to-sculk',
	'reference/glossary',
];

/** Section files hold one sidebar category each; the index links them. */
export function sectionFile(categoryId: string): string {
	return `/llms-${categoryId}.txt`;
}

export async function llmsIndex(): Promise<string> {
	const pages = await exportedPages();
	const version = releasedVersion();
	const full = await fullFile();
	const lines: string[] = [
		'# Sculk Studio',
		'',
		`> Sculk Studio is a Kotlin library for Paper, Folia, Canvas and Velocity plugins. This index describes version ${version}. Every page below is plain Markdown; each sidebar section is also one file, and the whole site is in llms-full.txt.`,
		'',
		`Install: every module is on Maven Central as \`studio.sculk:<module>:${version}\`. Import the BOM \`studio.sculk:sculk-bom:${version}\`, or use the \`sculkLibs\` version catalog, and declare modules without a version. Mirror: https://repo.sculk.studio. See [installation](${markdownUrl('start/installation')}).`,
		'',
		'Before writing Sculk code:',
		'',
		`- Sculk 6 is a rewrite. Sculk 5 names (\`SculkPlugin\`, \`ItemBuilder\`, \`sculk-common\`) and plain Bukkit idioms are usually wrong here. Read the [cheat sheet](${markdownUrl('reference/cheat-sheet')}) and [common mistakes](${markdownUrl('reference/common-mistakes')}) first; [Bukkit to Sculk](${markdownUrl('reference/bukkit-to-sculk')}) maps the Bukkit calls, and [upgrading from Sculk 5](${markdownUrl('migrate/from-5')}) the 5.x ones.`,
		`- Do not use the Bukkit scheduler or \`runBlocking\`. Work runs in Sculk execution contexts: \`withEntity\`, \`withRegion\`, \`withGlobal\`, \`withAsync\` ([execution](${markdownUrl('concepts/execution')})).`,
		`- Values enter MiniMessage as placeholders, never by concatenation or \`replace()\` ([text](${markdownUrl('guides/text')})).`,
		`- Fallible I/O and user input return \`SculkResult\`; branch on it ([results](${markdownUrl('concepts/results')})).`,
		`- Check a page's \`Support:\` line before using a feature on Folia, Canvas or Velocity.`,
		`- If a function is not in the [API index](${SITE}/api-index.txt), it does not exist. Do not guess one.`,
		'',
	];
	for (const category of CATEGORIES) {
		lines.push(`## ${category.label}`, '');
		for (const page of category.pages) {
			if ('link' in page) {
				lines.push(`- [${page.label}](${SITE}${page.link}): the generated reference, as HTML`);
				continue;
			}
			const exported = pages.get(page.id);
			if (exported) lines.push(`- [${exported.title}](${markdownUrl(exported.id)}): ${exported.description}`);
		}
		lines.push('');
	}
	lines.push(
		'## API index',
		'',
		`- [All modules](${SITE}/api-index.txt): every public declaration as a Kotlin signature, with its stability marker, about ${Math.round(renderIndex(repositoryIndexes(), version).length / 1024)} KB`,
		...repositoryIndexes().map((index) => `- [${index.module}](${SITE}/api-index/${index.module}.txt)`),
		'',
		'## Optional',
		'',
		`- [Short docs](${SITE}/llms-small.txt): the cheat sheet, common mistakes, glossary and the pages to read first`,
		`- [Full docs](${SITE}/llms-full.txt): every page in one file, about ${Math.round(full.length / 1024)} KB`,
		...CATEGORIES.map((category) => `- [${category.label}](${SITE}${sectionFile(category.id)}): every page of the section in one file`),
		`- [API reference](${SITE}/api/): Dokka HTML`,
		'',
	);
	return lines.join('\n');
}

/** Every published page in sidebar order, in one file. */
export async function fullFile(): Promise<string> {
	const pages = await exportedPages();
	const ordered = CATEGORIES.flatMap((category) => category.pages).flatMap((page) => ('id' in page && pages.has(page.id) ? [pages.get(page.id) as ExportedPage] : []));
	return concatenate(ordered);
}

export async function smallFile(): Promise<string> {
	const pages = await exportedPages();
	const missing = SMALL_SET.filter((id) => !pages.has(id));
	if (missing.length > 0) throw new Error(`llms-small.txt names pages that are not published: ${missing.join(', ')}`);
	return concatenate(SMALL_SET.map((id) => pages.get(id) as ExportedPage));
}
