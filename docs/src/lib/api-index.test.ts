import { describe, expect, test } from 'bun:test';
import { declarations, renderModule } from './api-index';

const SOURCE = `package studio.sculk.demo

import studio.sculk.annotation.SculkExperimental

/** A greeting service. It says hello. */
@SculkStable
public class Greeter internal constructor(private val prefix: String, public val name: String) : Base("x") {
    /** Greets [who]. */
    public fun greet(who: String = "{not a brace}"): String = "$prefix $who"

    @SculkExperimental
    public suspend fun later(): Unit {}

    internal fun hidden(): Unit {}

    public val size: Int get() = 1
}

@SculkInternal
public object Plumbing {
    public fun run(): Unit {}
}

@SculkExperimental
public enum class Mode { FAST, SLOW }
`;

describe('the API index scanner', () => {
	const { pkg, decls } = declarations(SOURCE);

	test('reads the package and leaves out internal declarations', () => {
		expect(pkg).toBe('studio.sculk.demo');
		expect(decls.map((decl) => decl.signature)).toEqual(['class Greeter : Base', 'enum class Mode']);
	});

	test('hides internal constructors but keeps their public properties as members', () => {
		const members = decls[0].members.map((member) => member.signature);
		expect(members).toContain('val name: String');
		expect(members).toContain('fun greet(who: String = "{not a brace}"): String');
		expect(members).toContain('val size: Int');
		expect(members.some((member) => member.includes('hidden') || member.includes('prefix'))).toBe(false);
	});

	test('flags experimental members of a stable type and keeps the first KDoc sentence', () => {
		const text = renderModule({ module: 'sculk-demo', packages: new Map([[pkg, decls]]) }, '6.0.0');
		expect(text).toContain('suspend fun later(): Unit  [experimental]');
		expect(text).toContain('// A greeting service.');
		expect(text).toContain('enum class Mode  [experimental]');
		expect(text).toContain('FAST');
	});
});
