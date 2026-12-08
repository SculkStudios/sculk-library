// The API index: every public Sculk declaration as a Kotlin signature with its stability marker and
// the first sentence of its KDoc, read from the module sources when the site is built. Explicit API
// mode makes `public` mandatory on public declarations, so the keyword is what this scanner trusts;
// a member inherits the marker of the declaration that holds it, and @SculkInternal ones are left out.
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';

export type Marker = 'stable' | 'experimental' | 'internal';

export interface Declaration {
	/** The Kotlin signature without visibility, on one line. */
	signature: string;
	marker: Marker;
	summary: string;
	members: Declaration[];
}

export interface ModuleIndex {
	module: string;
	packages: Map<string, Declaration[]>;
}

interface Doc {
	end: number;
	text: string;
}

interface Source {
	/** The source with comments blanked out; offsets match the original. */
	code: string;
	/** [code] with string and character literal contents blanked too, for finding structure. */
	mask: string;
	docs: Doc[];
}

/** Blanks comments (and, in the mask, literal contents), keeping every offset and line break. */
export function scan(text: string): Source {
	const code = text.split('');
	const mask = text.split('');
	const docs: Doc[] = [];
	const blank = (target: string[], from: number, to: number) => {
		for (let k = from; k < to; k++) if (target[k] !== '\n') target[k] = ' ';
	};
	let i = 0;
	while (i < text.length) {
		const two = text.slice(i, i + 2);
		if (two === '//') {
			const end = text.indexOf('\n', i);
			const stop = end < 0 ? text.length : end;
			blank(code, i, stop);
			blank(mask, i, stop);
			i = stop;
		} else if (two === '/*') {
			let depth = 0;
			let j = i;
			while (j < text.length) {
				if (text.startsWith('/*', j)) {
					depth++;
					j += 2;
				} else if (text.startsWith('*/', j)) {
					depth--;
					j += 2;
					if (depth === 0) break;
				} else j++;
			}
			if (text.startsWith('/**', i)) docs.push({ end: j, text: text.slice(i + 3, j - 2) });
			blank(code, i, j);
			blank(mask, i, j);
			i = j;
		} else if (text.startsWith('"""', i)) {
			const end = text.indexOf('"""', i + 3);
			let stop = end < 0 ? text.length : end + 3;
			while (text[stop] === '"') stop++;
			blank(mask, i + 3, stop - 3);
			i = stop;
		} else if (text[i] === '"' || text[i] === "'") {
			const quote = text[i];
			let j = i + 1;
			let braces = 0;
			while (j < text.length && text[j] !== '\n') {
				if (text[j] === '\\') j += 2;
				else if (quote === '"' && text.startsWith('${', j)) {
					braces++;
					j += 2;
				} else if (braces > 0 && text[j] === '}') {
					braces--;
					j++;
				} else if (braces === 0 && text[j] === quote) break;
				else j++;
			}
			blank(mask, i + 1, j);
			i = j + 1;
		} else i++;
	}
	return { code: code.join(''), mask: mask.join(''), docs };
}

const MARKERS: Record<string, Marker> = { SculkStable: 'stable', SculkExperimental: 'experimental', SculkInternal: 'internal' };
const CLASSLIKE = /\b(class|interface|object)\b/;

interface Frame {
	/** False inside function bodies and non-public types: nothing there is API. */
	visible: boolean;
	marker: Marker;
	into?: Declaration[];
	enumEntries?: boolean;
}

/** Public declarations of one Kotlin file, nested by the type that holds them. */
export function declarations(text: string): { pkg: string; decls: Declaration[] } {
	const source = scan(text);
	const { code, mask } = source;
	const pkg = /^\s*package\s+([\w.]+)/m.exec(code)?.[1] ?? '';
	const fileMarker = MARKERS[/@file:(Sculk\w+)/.exec(code)?.[1] ?? ''];
	const top: Declaration[] = [];
	const frames: Frame[] = [{ visible: true, marker: fileMarker ?? 'stable', into: top }];
	let pending: Frame | null = null;
	let parens = 0;
	let i = 0;
	while (i < mask.length) {
		const c = mask[i];
		const frame = frames[frames.length - 1];
		if (c === '(' || c === '[') parens++;
		else if (c === ')' || c === ']') parens--;
		else if (c === '{') {
			frames.push(pending ?? { visible: false, marker: frame.marker });
			const opened = frames[frames.length - 1];
			pending = null;
			if (opened.enumEntries && opened.into) i = enumEntries(source, i + 1, opened.into, opened.marker) - 1;
		} else if (c === '}') {
			if (frames.length > 1) frames.pop();
		} else if (frame.visible && parens === 0 && /[a-z]/.test(c) && !/[\w$]/.test(mask[i - 1] ?? ' ') && /^(public|protected)\s/.test(mask.slice(i, i + 10))) {
			const { end, stop } = signatureEnd(mask, i);
			const raw = code.slice(i, end);
			const marker = markerBefore(code, i) ?? frame.marker;
			const classlike = CLASSLIKE.test(headOf(raw));
			const signature = classlike ? withoutSuperArguments(normalise(raw)) : normalise(raw);
			const decl: Declaration = { signature, marker, summary: summaryBefore(source, i), members: classlike ? hiddenConstructorProperties(raw, marker) : [] };
			if (marker !== 'internal' && frame.into) frame.into.push(decl);
			if (stop === '{') {
				pending = classlike
					? { visible: marker !== 'internal', marker, into: decl.members, enumEntries: /\benum\s+class\b/.test(headOf(raw)) }
					: { visible: false, marker };
			}
			i = end;
			continue;
		}
		i++;
	}
	return { pkg, decls: top };
}

/** The keywords and name of a declaration, before its parameters. */
function headOf(raw: string): string {
	return raw.split(/[(<:=]/)[0];
}

/** Where the signature starting at [start] ends, and the character that ended it. */
function signatureEnd(mask: string, start: number): { end: number; stop: string } {
	let depth = 0;
	let angles = 0;
	let i = start;
	while (i < mask.length) {
		const c = mask[i];
		if (c === '(' || c === '[') depth++;
		else if (c === ')' || c === ']') depth--;
		else if (c === '-' && mask[i + 1] === '>') {
			i += 2;
			continue;
		} else if (c === '<') angles++;
		else if (c === '>' && angles > 0) angles--;
		else if (depth === 0 && angles === 0) {
			if (c === '{') return { end: i, stop: '{' };
			if (c === '=' && !/[=!<>]/.test(mask[i - 1]) && mask[i + 1] !== '=') return { end: i, stop: '=' };
			if (c === '}') return { end: i, stop: '}' };
			if (c === '\n') {
				const before = mask.slice(start, i).trimEnd();
				const after = mask.slice(i + 1).trimStart();
				const continues = /[,:(]$/.test(before) || /^(:|,|\.|where\b|->|by\b)/.test(after);
				if (!continues) return { end: i, stop: '\n' };
			}
		}
		i++;
	}
	return { end: mask.length, stop: '' };
}

/** The stability annotation written on the declaration at [start], on its line or the lines above. */
function markerBefore(code: string, start: number): Marker | undefined {
	const lineStart = code.lastIndexOf('\n', start - 1) + 1;
	const found: string[] = [code.slice(lineStart, start)];
	let cursor = lineStart - 1;
	while (cursor > 0) {
		const from = code.lastIndexOf('\n', cursor - 1) + 1;
		const line = code.slice(from, cursor).trim();
		if (line.startsWith('@')) found.push(line);
		else if (line !== '') break;
		cursor = from - 1;
	}
	const marker = /@(?:\w+:)?(SculkStable|SculkExperimental|SculkInternal)\b/.exec(found.join(' '))?.[1];
	return marker ? MARKERS[marker] : undefined;
}

/** The first sentence of the KDoc right above the declaration at [start]. */
function summaryBefore(source: Source, start: number): string {
	const lineStart = source.code.lastIndexOf('\n', start - 1) + 1;
	const doc = source.docs.filter((d) => d.end <= lineStart).at(-1);
	if (!doc) return '';
	const between = source.code.slice(doc.end, lineStart);
	if (!between.split('\n').every((line) => line.trim() === '' || line.trim().startsWith('@'))) return '';
	const prose = doc.text
		.split('\n')
		.map((line) => line.replace(/^\s*\*\s?/, '').trim())
		.join(' ')
		.split(/\s@\w+/)[0]
		.replace(/\[([^\]]+)]\[[^\]]+]/g, '$1')
		.replace(/\[([^\]]+)]/g, '$1')
		.replace(/\s+/g, ' ')
		.trim();
	const sentence = /^(.+?[.!?])(\s|$)/.exec(prose)?.[1] ?? prose;
	return sentence.length > 200 ? `${sentence.slice(0, 197)}...` : sentence;
}

/** `class A(x: Int) : B(x), C` reads as `class A(x: Int) : B, C`: the arguments passed up are not API. */
function withoutSuperArguments(signature: string): string {
	let depth = 0;
	for (let i = 0; i < signature.length; i++) {
		const c = signature[i];
		if (c === '(' || c === '<') depth++;
		else if (c === ')' || (c === '>' && signature[i - 1] !== '-')) depth--;
		else if (c === ':' && depth === 0) return signature.slice(0, i) + stripParens(signature.slice(i));
	}
	return signature;
}

function stripParens(text: string): string {
	let out = '';
	let depth = 0;
	for (const c of text) {
		if (c === '(') depth++;
		else if (c === ')') depth--;
		else if (depth === 0) out += c;
	}
	return out;
}

/** The public properties a non-public primary constructor declares: still API, though the constructor is not. */
function hiddenConstructorProperties(raw: string, marker: Marker): Declaration[] {
	const open = /\b(?:private|internal|protected) constructor\s*\(/.exec(raw);
	if (!open) return [];
	const params: string[] = [];
	let depth = 0;
	let current = '';
	for (let i = open.index + open[0].length; i < raw.length; i++) {
		const c = raw[i];
		if ((c === ')' || c === '>' || c === ']') && depth === 0) break;
		if (c === '(' || c === '<' || c === '[') depth++;
		else if ((c === ')' || c === ']' || (c === '>' && raw[i - 1] !== '-')) && depth > 0) depth--;
		if (c === ',' && depth === 0) {
			params.push(current);
			current = '';
		} else current += c;
	}
	params.push(current);
	return params
		.map((param) => param.replace(/\s+/g, ' ').trim())
		.filter((param) => /^(@\S+\s+)*public (val|var) /.test(param))
		.map((param) => ({ signature: normalise(param.split(/\s=\s/)[0]), marker, summary: '', members: [] }));
}

/** Removes a non-public primary constructor and a secondary constructor's delegation call. */
function withoutHiddenCalls(signature: string): string {
	const cut = (text: string, pattern: RegExp): string => {
		const match = pattern.exec(text);
		if (!match) return text;
		let depth = 0;
		let i = match.index + match[0].length - 1;
		for (; i < text.length; i++) {
			if (text[i] === '(') depth++;
			else if (text[i] === ')' && --depth === 0) break;
		}
		return cut(text.slice(0, match.index) + text.slice(i + 1), pattern);
	};
	return cut(cut(signature, /\s*\b(?:private|internal|protected) constructor\s*\(/), /\s*:\s*(?:this|super)\(/);
}

function normalise(raw: string): string {
	return withoutHiddenCalls(raw)
		.replace(/@(?:\w+:)?[A-Za-z][\w.]*(\([^()]*\))?\s*/g, '')
		.replace(/\bpublic\s+/g, '')
		.replace(/\s+constructor\s*\(/, '(')
		.replace(/\b(private|internal) (val|var) /g, '')
		.replace(/\s+/g, ' ')
		.replace(/\(\s+/g, '(')
		.replace(/,?\s*\)/g, ')')
		.replace(/\s+by\b.*$/, '')
		.replace(/\s+get\(\)\s*$/, '')
		.trim();
}

/** Enum entries from just inside the body to the first `;` or the closing brace. Returns where they end. */
function enumEntries(source: Source, from: number, into: Declaration[], marker: Marker): number {
	const { mask, code } = source;
	let depth = 0;
	let segmentStart = from;
	let i = from;
	const flush = (end: number) => {
		const name = /^\s*(?:@\w+(?:\([^)]*\))?\s*)*([A-Z_][A-Z0-9_]*)\b/.exec(mask.slice(segmentStart, end))?.[1];
		if (name) {
			const at = mask.indexOf(name, segmentStart);
			into.push({ signature: name, marker, summary: summaryBefore(source, at), members: [] });
		}
	};
	while (i < mask.length) {
		const c = mask[i];
		if (c === '(' || c === '{') depth++;
		else if ((c === ')' || c === '}') && depth > 0) depth--;
		else if (depth === 0 && (c === ',' || c === ';' || c === '}')) {
			flush(i);
			segmentStart = i + 1;
			if (c !== ',') return c === '}' ? i : i + 1;
		}
		i++;
	}
	void code;
	return i;
}

/** Every module directory at the repository root that holds Kotlin sources. */
export function moduleIndexes(root = resolve(process.cwd(), '..')): ModuleIndex[] {
	const modules = readdirSync(root)
		.filter((name) => name.startsWith('sculk-') && existsSync(join(root, name, 'src/main/kotlin')))
		.sort();
	return modules
		.map((module) => {
			const packages = new Map<string, Declaration[]>();
			for (const file of kotlinFiles(join(root, module, 'src/main/kotlin'))) {
				const { pkg, decls } = declarations(readFileSync(file, 'utf8').replace(/\r\n/g, '\n'));
				if (decls.length > 0) packages.set(pkg, [...(packages.get(pkg) ?? []), ...decls]);
			}
			return { module, packages };
		})
		.filter((index) => index.packages.size > 0);
}

function kotlinFiles(dir: string): string[] {
	return readdirSync(dir)
		.sort()
		.flatMap((name) => {
			const path = join(dir, name);
			if (statSync(path).isDirectory()) return kotlinFiles(path);
			return name.endsWith('.kt') ? [path] : [];
		});
}

let cached: ModuleIndex[] | undefined;

/** The repository's module indexes, scanned once per build. */
export function repositoryIndexes(): ModuleIndex[] {
	cached ??= moduleIndexes();
	return cached;
}

/** One module's index as text. */
export function renderModule(index: ModuleIndex, version: string): string {
	const lines = [`# ${index.module} (studio.sculk:${index.module}:${version})`, ''];
	for (const [pkg, decls] of [...index.packages.entries()].sort(([a], [b]) => a.localeCompare(b))) {
		lines.push(`## package ${pkg}`, '');
		const render = (decl: Declaration, indent: string, parentMarker: Marker | null) => {
			const flag = decl.marker === 'experimental' && parentMarker !== 'experimental' ? '  [experimental]' : '';
			lines.push(`${indent}${decl.signature}${flag}`);
			if (decl.summary) lines.push(`${indent}  // ${decl.summary}`);
			for (const member of decl.members) render(member, `${indent}    `, decl.marker);
		};
		for (const decl of decls) render(decl, '', null);
		lines.push('');
	}
	return lines.join('\n');
}

/** The whole index: a header explaining the format, then every module. */
export function renderIndex(indexes: ModuleIndex[], version: string): string {
	const header = [
		`# Sculk Studio API index, ${version}`,
		'',
		'Every public declaration in the Sculk modules, as a Kotlin signature, generated from the sources when the docs site is built.',
		'Members are indented under the type that declares them. Declarations are @SculkStable unless marked [experimental]',
		'(@SculkExperimental: opt in with @OptIn(SculkExperimental::class)); @SculkInternal declarations are left out.',
		'A line starting with // is the first sentence of the KDoc. If a function is not listed here, it does not exist.',
		'',
	];
	return [...header, ...indexes.map((index) => renderModule(index, version))].join('\n');
}
