import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

// Drift guard for the Java host port (dmmt.online.automation): every diagnostic code and message that validate.ts and
// expression.ts can emit must be exercised by a shared conformance case, so a new or changed check fails here until a
// case covering it is added to validation-conformance.json (and so reaches the Java conformance test too).
const source = (name: string) => readFileSync(new URL(name, import.meta.url), 'utf8');
const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/validation-conformance.json',
  import.meta.url), 'utf8')) as { cases: Array<{ expect: { diagnostics?: Array<{ code: string; message?: string }> } }> };
const diagnostics = fixture.cases.flatMap(item => item.expect.diagnostics ?? []);

/** Messages (fixed fragments joined by " … ") that the shared schema makes unreachable, with the reason. */
const UNREACHABLE: Record<string, string> = {
  'Expected an expression string': 'the schema requires {expr: string} wherever an expression may appear',
  'Invalid  …  scope': 'bindings only target the results/locals objects that scopeFor always creates',
  'Use either options or optionsFrom, not both': 'the schema oneOf rejects a choice with both first',
  'A choice requires options or optionsFrom': 'the schema oneOf rejects a choice with neither first',
  'Expression exceeds 4096 characters': 'the schema caps expr at 4096 characters first',
};
/** Codes used only by unreachable messages. */
const UNREACHABLE_CODES = new Set(['scope']);

/** Splits a call's argument list, respecting strings, template literals and nested brackets. */
function callArguments(text: string, open: number): string[] {
  const args: string[] = [];
  let depth = 0;
  let start = open + 1;
  for (let i = open + 1; i < text.length; i++) {
    const c = text[i];
    if (c === "'" || c === '"') {
      i++;
      while (text[i] !== c) i += text[i] === '\\' ? 2 : 1;
    } else if (c === '`') {
      i++;
      let nested = 0;
      while (text[i] !== '`' || nested > 0) {
        if (text[i] === '\\') i++;
        else if (text[i] === '$' && text[i + 1] === '{') { nested++; i++; }
        else if (text[i] === '}' && nested > 0) nested--;
        i++;
      }
    } else if ('([{'.includes(c)) depth++;
    else if (')]}'.includes(c)) {
      if (depth === 0) { args.push(text.slice(start, i).trim()); return args; }
      depth--;
    } else if (c === ',' && depth === 0) { args.push(text.slice(start, i).trim()); start = i + 1; }
  }
  throw new Error('Unterminated call');
}

/**
 * The fixed text fragments of every top-level string or template literal in an expression, one entry per literal.
 * Template substitutions (which may nest further templates) separate fragments and are not scanned themselves.
 */
function literalFragments(expression: string): string[][] {
  const literals: string[][] = [];
  let i = 0;
  const quoted = (quote: string): string => {
    let text = '';
    i++;
    while (expression[i] !== quote) {
      if (expression[i] === '\\') i++;
      text += expression[i++];
    }
    return text;
  };
  const substitution = (): void => {
    let depth = 1;
    i += 2;
    while (depth > 0) {
      const c = expression[i];
      if (c === "'" || c === '"') quoted(c);
      else if (c === '`') { i++; template(); }
      else if (c === '{') depth++;
      else if (c === '}') depth--;
      i++;
    }
  };
  const template = (): string[] => {
    const parts = [''];
    while (expression[i] !== '`') {
      if (expression[i] === '\\') { parts[parts.length - 1] += expression[i + 1]; i += 2; }
      else if (expression[i] === '$' && expression[i + 1] === '{') { substitution(); parts.push(''); }
      else parts[parts.length - 1] += expression[i++];
    }
    return parts;
  };
  while (i < expression.length) {
    const c = expression[i];
    if (c === "'") literals.push([quoted("'")]);
    else if (c === '`') { i++; literals.push(template()); }
    i++;
  }
  return literals;
}

function calls(text: string, callee: RegExp): string[][] {
  const result: string[][] = [];
  for (const match of text.matchAll(callee)) result.push(callArguments(text, match.index! + match[0].length - 1));
  return result;
}

/** A diagnostic message contains every fragment, in order. */
const covered = (fragments: string[]) => diagnostics.some(diagnostic => {
  let from = 0;
  for (const fragment of fragments) {
    const at = diagnostic.message?.indexOf(fragment, from) ?? -1;
    if (at < 0) return false;
    from = at + fragment.length;
  }
  return true;
});

describe('conformance fixtures cover every validator diagnostic', () => {
  // requireEnvelope belongs to convertV1Catalog, not to loadCatalogSources, which the shared cases exercise.
  const validate = source('./validate.ts').split('export function requireEnvelope')[0];
  const rejects = calls(validate, /\breject\(/g);
  const expressionSource = source('./expression.ts');
  const expressionMessages = [
    ...calls(expressionSource, /new ExpressionError\(/g),
    ...calls(expressionSource, /(?<![.\w])error\(/g),
  ].map(args => args[0]);

  it('finds the validator calls it guards', () => {
    expect(rejects.length).toBeGreaterThan(80);
    expect(expressionMessages.length).toBeGreaterThan(30);
    expect(literalFragments('`${a} expects ${b ? c : `${d}-${e}`} arguments`')).toEqual([['', ' expects ', ' arguments']]);
  });

  it('covers every code that validate.ts rejects with, plus schema diagnostics', () => {
    const codes = new Set(rejects.map(args => /^'([^']+)'$/.exec(args[1])?.[1]).filter((code): code is string => !!code));
    codes.add('schema');
    const missing = [...codes].filter(code => !UNREACHABLE_CODES.has(code) && !diagnostics.some(diagnostic => diagnostic.code === code));
    expect(missing).toEqual([]);
  });

  it('covers every message that validate.ts and expression.ts can emit', () => {
    const missing = [...rejects.map(args => args[2]), ...expressionMessages]
      .flatMap(literalFragments)
      .filter(fragments => fragments.join('').trim().length > 0)
      .filter(fragments => !Object.hasOwn(UNREACHABLE, fragments.join(' … ')))
      .filter(fragments => !covered(fragments))
      .map(fragments => fragments.join(' … '));
    expect([...new Set(missing)]).toEqual([]);
  });
});
