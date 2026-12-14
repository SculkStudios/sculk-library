import { describe, expect, test } from 'bun:test';
import { latestRelease } from './repo-tables';

describe('latestRelease', () => {
	test('skips the Unreleased heading and returns the newest released version', () => {
		const changelog = '# Changelog\n\n## [Unreleased]\n\n## [6.0.0]\n\nText.\n\n## [5.2.0] — "Bridged" — 2026-08-13\n';
		expect(latestRelease(changelog)).toBe('6.0.0');
	});

	test('never returns a pre-release heading', () => {
		expect(latestRelease('## [6.1.0-SNAPSHOT]\n\n## [6.0.1] — 2027-01-02\n')).toBe('6.0.1');
	});

	test('fails when no version has been released', () => {
		expect(() => latestRelease('## [Unreleased]\n')).toThrow();
	});
});
