import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

// Drift guard for the Java host port (dmmt.online.automation): every diagnostic code and message that the TypeScript
// loader path can emit (validate.ts, expression.ts, the texts validator, catalog.ts and assertJson) must be exercised by
// a shared conformance case, so a new or changed check fails here until a case covering it is added to
// validation-conformance.json (and so reaches the Java conformance test too).
const source = (name: string) => readFileSync(new URL(name, import.meta.url), 'utf8');
const fixture = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/validation-conformance.json',
  import.meta.url), 'utf8')) as { cases: Array<{ expect: { diagnostics?: Array<{ code: string; message?: string }> } }> };
const diagnostics = fixture.cases.flatMap(item => item.expect.diagnostics ?? []);

/** Messages (fixed fragments joined by " … ") that no JSON catalog text can reach, with the reason. */
const UNREACHABLE: Record<string, string> = {
  'Expected an expression string': 'the schema requires {expr: string} wherever an expression may appear',
  'Invalid  …  scope': 'bindings only target the results/locals objects that scopeFor always creates',
  'Use either options or optionsFrom, not both': 'the schema oneOf rejects a choice with both first',
  'A choice requires options or optionsFrom': 'the schema oneOf rejects a choice with neither first',
  'The state maximum cannot be negative': 'the schema types state.max as nonnegative first',
  'sides must be a whole number from 2 to 1000': 'the schema types requestChatRoll.sides as an integer from 2 to 1000 first',
  'minimumCount must be a whole number from 0 to 1000': 'the schema types requestChatRoll.minimumCount as an integer from 0 to 1000 first',
  ' …  must be a whole number from  …  to  … ': 'the schema types outgoingDamage proficiency/damageDie as bounded integers first',
  'multiplier must be 2': 'the schema makes outgoingDamage.multiplier the constant 2 first',
  'magic must be true when present': 'the schema makes outgoingDamage.magic the constant true first',
  'maximizeDie must be true when present': 'the schema makes outgoingDamage.maximizeDie the constant true first',
  'combo must be true when present': 'the schema makes outgoingDamage.combo the constant true first',
  'matchingDice must be true when present': 'the schema makes outgoingDamage.matchingDice the constant true first',
  'damage must be magic or physical': 'the schema enumerates requestChatRoll.damage first',
  'spent must be a nonblank label': 'the schema requires requestChatRoll.spent to be a nonblank label first',
  'bonus cannot be negative': 'the schema types requestChatRoll.bonus as a nonnegative count first',
  'submit must be a nonblank label': 'the schema requires requestAmount.submit to be a nonblank label first',
  'outgoingDamage requires at least one setting': 'the schema requires at least two properties on outgoingDamage first',
  ' … : texts must be an object': 'the schema types every texts field as an object first',
  ' … : unknown texts field " … "': 'the schema closes every texts object first',
  ' … : texts. …  must be  … ': 'the schema types every texts field first',
  'Invalid JSON:  … ': 'the message is the parser\'s own; fixtures compare only path and code for code "json"',
  'Expected a JSON value': 'only programmatic (non-JSON) input; parsed JSON text cannot contain it',
  'Cyclic JSON is not supported': 'only programmatic (non-JSON) input; parsed JSON text cannot contain it',
  'Expected a plain JSON object': 'only programmatic (non-JSON) input; parsed JSON text cannot contain it',
  'Sparse arrays are not JSON': 'only programmatic (non-JSON) input; parsed JSON text cannot contain it',
};
/** Codes used only by unreachable messages. */
const UNREACHABLE_CODES = new Set(['scope', 'cycle']);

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
  // reject(path, code, message) in the validator, the mixed loader and assertJson.
  const rejects = [validate, source('./catalog.ts'), source('./diagnostics.ts').split('export function assertJson')[1]]
    .flatMap(text => calls(text, /(?<![.\w])reject\(/g))
    .filter(args => args.length === 3);
  // Messages passed through a parameter: bounds(step, path, context, limit, message).
  const boundsMessages = calls(validate, /this\.bounds\(/g).map(args => args[4]);
  // validateTexts reports its first problem as the 'text' diagnostic message.
  const texts = source('../daggerheart/texts.ts').split('export function validateTexts')[1].split('\nexport function')[0];
  const textMessages = [...calls(texts, /problems\.push\(/g), ...calls(texts, /return \[/g)].map(args => args[0]);
  const expressionSource = source('./expression.ts');
  const expressionMessages = [
    ...calls(expressionSource, /new ExpressionError\(/g),
    ...calls(expressionSource, /(?<![.\w])error\(/g),
  ].map(args => args[0]);

  it('finds the validator calls it guards', () => {
    expect(rejects.length).toBeGreaterThan(100);
    expect(boundsMessages).toHaveLength(4);
    expect(textMessages.length).toBeGreaterThanOrEqual(4);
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
    const missing = [...rejects.map(args => args[2]), ...boundsMessages, ...textMessages, ...expressionMessages]
      .flatMap(literalFragments)
      .filter(fragments => fragments.join('').trim().length > 0)
      .filter(fragments => !Object.hasOwn(UNREACHABLE, fragments.join(' … ')))
      .filter(fragments => !covered(fragments))
      .map(fragments => fragments.join(' … '));
    expect([...new Set(missing)]).toEqual([]);
  });
});
