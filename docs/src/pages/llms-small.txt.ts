// The pages an assistant should load whole before writing Sculk code.
import type { APIRoute } from 'astro';
import { smallFile } from '../lib/llms';

export const GET: APIRoute = async () => new Response(await smallFile(), { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
