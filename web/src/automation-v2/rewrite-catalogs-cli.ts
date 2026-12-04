// `npm run automation:rewrite-catalogs [-- --check]` in `web`; see rewrite-catalogs.ts.
import { main } from './rewrite-catalogs';
import { installTextsFile } from '../daggerheart/text-catalog-node';

// Task TX2c: generated texts read the shared phrases of the shipped texts file.
installTextsFile();
process.exitCode = main(process.argv.slice(2));
