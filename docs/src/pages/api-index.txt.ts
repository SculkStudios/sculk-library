// Every public Sculk declaration as a Kotlin signature, for assistants and grep.
import type { APIRoute } from 'astro';
import { renderIndex, repositoryIndexes } from '../lib/api-index';
import { releasedVersion } from '../lib/llms';

export const GET: APIRoute = () =>
	new Response(renderIndex(repositoryIndexes(), releasedVersion()), { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
