// Runs `npm run build` only when the browser client's inputs changed since the last successful build.
// Maven calls this in generate-resources, so Java-only builds do not pay ~30 s for tsc + vite every time.
// Inputs are compared by content hash, not by timestamp, so branch switches, reverts and copied files are detected.
// To force a rebuild, delete web/dist or web/node_modules/.cache/dmmt-web-build.sha256.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const web = join(dirname(fileURLToPath(import.meta.url)), '..');
const stampFile = join(web, 'node_modules', '.cache', 'dmmt-web-build.sha256');

// Everything `tsc --noEmit && vite build` reads. validate.ts imports the schema from the Java resources.
const inputs = [
  'src',
  'public',
  'scripts',
  'index.html',
  'package.json',
  'package-lock.json',
  'tsconfig.json',
  'vite.config.ts',
  '../src/main/resources/daggerheart/automation-v2.schema.json',
];

// Vitest snapshots are neither type-checked nor bundled.
const IGNORED_DIRECTORIES = new Set(['__snapshots__']);

function listFiles(absolute) {
  if (!existsSync(absolute)) return [];
  if (!statSync(absolute).isDirectory()) return [absolute];
  return readdirSync(absolute, { withFileTypes: true })
    .filter(entry => !(entry.isDirectory() && IGNORED_DIRECTORIES.has(entry.name)))
    .flatMap(entry => listFiles(join(absolute, entry.name)));
}

function inputHash() {
  const hash = createHash('sha256');
  const files = inputs
    .flatMap(input => listFiles(join(web, input)))
    .map(file => relative(web, file).replaceAll('\\', '/'))
    .sort();
  for (const file of files) {
    hash.update(file + '\0');
    hash.update(readFileSync(join(web, file)));
    hash.update('\0');
  }
  return hash.digest('hex');
}

const current = inputHash();
const previous = existsSync(stampFile) ? readFileSync(stampFile, 'utf8').trim() : '';
if (current === previous && existsSync(join(web, 'dist', 'index.html'))) {
  console.log('web: dist matches the current sources, skipping npm run build');
  process.exit(0);
}

const npm = process.platform === 'win32' ? 'npm.cmd' : 'npm';
const result = spawnSync(npm, ['run', 'build'], { cwd: web, stdio: 'inherit', shell: process.platform === 'win32' });
if (result.status !== 0) process.exit(result.status ?? 1);

// Records the inputs hashed before the build: a file edited during the build makes the next build run again.
mkdirSync(dirname(stampFile), { recursive: true });
writeFileSync(stampFile, current + '\n');
