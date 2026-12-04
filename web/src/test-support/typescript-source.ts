// A view of the TypeScript sources for the convention checks (code-size.test.ts, task-id-comments.test.ts): which files are
// production code, the functions of a file with their line spans, and its comments. Files are parsed with the TypeScript
// compiler API, so regular expressions, strings and templates never pass for comments or braces.
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

/** The `web` folder; every path below is relative to it, with forward slashes (`src/app.ts`). */
export const WEB = fileURLToPath(new URL('../..', import.meta.url));

/** Every `.ts` file under `web/src` (declaration files excluded), sorted. */
export function sourceFiles(): string[] {
  const out: string[] = [];
  const walk = (dir: string) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name);
      if (entry.isDirectory()) walk(path);
      else if (entry.name.endsWith('.ts') && !entry.name.endsWith('.d.ts')) out.push(relative(WEB, path).replace(/\\/g, '/'));
    }
  };
  walk(join(WEB, 'src'));
  return out.sort();
}

/** Whether a source file is production code: not a test, not test support and not the test setup. */
export function isProduction(path: string): boolean {
  return !path.endsWith('.test.ts') && !path.startsWith('src/test-support/') && path !== 'src/test-setup.ts';
}

export function parse(path: string, text = readFileSync(join(WEB, path), 'utf8')): ts.SourceFile {
  return ts.createSourceFile(path, text, ts.ScriptTarget.Latest, true);
}

/** The physical line count, as an editor shows it. */
export function lineCount(file: ts.SourceFile): number {
  const lines = file.getLineStarts().length;
  return file.text.endsWith('\n') ? lines - 1 : lines;
}

const lineOf = (file: ts.SourceFile, position: number) => file.getLineAndCharacterOfPosition(position).line + 1;

export interface FunctionSize {
  /** The enclosing named functions and classes and the function's own name, joined by `/`; `~2`, `~3` ... for repeats. */
  name: string;
  lines: number;
}

function propertyName(name: ts.PropertyName | ts.BindingName): string {
  return ts.isIdentifier(name) || ts.isPrivateIdentifier(name) || ts.isStringLiteral(name) || ts.isNumericLiteral(name)
    ? name.text : '[computed]';
}

/** The name of a function-like node: its own, the variable or property it is assigned to, or the call it is passed to. */
function functionName(node: ts.FunctionLikeDeclaration): string {
  if (ts.isConstructorDeclaration(node)) return 'constructor';
  if (node.name) return (ts.isGetAccessor(node) ? 'get ' : ts.isSetAccessor(node) ? 'set ' : '') + propertyName(node.name);
  const parent = node.parent;
  if (ts.isVariableDeclaration(parent) || ts.isPropertyAssignment(parent) || ts.isPropertyDeclaration(parent)) {
    return propertyName(parent.name);
  }
  if (ts.isCallExpression(parent) || ts.isNewExpression(parent)) {
    const callee = parent.expression;
    const calleeName = ts.isPropertyAccessExpression(callee) ? callee.name.text : ts.isIdentifier(callee) ? callee.text : 'call';
    return `${calleeName}()`;
  }
  return '<anonymous>';
}

/**
 * Every function with a body (declarations, methods, accessors, constructors, function expressions and arrow functions),
 * measured from its first line (without leading comments) to its last. A nested function also counts towards the
 * enclosing one, as in ESLint's `max-lines-per-function`.
 */
export function functionSizes(file: ts.SourceFile): FunctionSize[] {
  const sizes: FunctionSize[] = [];
  const seen = new Map<string, number>();
  const visit = (node: ts.Node, path: string[]) => {
    let inner = path;
    if (ts.isFunctionLike(node) && 'body' in node && node.body) {
      const fn = node as ts.FunctionLikeDeclaration;
      const name = [...path, functionName(fn)].join('/');
      const count = (seen.get(name) ?? 0) + 1;
      seen.set(name, count);
      sizes.push({ name: count === 1 ? name : `${name}~${count}`, lines: lineOf(file, fn.end) - lineOf(file, fn.getStart(file)) + 1 });
      inner = [...path, functionName(fn)];
    } else if (ts.isClassLike(node)) {
      inner = [...path, node.name?.text ?? '<class>'];
    }
    ts.forEachChild(node, (child) => visit(child, inner));
  };
  visit(file, []);
  return sizes;
}

export interface Comment {
  line: number;
  /** The comment including its delimiters. */
  text: string;
}

/** The literal tokens of a file (strings, templates, regular expressions) as sorted [start, end) ranges. */
function literalRanges(file: ts.SourceFile): Array<[number, number]> {
  const ranges: Array<[number, number]> = [];
  const visit = (node: ts.Node) => {
    if (ts.isStringLiteralLike(node) || ts.isRegularExpressionLiteral(node) || ts.isTemplateLiteralToken(node)
      || node.kind === ts.SyntaxKind.TemplateHead) {
      ranges.push([node.getStart(file), node.end]);
    }
    ts.forEachChild(node, visit);
  };
  visit(file);
  return ranges.sort((a, b) => a[0] - b[0]);
}

/** Every comment of a file: `//` and `/* ... *\/` outside string, template and regular-expression literals. */
export function comments(file: ts.SourceFile): Comment[] {
  const text = file.text;
  const literals = literalRanges(file);
  const out: Comment[] = [];
  let next = 0;
  for (let i = text.indexOf('/'); i >= 0; i = text.indexOf('/', i)) {
    while (next < literals.length && literals[next][1] <= i) next++;
    if (next < literals.length && literals[next][0] <= i) {
      i = literals[next][1];
      continue;
    }
    const kind = text[i + 1];
    if (kind !== '/' && kind !== '*') {
      i++;
      continue;
    }
    const close = kind === '/' ? text.indexOf('\n', i) : text.indexOf('*/', i + 2);
    const end = close < 0 ? text.length : kind === '/' ? close : close + 2;
    out.push({ line: lineOf(file, i), text: text.slice(i, end).replace(/\r$/, '') });
    i = end;
  }
  return out;
}
