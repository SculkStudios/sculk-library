import type { CollectionEntry } from 'astro:content';

export type Platform = 'paper' | 'folia' | 'canvas' | 'velocity';
export type SupportLevel = 'full' | 'partial' | 'none' | 'n/a';

export const PLATFORMS: readonly Platform[] = ['paper', 'folia', 'canvas', 'velocity'];

export const PLATFORM_LABELS: Record<Platform, string> = {
	paper: 'Paper',
	folia: 'Folia',
	canvas: 'Canvas',
	velocity: 'Velocity',
};

/**
 * A sidebar entry: a page id, with the shorter name the sidebar shows when the title is long, or a
 * link to something the content collection does not hold, such as the generated API reference.
 */
type Entry = { id: string; label?: string } | { link: string; label: string };

/** The sidebar, in reading order. Every published page must appear here exactly once. */
export const CATEGORIES: readonly { id: string; label: string; icon: string; pages: readonly Entry[] }[] = [
	{ id: 'introduction', label: 'Introduction', icon: 'book', pages: [{ id: 'start/why-sculk' }, { id: 'start/where-to-start' }, { id: 'start/examples' }] },
	{
		id: 'setup',
		label: 'Start',
		icon: 'server',
		pages: [{ id: 'start/new-project' }, { id: 'start/first-plugin' }, { id: 'start/installation' }, { id: 'start/java' }],
	},
	{
		id: 'build-tools',
		label: 'Build tools',
		icon: 'terminal',
		pages: [{ id: 'start/gradle-plugin' }, { id: 'start/maven-plugin' }, { id: 'guides/doctor' }],
	},
	{ id: 'platforms', label: 'Platforms', icon: 'layers', pages: [{ id: 'start/folia' }, { id: 'start/canvas' }, { id: 'start/velocity' }] },
	{
		id: 'concepts',
		label: 'Core concepts',
		icon: 'layers',
		pages: [
			{ id: 'concepts/execution' },
			{ id: 'concepts/batches' },
			{ id: 'concepts/tasks' },
			{ id: 'concepts/lifecycle' },
			{ id: 'concepts/capabilities' },
			{ id: 'concepts/results' },
			{ id: 'concepts/testing' },
			{ id: 'guides/security' },
		],
	},
	{
		id: 'commands',
		label: 'Commands and events',
		icon: 'terminal',
		pages: [{ id: 'guides/commands' }, { id: 'guides/events' }, { id: 'guides/permissions' }, { id: 'guides/codegen' }],
	},
	{
		id: 'text',
		label: 'Text and configs',
		icon: 'message',
		pages: [{ id: 'guides/text' }, { id: 'guides/chat' }, { id: 'guides/placeholders' }, { id: 'guides/config' }, { id: 'guides/config-admin' }],
	},
	{
		id: 'interface',
		label: 'Player UI',
		icon: 'window',
		pages: [{ id: 'guides/menus' }, { id: 'guides/dialogs' }, { id: 'guides/prompts' }, { id: 'guides/hud' }, { id: 'guides/countdowns' }, { id: 'guides/scenes' }, { id: 'guides/npcs' }, { id: 'guides/effects' }, { id: 'guides/resource-packs' }, { id: 'guides/packets' }],
	},
	{
		id: 'content',
		label: 'Items and content',
		icon: 'cube',
		pages: [{ id: 'guides/items' }, { id: 'guides/recipes' }, { id: 'guides/registry' }, { id: 'guides/loot' }, { id: 'guides/advancements' }, { id: 'guides/world' }, { id: 'guides/regions' }, { id: 'guides/entities' }, { id: 'guides/games' }],
	},
	{
		id: 'data',
		label: 'Data',
		icon: 'database',
		pages: [{ id: 'guides/databases' }, { id: 'guides/player-data' }, { id: 'guides/caching' }, { id: 'guides/leaderboards' }, { id: 'guides/profiles' }, { id: 'guides/networking' }, { id: 'guides/connections' }, { id: 'guides/web' }, { id: 'guides/discord' }],
	},
	{ id: 'integrations', label: 'Integrations', icon: 'layers', pages: [{ id: 'guides/integrations' }, { id: 'guides/votes' }] },
	{ id: 'release', label: 'Release', icon: 'file', pages: [{ id: 'guides/publishing', label: 'Publishing' }, { id: 'guides/updates' }, { id: 'guides/license-checks' }, { id: 'guides/docs-manifest' }] },
	{
		id: 'migrate',
		label: 'Migrating',
		icon: 'layers',
		pages: [
			{ id: 'migrate/from-5', label: 'From Sculk 5' },
			{ id: 'migrate/overview', label: 'Migration overview' },
			{ id: 'migrate/commands', label: 'From ACF, Cloud, Lamp' },
			{ id: 'migrate/menus', label: 'From InvUI, IF, triumph-gui' },
			{ id: 'migrate/scoreboards', label: 'From FastBoard' },
			{ id: 'migrate/xseries', label: 'From XSeries' },
			{ id: 'migrate/config', label: 'From Configurate' },
			{ id: 'migrate/scheduling', label: 'From BukkitScheduler' },
		],
	},
	{
		id: 'reference',
		label: 'Reference',
		icon: 'file',
		pages: [
			{ id: 'reference/cheat-sheet' },
			{ id: 'reference/common-mistakes' },
			{ id: 'reference/bukkit-to-sculk' },
			{ id: 'reference/glossary' },
			{ link: '/api/', label: 'API reference' },
			{ id: 'reference/compatibility' },
			{ id: 'reference/performance' },
			{ id: 'reference/api-stability' },
			{ id: 'reference/roadmap' },
			{ id: 'reference/contributing' },
		],
	},
];

export interface NavItem {
	id: string;
	href: string;
	label: string;
	support?: Partial<Record<Platform, SupportLevel>>;
}

export interface NavSection {
	id: string;
	label: string;
	icon: string;
	items: NavItem[];
}

export function href(id: string): string {
	return `/${id}/`;
}

/**
 * The sidebar from [CATEGORIES]. A published page missing from it, or an entry naming no page, fails
 * the build, so the navigation cannot drift from the content.
 */
export function navigation(entries: CollectionEntry<'docs'>[]): NavSection[] {
	const published = new Map(entries.filter((entry) => !entry.data.draft).map((entry) => [entry.id, entry]));
	const listed = CATEGORIES.flatMap((category) => category.pages.flatMap((page) => ('id' in page ? [page.id] : [])));
	const unlisted = [...published.keys()].filter((id) => !listed.includes(id));
	if (unlisted.length > 0) throw new Error(`Pages missing from the sidebar in src/lib/nav.ts: ${unlisted.join(', ')}`);
	return CATEGORIES.map((category) => ({
		id: category.id,
		label: category.label,
		icon: category.icon,
		items: category.pages.map((page) => {
			if ('link' in page) return { id: page.link, href: page.link, label: page.label };
			const entry = published.get(page.id);
			if (!entry) throw new Error(`The sidebar in src/lib/nav.ts names a page that does not exist: ${page.id}`);
			return {
				id: entry.id,
				href: href(entry.id),
				label: page.label ?? entry.data.title,
				support: entry.data.support
					? Object.fromEntries(PLATFORMS.map((platform) => [platform, entry.data.support?.[platform].level]))
					: undefined,
			};
		}),
	}));
}

/** The pages before and after [id] in sidebar order, for the way forward at the foot of a page. */
export function neighbours(sections: NavSection[], id: string): { previous?: NavItem; next?: NavItem } {
	const flat = sections.flatMap((section) => section.items);
	const index = flat.findIndex((item) => item.id === id);
	if (index < 0) return {};
	return { previous: flat[index - 1], next: flat[index + 1] };
}

export function sectionOf(id: string): string | undefined {
	return CATEGORIES.find((category) => category.pages.some((page) => 'id' in page && page.id === id))?.label;
}
