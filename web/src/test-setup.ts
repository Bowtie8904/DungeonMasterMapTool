// Every test reads the shared phrases from the test texts (src/test/resources/test-catalogs/texts.json), never from the shipped
// dmmap-daggerheart/texts.json, so a change of the shipped wording never breaks a test. Test files not yet moved off the production
// data (listed in production-data-allowlist.json) still get the shipped texts until they are migrated.
import { readFileSync } from 'node:fs';
import { relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect } from 'vitest';
import { installTextsFile, SHIPPED_TEXTS_FILE } from './daggerheart/text-catalog-node';
import { TEST_TEXTS_FILE } from './test-support/test-catalogs';

const web = fileURLToPath(new URL('..', import.meta.url));
const allowList = JSON.parse(readFileSync(new URL('./production-data-allowlist.json', import.meta.url), 'utf8')) as { files: string[] };
const testFile = relative(web, expect.getState().testPath ?? '').replace(/\\/g, '/');

installTextsFile(allowList.files.includes(testFile) ? SHIPPED_TEXTS_FILE : TEST_TEXTS_FILE);
