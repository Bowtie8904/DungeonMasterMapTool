// `npm run automation:migrate-data -- <data folder> [--dry-run]` in `web`; see data-migration.ts.
import { main } from './data-migration';

process.exitCode = main(process.argv.slice(2));
