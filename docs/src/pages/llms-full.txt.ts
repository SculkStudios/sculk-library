// Every published page in sidebar order, in one file.
import type { APIRoute } from 'astro';
import { fullFile } from '../lib/llms';

export const GET: APIRoute = async () => new Response(await fullFile(), { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
