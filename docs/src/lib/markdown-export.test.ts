import { describe, expect, test } from 'bun:test';
import { leaks, mdxToMarkdown, pageMarkdown } from './markdown-export';

const options = { pageIds: new Set(['guides/text', 'start/installation']) };

describe('the Markdown export', () => {
	test('drops import lines and MDX comments but keeps imports inside code', () => {
		const body = "import { Aside } from '~/components/mdx';\n{/* checked against 1.0 */}\n\n```kotlin\nimport studio.sculk.text.Text\n```";
		expect(mdxToMarkdown(body, options)).toBe('```kotlin\nimport studio.sculk.text.Text\n```');
	});

	test('turns an aside into a labelled blockquote', () => {
		const body = '<Aside type="caution" title="Experimental">\n  Opt in first.\n  Then call it.\n</Aside>';
		expect(mdxToMarkdown(body, options)).toBe('> **Experimental:** Opt in first.\n> Then call it.');
	});

	test('unwraps steps and keeps the list and its code', () => {
		const body = '<Steps>\n\n1. Clone.\n\n   ```sh\n   git clone x\n   ```\n\n</Steps>';
		expect(mdxToMarkdown(body, options)).toBe('1. Clone.\n\n   ```sh\n   git clone x\n   ```');
	});

	test('gives each tab its label', () => {
		const body = '<Tabs>\n<TabItem label="Gradle">\nA\n</TabItem>\n<TabItem label="Maven">\nB\n</TabItem>\n</Tabs>';
		expect(mdxToMarkdown(body, options)).toBe('**Gradle**\n\nA\n\n**Maven**\n\nB');
	});

	test('points site links at Markdown and leaves links in code alone', () => {
		const body = 'See [text](/guides/text/#templates), the [API](/api/) and `[x](/guides/text/)`.';
		expect(mdxToMarkdown(body, options)).toBe(
			'See [text](https://docs.sculk.studio/guides/text.md#templates), the [API](https://docs.sculk.studio/api/) and `[x](/guides/text/)`.',
		);
	});

	test('fails on a component it cannot map', () => {
		expect(() => mdxToMarkdown('<Mystery>\nx\n</Mystery>', options)).toThrow(/Mystery/);
		expect(() => mdxToMarkdown('<Widget />', options)).toThrow(/Widget/);
	});

	test('puts the page metadata in the header', () => {
		const markdown = pageMarkdown(
			{ id: 'guides/text', title: 'Text', description: 'Render MiniMessage.', module: 'sculk-text', runs: 'any', body: 'Body.' },
			options,
		);
		expect(markdown).toBe(
			'# Text\n\n> Render MiniMessage.\n\nSource: https://docs.sculk.studio/guides/text/\nModule: sculk-text\nRuns on: Any thread. Safe to call from anywhere; nothing here touches the world.\n\nBody.\n',
		);
	});

	test('reports JSX left outside code but not generics in code', () => {
		expect(leaks('Use `List<String>` here.\n\n```kotlin\nval x = listOf<Aside>()\n```')).toEqual([]);
		expect(leaks('<Aside>\nleft over\n</Aside>')).toHaveLength(2);
	});
});
