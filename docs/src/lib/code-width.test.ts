import { describe, expect, test } from 'bun:test';
import { columns, contentProblems, fenceProblems, MAX_COLUMNS } from './code-width.mjs';

const line = (width: number) => 'x'.repeat(width);

describe('the code width check', () => {
	test('accepts a line of exactly the limit', () => {
		expect(fenceProblems(`\`\`\`kotlin\n${line(MAX_COLUMNS)}\n\`\`\``)).toEqual([]);
	});

	test('reports a line one column past the limit with its line number', () => {
		expect(fenceProblems(`Prose.\n\n\`\`\`kotlin\n${line(MAX_COLUMNS + 1)}\n\`\`\``)).toEqual([
			{ line: 4, problem: `${MAX_COLUMNS + 1} columns, over ${MAX_COLUMNS}` },
		]);
	});

	test('ignores long prose outside fences', () => {
		expect(fenceProblems(`${line(200)}\n\n\`\`\`sh\nok\n\`\`\``)).toEqual([]);
	});

	test('counts a tab as four columns', () => {
		expect(columns('\tx')).toBe(5);
		expect(fenceProblems(`\`\`\`kotlin\n\t${line(MAX_COLUMNS - 3)}\n\`\`\``)).toHaveLength(1);
	});

	test('measures an indented fence from its own indentation', () => {
		const indented = `1. Step.\n\n   \`\`\`kotlin\n   ${line(MAX_COLUMNS)}\n   \`\`\``;
		expect(fenceProblems(indented)).toEqual([]);
	});

	test('reports a fence without a language, including one with only meta', () => {
		expect(fenceProblems('```\nls\n```')).toEqual([{ line: 1, problem: 'a fence without a language' }]);
		expect(fenceProblems('``` title="x.sh"\nls\n```')).toHaveLength(1);
	});

	test('lets an opted-out fence keep an unbreakable line', () => {
		expect(fenceProblems(`\`\`\`sh long-lines\ncurl https://example.com/${line(MAX_COLUMNS)}\n\`\`\``)).toEqual([]);
		expect(fenceProblems(`\`\`\`sh longer-lines\n${line(MAX_COLUMNS + 1)}\n\`\`\``)).toHaveLength(1);
	});

	test('reads a longer fence through a shorter one inside it', () => {
		const nested = `\`\`\`\`md\n\`\`\`kotlin\nval x = 1\n\`\`\`\n${line(MAX_COLUMNS + 1)}\n\`\`\`\``;
		expect(fenceProblems(nested)).toEqual([{ line: 5, problem: `${MAX_COLUMNS + 1} columns, over ${MAX_COLUMNS}` }]);
	});

	test('finds no problem in the published pages', () => {
		expect(contentProblems('src/content/docs')).toEqual([]);
	});
});
