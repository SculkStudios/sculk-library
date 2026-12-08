/** Where the API a page documents runs (THREADING.md), as the frontmatter names it. */
export type Runs = 'entity' | 'global' | 'sender' | 'async' | 'any' | 'proxy';

/** The page margin and the Markdown export both say it in these words, so they cannot disagree. */
export const RUNS_CAPTIONS: Record<Runs, { lead: string; rest: string }> = {
	entity: { lead: "The player's thread.", rest: 'The main thread on Paper; the region that owns the player on Folia and Canvas.' },
	global: { lead: 'The global region.', rest: 'The main thread on Paper; the global region thread on Folia and Canvas.' },
	sender: { lead: "The sender's context.", rest: "A player's own region for players; the global region for the console and command blocks." },
	async: { lead: 'Off every game thread.', rest: 'Blocking work is safe here; the world is not. Hop back with withEntity or withGlobal.' },
	any: { lead: 'Any thread.', rest: 'Safe to call from anywhere; nothing here touches the world.' },
	proxy: { lead: "The proxy's executor.", rest: 'Velocity has no regions and no main thread: only the proxy executor and async work.' },
};
