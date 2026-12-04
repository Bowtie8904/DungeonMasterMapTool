// `npm run automation:migrate-data -- <data folder> [--dry-run]` in `web`; see data-migration.ts.
import { main } from './data-migration';
import { installTextsFile } from '../daggerheart/text-catalog-node';

// Task TX2c: generated texts read the shared phrases of the shipped texts file.
installTextsFile();
process.exitCode = main(process.argv.slice(2));
