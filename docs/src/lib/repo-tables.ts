import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

/** One Markdown table from a repository document, with the heading it sits under. */
export interface RepoTable {
	heading: string;
	columns: string[];
	rows: string[][];
}

export type ModuleStatus = 'done' | 'in progress' | 'planned';

/**
 * The newest released version in a Keep a Changelog file: the first `## [x.y.z]` heading. `[Unreleased]`
 * and pre-release headings are skipped, so published coordinates never name a snapshot.
 */
export function latestRelease(changelog: string): string {
	const version = /^## \[(\d+\.\d+\.\d+)\]/m.exec(changelog)?.[1];
	if (!version) throw new Error('CHANGELOG.md has no released ## [x.y.z] heading; the agent files state the released version.');
	return version;
}

/**
 * Reads a document from the repository root. The build runs in `docs/`, so the root is its parent.
 * A missing document fails the build: a roadmap that silently renders nothing is worse than none.
 */
export function readRepoDoc(name: string): string {
	const path = resolve(process.cwd(), '..', name);
	try {
		return readFileSync(path, 'utf8');
	} catch (error) {
		throw new Error(`The docs build reads ${name} from the repository root (${path}) and could not: ${error}`);
	}
}

/** Every table in [markdown], in order. Separator rows are dropped; cells are trimmed. */
export function tablesOf(markdown: string): RepoTable[] {
	const tables: RepoTable[] = [];
	let heading = '';
	let current: RepoTable | null = null;
	for (const line of markdown.split(/\r?\n/)) {
		const title = /^#{2,4}\s+(.*)$/.exec(line);
		if (title) {
			heading = title[1].trim();
			current = null;
			continue;
		}
		if (!line.trimStart().startsWith('|')) {
			current = null;
			continue;
		}
		const cells = splitRow(line);
		if (current === null) {
			current = { heading, columns: cells, rows: [] };
			tables.push(current);
		} else if (!cells.every((cell) => /^:?-{3,}:?$/.test(cell))) {
			current.rows.push(cells);
		}
	}
	return tables;
}

function splitRow(line: string): string[] {
	const inner = line.trim().replace(/^\|/, '').replace(/\|$/, '');
	return inner.split(/(?<!\\)\|/).map((cell) => cell.trim().replace(/\\\|/g, '|'));
}

/** The status a MODULES.md cell starts with. Anything else fails the build rather than guessing. */
export function moduleStatus(cell: string): ModuleStatus {
	const text = cell.trim().toLowerCase();
	if (text.startsWith('done')) return 'done';
	if (text.startsWith('in progress')) return 'in progress';
	if (text.startsWith('planned')) return 'planned';
	throw new Error(`MODULES.md has a status the roadmap does not understand: "${cell}".`);
}

export interface RoadmapModule {
	name: string;
	description: string;
	status: ModuleStatus;
	/** The status cell as written, which may say more than the status alone. */
	note: string;
}

export interface RoadmapSection {
	heading: string;
	modules: RoadmapModule[];
}

/** The module tables of MODULES.md. None fails the build: the roadmap would be empty. */
export function roadmapSections(): RoadmapSection[] {
	const sections = tablesOf(readRepoDoc('MODULES.md'))
		.filter((table) => table.columns[0] === 'Module' && table.columns.at(-1) === 'Status')
		.map((table) => {
			const describedBy = table.columns.findIndex((column) => column === 'Capability' || column === 'Upstream');
			return {
				heading: table.heading,
				modules: table.rows.map((row) => {
					const status = row.at(-1) ?? '';
					return { name: row[0], description: describedBy >= 0 ? row[describedBy] : '', status: moduleStatus(status), note: status };
				}),
			};
		});
	if (sections.length === 0) throw new Error('MODULES.md has no module tables; the roadmap would be empty.');
	return sections;
}

/** The roadmap as Markdown tables, for the page's Markdown export. */
export function roadmapMarkdown(): string {
	return roadmapSections()
		.map((section) => {
			const rows = section.modules.map((module) => {
				const status = module.note.toLowerCase() === module.status ? module.status : `${module.status}: ${module.note}`;
				return `| ${tableCell(module.name)} | ${tableCell(status)} | ${tableCell(module.description)} |`;
			});
			return [`## ${section.heading}`, '', '| Module | Status | What it does |', '| --- | --- | --- |', ...rows].join('\n');
		})
		.join('\n\n');
}

/** `text` as one Markdown table cell: backslashes first, so an escaped pipe in the source stays inside its cell. */
function tableCell(text: string): string {
	return text.replace(/\\/g, '\\\\').replace(/\|/g, '\\|');
}

/** Inline Markdown as HTML: escapes everything, then renders code spans and bold. */
export function inlineHtml(text: string): string {
	const escaped = text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
	return escaped.replace(/`([^`]+)`/g, '<code>$1</code>').replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
}
