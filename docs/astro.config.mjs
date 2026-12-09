// @ts-check
import mdx from '@astrojs/mdx';
import { satteri } from '@astrojs/markdown-satteri';
import sitemap from '@astrojs/sitemap';
import expressiveCode from 'astro-expressive-code';
import { defineConfig } from 'astro/config';
import { codeWidthCheck } from './src/lib/code-width.mjs';
import { llmsCheck } from './src/lib/llms-check.mjs';
import { pagefind } from './src/lib/pagefind-integration.mjs';
import sculkTheme from './src/lib/sculk-code-theme.json' with { type: 'json' };

export default defineConfig({
	site: 'https://docs.sculk.studio',
	trailingSlash: 'always',
	build: { format: 'directory' },
	// Pages that moved to the section their sidebar category names.
	redirects: { '/guides/canvas/': '/start/canvas/', '/guides/testing/': '/concepts/testing/' },
	// Expressive Code hooks into Sätteri only when the processor is set explicitly.
	markdown: { processor: satteri() },
	integrations: [
		codeWidthCheck(),
		expressiveCode({
			// Sculk: Catppuccin Mocha's token roles (MIT) at Dracula-like saturation, built for the #121212 block.
			themes: [sculkTheme],
			// A floor, not a lift: every Sculk colour already clears it, so the theme's saturation survives.
			minSyntaxHighlightingColorContrast: 5.5,
			// Long lines wrap, keeping their indentation, instead of running off the column.
			// Shell commands use the plain code frame: a terminal frame adds an empty title bar to every one.
			defaultProps: { wrap: true, preserveIndent: true, overridesByLang: { 'bash,sh,shell,powershell': { frame: 'code' } } },
			styleOverrides: {
				borderRadius: '10px',
				borderColor: 'var(--rule-strong)',
				codeFontFamily: 'var(--mono)',
				// Thin glyphs read faint on a dark ground under Windows rendering; a touch more weight and
				// white plain text keep code as legible as the prose around it.
				codeFontSize: '14.5px',
				codeFontWeight: '450',
				codeForeground: '#ededed',
				codeLineHeight: '1.7',
				uiFontFamily: 'var(--read)',
				frames: {
					editorBackground: 'var(--code-bg)',
					terminalBackground: 'var(--code-bg)',
					editorTabBarBackground: 'var(--code-bar)',
					terminalTitlebarBackground: 'var(--code-bar)',
					editorActiveTabBackground: 'var(--code-bar)',
					editorActiveTabIndicatorTopColor: 'transparent',
					editorActiveTabIndicatorBottomColor: 'var(--text)',
					editorActiveTabForeground: 'var(--text)',
					editorTabBarBorderBottomColor: 'var(--rule)',
					terminalTitlebarBorderBottomColor: 'var(--rule)',
					frameBoxShadowCssValue: 'none',
				},
			},
		}),
		mdx(),
		sitemap({ filter: (page) => !page.includes('/404') }),
		pagefind(),
		llmsCheck(),
	],
});
