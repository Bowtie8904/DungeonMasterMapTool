# Architecture and engineering invariants

This is a short reference to durable project structure and cross-cutting contracts, not a feature backlog or change log. For current behavior, prefer the implementation, tests and the focused documentation linked from the root README.

## Project structure

- `src/main/java/dmmt` contains the JavaFX desktop application. Packages separate models, services, rendering, lighting, audio, local API, Online Play and DM Link.
- `web/src` contains the TypeScript browser client for Online Play. It is built into the resources served by the desktop host.
- `dmmap-daggerheart/<category>/` contains the editable Daggerheart catalogs, one JSON file per entry plus `_category.json` (envelope fields and entry order). The host (`CatalogFolders`, `HostCatalog`) reads each folder once, caches it and serves each category as one combined envelope, so the browser and HTTP formats are those of the former single files; old single `<category>.json` files are converted on first read. `docs/DAGGERHEART_DATA.md` defines the layout, envelope and automation metadata.
- `docs/SETTINGS.md` is the settings reference; `docs/API.md` documents the local DM control API.

## Contracts to preserve

- Maps use a versioned `.dmmap` JSON format. Reuse the existing model, persistence services and migration paths when changing saved data.
- Multilevel maps have a manifest and per-level map files. Route saves through the application's `SaveTarget` flow so a level save also updates the correct package metadata.
- DM Link and Online Play are distinct protocols. `RemoteCompatibility.VERSION` governs DM Link compatibility; `OnlineProtocol.VERSION` governs browser/host HTTP and WebSocket compatibility. Increment only the affected version for incompatible contract changes, not for compatible fixes or unrelated application changes. Keep mismatch errors actionable and cover rejection behavior with tests.
- Online Play automation executes locally against a staged snapshot, then submits one host batch per workflow. The host validates permissions, supported operations, bounds and stale values on copies, journals the whole batch atomically, and emits no action message for a rejected batch. Client-provided roll results are structurally validated but trusted, not recalculated; see the G1 contract in `docs/AUTOMATION_V2_SCHEMA.md`.
- The local control API is opt-in and unauthenticated. Document its trusted-network scope; never describe it as safe to expose to the public internet.
- Catalog automation is data-driven. Do not infer executable rules from names or prose; use the documented metadata shapes and host validation. Keep current schema guidance in `docs/DAGGERHEART_DATA.md`; the agreed v2 automation target and dependency-ordered migration backlog are in `docs/AUTOMATION_V2.md`, not in the user-facing README.
- Automation v2 is the only automation model. `src\main\resources\daggerheart\automation-v2.schema.json` is the shared structural contract, `web\src\automation-v2` provides strict expression/reference validation, the runtime and the conservative version-1 converter, and `src\main\java\dmmt\online\automation` is the host side; see `docs\AUTOMATION_V2_SCHEMA.md` for the detailed contract. A structural JSON Schema check alone is not semantic validation. There is no version-1 interpreter in the browser or on the host: version-1 data in external catalogs and saved sheets is converted on load, and a source that cannot convert runs nowhere and reports a visible diagnostic (`v1-source`). `npm run automation:migrate-data` is the one-time backed-up conversion of saved data. Automation v2 changes neither `OnlineProtocol.VERSION` nor `RemoteCompatibility.VERSION`.
- Reciprocal item/weapon catalog pairs represent the same inventory stock, one weapon per item unit. Reconcile edits against the previous hydrated sheet before legacy repair so deletion and transfers cannot recreate stock. Equipped weapon lights use the catalog `tokenLight` step and the token's separate `equipmentLight`, never replacing its manual `light`. DM character-light overrides belong to the campaign actor, not the player sheet or map token; store their radius in tiles and apply them to every representation only while light-granting equipment is equipped. DM Link edits use host-owned operations, never replica-owned campaign state. Online light snapshots default missing `castsShadows` to true for older hosts.
- The launcher sets a default JavaFX texture-pool limit before JavaFX starts, while preserving an explicit user override.
- The launcher sets the general and display locales to English before JavaFX starts, while preserving the system's format locale. JavaFX resource bundles use the general locale for built-in control text; JavaFX test startup uses the same policy.

## Browser resources and validation

After changing web code or assets, run `mvn process-resources` from the repository root: it builds `web` into `web/dist` (git-ignored) and copies it to `target/classes/web`. The Java app serves the built classpath resources, not the live `web/src` files; restart the app to load the updated bundle.

Use the existing test suites for the changed surface (`mvn test` for Java and `npm --prefix web test` for the browser client). Prefer focused tests for changed behavior and contracts.

## Documentation maintenance

Keep the root README a concise project introduction for prospective users. Put task instructions in the user guide and focused references. Update documentation when public behavior, settings, APIs, saved-data formats or protocol contracts change; do not append per-fix implementation notes or progress logs here.
