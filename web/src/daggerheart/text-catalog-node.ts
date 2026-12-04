// Task TX2c: Node-only installer of the shared texts file for tests (vitest setup) and the command-line tools (catalog rewrite,
// inventory, data migration). The browser loads the same file from the host instead (`installHostTexts`).
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { TextCatalog, useTextCatalog } from './text-catalog';

/** The shipped texts file of the repository (`dmmap-daggerheart/texts.json`). */
export const SHIPPED_TEXTS_FILE = fileURLToPath(new URL('../../../dmmap-daggerheart/texts.json', import.meta.url));

/** Reads, validates and installs a texts file as the texts in use; throws naming the file when it is missing or invalid. */
export function installTextsFile(file: string = SHIPPED_TEXTS_FILE): TextCatalog {
  let parsed: unknown;
  try {
    parsed = JSON.parse(readFileSync(file, 'utf8'));
  } catch (error) {
    throw new Error(`The shared texts file ${file} cannot be read: ${(error as Error).message}`);
  }
  const catalog = TextCatalog.from(parsed, file);
  useTextCatalog(catalog);
  return catalog;
}
