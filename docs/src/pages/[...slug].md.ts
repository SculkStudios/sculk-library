// /<page>.md beside /<page>/: the page as plain Markdown, for assistants and the Copy page button.
import type { APIRoute } from 'astro';
import { exportedPages } from '../lib/llms';

export async function getStaticPaths() {
	const pages = await exportedPages();
	return [...pages.values()].map((page) => ({ params: { slug: page.id }, props: { markdown: page.markdown } }));
}

export const GET: APIRoute = ({ props }) => new Response(props.markdown as string, { headers: { 'Content-Type': 'text/markdown; charset=utf-8' } });
