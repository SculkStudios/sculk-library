// One sidebar section per file, for an assistant that needs a topic rather than the whole site.
import type { APIRoute } from 'astro';
import { categoryPages, concatenate } from '../lib/llms';
import { CATEGORIES } from '../lib/nav';

export function getStaticPaths() {
	return CATEGORIES.map((category) => ({ params: { section: category.id } }));
}

export const GET: APIRoute = async ({ params }) =>
	new Response(concatenate(await categoryPages(params.section as string)), { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
