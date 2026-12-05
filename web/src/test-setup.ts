// Every test reads the shared phrases from the test texts (src/test/resources/test-catalogs/texts.json), never from the shipped
// texts of the production catalogs, so a change of the shipped wording never breaks a test.
import { installTextsFile } from './daggerheart/text-catalog-node';
import { TEST_TEXTS_FILE } from './test-support/test-catalogs';

installTextsFile(TEST_TEXTS_FILE);
