// Writes the test texts file src/test/resources/test-catalogs/texts.json from the key list
// src/main/resources/daggerheart/texts-keys.json. Tests on both sides use these texts instead of the shipped
// dmmap-daggerheart/texts.json, so a change of the shipped wording never breaks a test.
//
// Run from the project root or from web/:   node web/scripts/generate-test-texts.mjs   (or: node scripts/generate-test-texts.mjs)
//
// Every text is neutral and derived from its key, so a test can tell which key produced a line:
//   template  "<key>" followed by each allowed placeholder: "report.spent {cost}"
//   plural    "<key>.one ..." and "<key>.many ..." with the same placeholders
//   join      " [<key>] " (used verbatim between items)
// A text already in the file is kept, so a hand-tuned test text survives a rerun; texts of keys that left the list are dropped.
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const keysFile = join(root, 'src', 'main', 'resources', 'daggerheart', 'texts-keys.json');
const textsFile = join(root, 'src', 'test', 'resources', 'test-catalogs', 'texts.json');

const keys = JSON.parse(readFileSync(keysFile, 'utf8')).keys;
const previous = existsSync(textsFile) ? JSON.parse(readFileSync(textsFile, 'utf8')).texts ?? {} : {};

/** The neutral text of `stored` (a key, or a plural key's `.one` / `.many`) with the placeholders of its spec. */
export function neutralText(stored, spec) {
  if (spec.kind === 'join') return ` [${stored}] `;
  return [stored, ...spec.placeholders.map(name => `{${name}}`)].join(' ');
}

const byCodeUnit = (a, b) => (a < b ? -1 : a > b ? 1 : 0);
const texts = {};
for (const key of Object.keys(keys).sort(byCodeUnit)) {
  const spec = keys[key];
  const stored = spec.kind === 'plural' ? [`${key}.one`, `${key}.many`] : [key];
  for (const name of stored) texts[name] = typeof previous[name] === 'string' ? previous[name] : neutralText(name, spec);
}
const sorted = Object.fromEntries(Object.entries(texts).sort(([a], [b]) => byCodeUnit(a, b)));
const text = `${JSON.stringify({ format: 'dmmap-daggerheart-texts', version: 1, texts: sorted }, null, 1)}\n`;
writeFileSync(textsFile, text);
console.log(`Wrote ${Object.keys(sorted).length} test texts to ${textsFile}`);
