// `npm run automation:rewrite-catalogs [-- --check]` in `web`; see rewrite-catalogs.ts.
import { main } from './rewrite-catalogs';

process.exitCode = main(process.argv.slice(2));
