# Online Play browser client

This is the browser client served by the Dungeon Master Map Tool desktop app. Players normally open the address provided by the DM; this folder is not a separate hosting service. The client uses TypeScript, Canvas 2D and Vite.

## Development

From this directory:

```sh
npm ci
npm run dev
npm test
npm run build
```

The DM-hosted client is served from the Java application's classpath. After changing browser code or assets, run `mvn process-resources` from the repository root before launching the Java app. It runs `npm run build` (output in `dist/`, git-ignored; `npm ci` too on a fresh checkout) and copies the result to `target/classes/web`. The built bundle is never committed. `mvn -Dskip.web ...` skips the browser build when `dist/` is already current.

Catalog and automation data are maintained in `../dmmap-daggerheart`; see [the data format reference](../docs/DAGGERHEART_DATA.md). Those files are the source of truth: edit them in the catalog editor (or by hand in the host's layout) and nothing regenerates them. `npm test` checks that every shipped file validates, holds v2 automation only and is in the host's write format (`src/automation-v2/shipped-catalogs.test.ts`).

Other scripts: `npm run automation:inventory` rewrites `../docs/AUTOMATION_V2_INVENTORY.md` from `src/automation-v2/inventory.ts`; `npm run automation:migrate-data` converts old v1 data (campaign sheets and a DM's own catalog folder) once, see the data format reference; `npm run catalogs:split` turns old single-file categories into per-entry folders.

**Account safety:** accounts created without a password can be claimed by anyone who can reach the session. Set a password before making a session reachable beyond a trusted local network.
