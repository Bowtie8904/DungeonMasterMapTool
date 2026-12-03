// `npm run catalogs:split -- [<catalog folder>] [--no-backup]` in `web` (task C1; see catalog-folders.ts and
// docs/DAGGERHEART_DATA.md, "Catalog layout"). Converts every old single-file category (`<category>.json`) of the folder
// (default: the maintained dmmap-daggerheart) to its per-entry folder, exactly as the host does on its first read, and keeps
// each old file as `<category>.json.single-file.bak` unless `--no-backup` (for a folder under version control). The app
// must not be running. A file that cannot be laid out (duplicate or missing ids) is reported and left as it is.
import { catalogSources, splitSingleFile } from './catalog-folders';
import { CATALOG_DIRECTORY } from './rewrite-catalogs';

const args = process.argv.slice(2).filter(arg => arg !== '--');
const root = args.find(arg => !arg.startsWith('--')) ?? CATALOG_DIRECTORY;
const backup = !args.includes('--no-backup');
let failed = 0;
for (const source of catalogSources(root)) {
  if (source.ignored) console.log(`${source.ignored}: ignored, the folder ${source.path} wins; move the old file aside`);
  if (source.kind !== 'file') continue;
  try {
    console.log(`${source.path} -> ${splitSingleFile(root, source.category, { backup })}`);
  } catch (error) {
    failed++;
    console.error(`${source.path}: not converted: ${(error as Error).message}`);
  }
}
process.exitCode = failed ? 1 : 0;
