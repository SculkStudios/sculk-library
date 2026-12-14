// One module's slice of /api-index.txt, small enough to load whole.
import type { APIRoute, GetStaticPaths } from 'astro';
import { renderModule, repositoryIndexes } from '../../lib/api-index';
import { releasedVersion } from '../../lib/llms';

export const getStaticPaths: GetStaticPaths = () =>
	repositoryIndexes().map((index) => ({ params: { module: index.module }, props: { module: index.module } }));

export const GET: APIRoute = ({ props }) => {
	const index = repositoryIndexes().find((candidate) => candidate.module === props.module);
	if (!index) return new Response('Unknown module', { status: 404 });
	return new Response(renderModule(index, releasedVersion()), { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
};
