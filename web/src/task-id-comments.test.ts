// Comments in web/src (production and tests) carry no plan task IDs ("Task K8", "G3b2", "(3.35.2)"): a comment describes the
// code, and the plan documents are not part of it (docs/DEVELOPMENT.md, "Code conventions"). Strings and data are not checked.
//
// task-id-allowlist.json lists the IDs that were left when the check was introduced, one entry per occurrence ("path token").
// The list only shrinks: an ID that is not listed fails, and so does a listed one that is gone.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { WEB, comments, parse, sourceFiles } from './test-support/typescript-source';

const ALLOW_LIST = 'src/task-id-allowlist.json';
const SELF = 'src/task-id-comments.test.ts';

/** "Task K8", "Task 3.2", bare codes such as "G3a" and "TX2c", and numbered plan steps in parentheses such as "(3.35.2)". */
const ID = /(?<![A-Za-z0-9_.\-#%{$/:\\])(?:[Tt]ask [A-Z]{0,3}[0-9]+(?:\.[0-9]+)*[a-z0-9]*|[A-Z]{1,3}[0-9]+[a-z]?[0-9]?)(?![A-Za-z0-9_])|\([0-9]+\.[0-9]+\.[0-9]+[a-z]?\)/g;
/** Real names with the shape of an ID: formats, hashes, function keys, ports and similar. */
const NAMES = new Set(['MP3', 'ID3', 'ID3v1', 'ID3v2', 'MD5', 'SHA1', 'SHA256', 'UTF8', 'UTF16', 'X509', 'COM1', 'LPT1',
  'F1', 'F2', 'F3', 'F4', 'F5', 'F6', 'F7', 'F8', 'F9', 'F10', 'F11', 'F12', 'V1', 'V2']);
/** SVG path data ("M12 2L2 7"): its commands have the shape of an ID. */
const SVG_PATH = /[MmLlHhVvCcSsQqTtAaZz]\s*-?[0-9.]+(?:[\s,]+-?[0-9.]+)*\s*[MmLlHhVvCcSsQqTtAaZz]\s*-?[0-9]/;

/** The task IDs in a comment. */
export function taskIds(comment: string): string[] {
  if (SVG_PATH.test(comment)) return [];
  return [...comment.matchAll(ID)].map((match) => match[0]).filter((id) => !NAMES.has(id));
}

describe('task IDs in comments', () => {
  const listed = (JSON.parse(readFileSync(join(WEB, ALLOW_LIST), 'utf8')) as { ids: string[] }).ids;

  it('the allow-list is sorted', () => {
    expect(listed).toEqual([...listed].sort());
  });

  it('comments carry no task IDs', () => {
    const found = new Map<string, number[]>();
    for (const path of sourceFiles().filter((file) => file !== SELF)) {
      const text = readFileSync(join(WEB, path), 'utf8');
      // Only a file with an ID-shaped token anywhere needs parsing for its comments; that is a small share of them.
      if (![...text.matchAll(ID)].some((match) => !NAMES.has(match[0]))) continue;
      for (const comment of comments(parse(path, text))) {
        for (const id of taskIds(comment.text)) {
          const entry = `${path} ${id}`;
          found.set(entry, [...(found.get(entry) ?? []), comment.line]);
        }
      }
    }
    const allowed = new Map<string, number>();
    for (const entry of listed) allowed.set(entry, (allowed.get(entry) ?? 0) + 1);
    const report: string[] = [];
    for (const [entry, lines] of found) {
      if (lines.length > (allowed.get(entry) ?? 0)) report.push(`task ID in a comment, describe the code instead: ${entry} at lines ${lines.join(', ')}`);
    }
    for (const [entry, count] of allowed) {
      const left = found.get(entry)?.length ?? 0;
      if (left < count) report.push(`gone, remove ${count - left} entr${count - left === 1 ? 'y' : 'ies'} from ${ALLOW_LIST}: ${entry}`);
    }
    expect(report.join('\n'), 'Task ID check (docs/DEVELOPMENT.md, "Code conventions")').toBe('');
  });

  it('recognises task IDs but not real names', () => {
    expect(taskIds('// Task K8 adds this (G3a), see TX2c and (3.35.2); Task 3.2'))
      .toEqual(['Task K8', 'G3a', 'TX2c', '(3.35.2)', 'Task 3.2']);
    expect(taskIds('/** Reads ID3v2 tags of MP3 files, MD5 of the file, COM1, F2 to rename, colour #A1B2C3. */')).toEqual([]);
    expect(taskIds("// icon path: M12 2L2 7l10 5 10-5-10-5z")).toEqual([]);
    expect(taskIds('// version 1.2, a 3.5 ratio (0.5) and d12 dice')).toEqual([]);
  });

  it('reads comments but not strings, templates or regular expressions', () => {
    const file = parse('example.ts', [
      "const a = 'G3a // in a string';",
      'const b = `${a} /* in a template */ ${a}`;',
      'const c = /\\/\\/ G3b/;',
      '// K8 in a comment',
      'const d = 1; /* M2 */',
      '',
    ].join('\n'));
    expect(comments(file)).toEqual([{ line: 4, text: '// K8 in a comment' }, { line: 5, text: '/* M2 */' }]);
  });
});
