import { it } from 'vitest';
import { readFileSync } from 'node:fs';
import { CATALOG_ROOT, catalogFiles } from './test-catalog';

it('scratch', () => {
  let same = 0; let diff = 0;
  for (const file of catalogFiles()) {
    const text = readFileSync(`${CATALOG_ROOT}${file.category}/${file.stem}.json`, 'utf8').replace(/\r\n/g, '\n');
    const again = JSON.stringify(JSON.parse(text), null, 1) + '\n';
    if (again === text) same++; else { diff++; if (diff < 10) console.log(file.stem, text.length, again.length); }
  }
  console.log('same', same, 'diff', diff);
});
