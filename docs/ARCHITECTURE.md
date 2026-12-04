# Architecture and engineering invariants

This is a short reference to durable project structure and cross-cutting contracts, not a feature backlog or change log. For current behavior, prefer the implementation, tests and the focused documentation linked from the root README.

## Project structure

- `src/main/java/dmmt` contains the JavaFX desktop application. Packages separate models, services, rendering, lighting, audio, local API, Online Play and DM Link.
- `web/src` contains the TypeScript browser client for Online Play. It is built into the resources served by the desktop host. `web/src/core` holds the shared primitives (DOM helpers, JSON guards, text templates); `web/src/test-support` holds test fixtures and helpers, which production code never imports.
- `dmmap-daggerheart/<category>/` contains the editable Daggerheart catalogs, one JSON file per entry plus `_category.json` (envelope fields and entry order). The host (`CatalogFolders`, `HostCatalog`) reads each folder once, caches it and serves each category as one combined envelope, so the browser and HTTP formats are those of the former single files; old single `<category>.json` files are converted on first read. `docs/DAGGERHEART_DATA.md` defines the layout, envelope and automation metadata.
- `docs/SETTINGS.md` is the settings reference; `docs/API.md` documents the local DM control API.

## Desktop application

`DungeonMasterMapToolApplication` builds the DM window and wires the editor together. Its `start` runs one named step
after another: render settings, the empty map and library, the map area with its overlays and DM controls, the library
sidebar, the status bar and local API controls, then the scene. The application holds the shared state and creates one
collaborator per area of the editor in fields declared at the end of the class.

- `dmmt.app.editor`: `EditorState` (the open map, its files, the active tool, the selection and `ioBusy`),
  `EditorHistory` (undo and redo with fog snapshots), the `EditorTool` enum and `EditorMath`.
- `dmmt.app`: `LocalApiRoutes` (the local API route table) and `BackgroundRunner` (background file work that sets and
  clears `ioBusy`). Both talk to the editor only through a small `Host` interface.
- Root package `dmmt`, one package-private class per area:
  - map view and input: `DmMapView` (render layers and the retained pointer overlay), `FrameLoop`,
    `RenderDiagnostics`, `DmCanvasController` (shared mouse and wheel gestures), `DmSceneInput` (keyboard shortcuts),
    `MapDropTarget`, `MapToolIndicators`, `OnlineMeasuring`, `PlayerViewportDragging`;
  - editor tools: `ToolHandler` with one handler per `EditorTool` (`SelectToolHandler`, `FogPaintToolHandler`,
    `EffectDrawToolHandler`, `TextToolHandler`, `LightPlaceToolHandler`, `RoomToolHandlers`, `WallToolHandlers`);
  - editing: `ImageLayerEditing`, `ImageLayerImport`, `WallPortalEditing`, `OverlayEditing`, `TextEditing`,
    `TokenEditing`, `LightEditing`, `FogEditing`, `GroupSelection`, `SelectionClipboard`;
  - map session: `MapSessionController` (new, open, save, switch), `MapActivation` (making a map the open one),
    `AutoSave`, `MultiLevelController`, `LibraryActions`;
  - controls: `ControlsPanel` with the section builders `MapToolSections`, `EffectTextSections` and
    `PlayerViewSections`, `AtmosphereControls`, `ApplicationStatusBar`;
  - player output: `PlayerWindowController`;
  - local API: `LocalApiHosting` (the server and the routes' host);
  - DM Link: `RemoteSessionCoordinator`, `RemoteWorkspaceCoordinator`, `RemoteHostServices`,
    `RemoteProtectedTargets`, `RemoteMapOperations`, `RemoteMapRequest`;
  - Online Play: `OnlinePlayController`, `OnlineMapCoordinator`.

The collaborators live in the root package because `ArchitectureTest` allows only `dmmt` and `dmmt.ui..` to depend on
`dmmt.ui`, and every one of them builds or drives JavaFX views from `dmmt.ui`. Most reach shared state through the
application's package-private fields; classes that need only a little take a `Host` interface instead (`EditorHistory`,
`LocalApiRoutes`, `BackgroundRunner`, `MapToolIndicators`). Tests in the root package use these package-private members
directly.

Everything in the editor runs on the JavaFX application thread. Background work goes through `BackgroundRunner`, which
sets `EditorState#isIoBusy()` while it runs; edits and local API actions wait while it is set. Ending gestures before
an undo or redo follows a fixed order: the wall draft, the arrow-key nudge, the player viewport drag, then the text
edit. A map switch requested through the local API does not count as user input.

## Contracts to preserve

- Maps use a versioned `.dmmap` JSON format. Reuse the existing model, persistence services and migration paths when changing saved data.
- Multilevel maps have a manifest and per-level map files. Route saves through the application's `SaveTarget` flow so a level save also updates the correct package metadata.
- DM Link and Online Play are distinct protocols. `RemoteCompatibility.VERSION` governs DM Link compatibility; `OnlineProtocol.VERSION` governs browser/host HTTP and WebSocket compatibility. Increment only the affected version for incompatible contract changes, not for compatible fixes or unrelated application changes. Keep mismatch errors actionable and cover rejection behavior with tests.
- Online Play automation executes locally against a staged snapshot, then submits one host batch per workflow. The host validates permissions, supported operations, bounds and stale values on copies, journals the whole batch atomically, and emits no action message for a rejected batch. Client-provided roll results are structurally validated but trusted, not recalculated; see the G1 contract in `docs/AUTOMATION_V2_SCHEMA.md`.
- The local control API is opt-in and unauthenticated. Document its trusted-network scope; never describe it as safe to expose to the public internet.
- Catalog automation is data-driven. Do not infer executable rules from names or prose; use the documented metadata shapes and host validation. Keep current schema guidance in `docs/DAGGERHEART_DATA.md`; the automation design contract is in `docs/AUTOMATION_V2.md`, not in the user-facing README.
- Automation v2 is the only automation model. `src\main\resources\daggerheart\automation-v2.schema.json` is the shared structural contract, `web\src\automation-v2` provides strict expression/reference validation and the runtime, and `src\main\java\dmmt\online\automation` is the host side; see `docs\AUTOMATION_V2_SCHEMA.md` for the detailed contract. A structural JSON Schema check alone is not semantic validation. Automation without `rules` (the retired version-1 format) is neither converted nor run: the browser reports it with a visible diagnostic (`v1-source` in the compendium, a notice on the sheet row or effect). Automation v2 changes neither `OnlineProtocol.VERSION` nor `RemoteCompatibility.VERSION`.
  - The browser engine is split by concern. `web\src\automation-v2\runtime\` holds the runtime: `context.ts` (data model, frames,
    declarations), `pools.ts`, `events.ts`, `execution.ts` (one staged run), `passive.ts`, `api.ts` (entry points) and
    `steps\<family>.ts`, with every step type's handler registered in `STEP_HANDLERS` (`steps\index.ts`); `daggerheart.ts` is its
    only import seam into `web\src\daggerheart`. `web\src\automation-v2\validate\` mirrors it: `shapes.ts` (JSON Schema),
    `scope.ts`, `contexts.ts` (placement rules), `texts.ts` (required texts), `size.ts`, `declarations.ts`, `validator.ts` and
    `steps\<family>.ts` with the same families, registered in `STEP_VALIDATORS`. Both tables are mapped types over `Step['type']`,
    so a step type without a handler or validator does not compile; `runtime\index.ts` and `validate\index.ts` are the public APIs.
- Reciprocal item/weapon catalog pairs represent the same inventory stock, one weapon per item unit. Reconcile edits against the previous hydrated sheet before legacy repair so deletion and transfers cannot recreate stock. Equipped weapon lights use the catalog `tokenLight` step and the token's separate `equipmentLight`, never replacing its manual `light`. DM character-light overrides belong to the campaign actor, not the player sheet or map token; store their radius in tiles and apply them to every representation only while light-granting equipment is equipped. DM Link edits use host-owned operations, never replica-owned campaign state. Online light snapshots default missing `castsShadows` to true for older hosts.
- The launcher sets a default JavaFX texture-pool limit before JavaFX starts, while preserving an explicit user override.
- The launcher sets the general and display locales to English before JavaFX starts, while preserving the system's format locale. JavaFX resource bundles use the general locale for built-in control text; JavaFX test startup uses the same policy.

## Browser resources and validation

After changing web code or assets, run `mvn process-resources` from the repository root: it builds `web` into `web/dist` (git-ignored) and copies it to `target/classes/web`. The Java app serves the built classpath resources, not the live `web/src` files; restart the app to load the updated bundle.

Use the existing test suites for the changed surface (`mvn test` for Java and `npm --prefix web test` for the browser client). Prefer focused tests for changed behavior and contracts.

## Documentation maintenance

Keep the root README a concise project introduction for prospective users. Put task instructions in the user guide and focused references. Update documentation when public behavior, settings, APIs, saved-data formats or protocol contracts change; do not append per-fix implementation notes or progress logs here.
