# Architecture and engineering invariants

This is a short reference to durable project structure and cross-cutting contracts, not a feature backlog or change log. For current behavior, prefer the implementation, tests and the focused documentation linked from the root README.

New to the code? Start with the [developer overview](OVERVIEW.md): it shows how the parts talk, traces a roll and an automation run end to end, and has a [glossary](OVERVIEW.md#glossary) of the terms used here.

## Project structure

The repository holds two programs that ship together: the JavaFX desktop application (Java) and the browser client for
Online Play (TypeScript), which the desktop application serves. The Java code is split into packages that form layers:
each package may use the packages below it, never those above, so the data model and rendering can be tested and reused
without the editor, Online Play or DM Link. The Daggerheart catalogs are plain JSON files beside the code, not resources
compiled into it, so the DM can edit them.

```mermaid
flowchart TB
  root["dmmt: DungeonMasterMapToolLauncher"]
  app["dmmt.app"]
  ui["dmmt.ui"]
  api["dmmt.api: local control API"]
  remote["dmmt.remote: DM Link"]
  online["dmmt.online"]
  oauto["dmmt.online.automation"]
  otext["dmmt.online.text"]
  oproto["dmmt.online.protocol"]
  audio["dmmt.audio"]
  subgraph cycle ["frozen package cycle"]
    service["dmmt.service"]
    lighting["dmmt.lighting"]
    render["dmmt.render"]
  end
  handout["dmmt.handout"]
  fx["dmmt.fx"]
  model["dmmt.model"]
  log["dmmt.log"]
  root --> app
  app --> ui
  ui --> api
  ui --> remote
  remote --> online
  online --> oauto
  online --> otext
  online --> oproto
  oauto --> otext
  online --> audio
  audio --> cycle
  cycle --> handout
  cycle --> fx
  api --> fx
  api --> model
  api --> log
  fx --> model
  fx --> log
  handout --> log
```

An arrow means "may depend on"; a package may also use anything further down its chain, never anything above it. The
diagram follows the order in the list below. `ArchitectureTest` enforces these rules of it:

- the top-level packages under `dmmt` have no new cycles (the `service`, `lighting` and `render` cycle is recorded in
  `src/test/resources/archunit_store`), and the packages under `dmmt.online` have none at all;
- only `dmmt.app` and `dmmt.ui` depend on `dmmt.ui`;
- `dmmt.model` depends on no other application package; `dmmt.log` depends only on the JDK; `dmmt.handout` only on
  `dmmt.log`; `dmmt.fx` only on `dmmt.model` and `dmmt.log`; `dmmt.api` only on `dmmt.fx`, `dmmt.model` and `dmmt.log`;
- the core packages (`model`, `log`, `fx`, `handout`, `service`, `lighting`, `render`) and `dmmt.audio` depend on neither
  `dmmt.online` nor `dmmt.remote`, and the core packages do not depend on `dmmt.audio`;
- `dmmt.online` does not depend on `dmmt.remote`;
- `dmmt.online.automation` and `dmmt.online.text` do not depend on the classes of `dmmt.online` itself;
- `dmmt.model`, `dmmt.service`, `dmmt.lighting`, `dmmt.log`, `dmmt.online.automation` and `dmmt.online.text` do not use JavaFX.

- `src/main/java/dmmt` contains the JavaFX desktop application. Packages separate models, services, rendering, lighting, audio, local API, Online Play and DM Link. From the bottom up (`ArchitectureTest` checks the direction):
  - `dmmt.log`; `dmmt.model`: the map data, `Tuning` (every configurable value with its settings key and default, which the data's defaults read), `MapTags` (the normal form of map tags), `TokenConditionIcons` (the bundled condition icons), `PolygonRaster`, `RoomFillService` and `PortalEnclosure` (room flood fill on the fog grid, and which sides of a door or window are enclosed);
  - `dmmt.fx`: JavaFX building blocks shared by `render`, `api` and `ui`: `Icons` (icons, icon buttons, tooltips, cursors), the control texts `ControlTooltips` and `ControlNames`, and `RemoteImages` (bounded image decoding);
  - `dmmt.handout`: the handout board's data, `HandoutSnapshot` and the `RecentHandouts` store;
  - `dmmt.service`, `dmmt.lighting`, `dmmt.render`: one package cycle, frozen in the ArchUnit store (`AppSettings` writes and applies the texture defaults of `render.OverlayTextures`; `IndoorLighting` reads `render.PerformanceMode`). `render.TokenResources` is the HUD values a token shows, which Online Play's `ActorTokenResources` implements;
  - `dmmt.audio`, then `dmmt.online` (with `online.automation`, `online.text` and `online.protocol`), then `dmmt.remote` (DM Link), which takes the host's audio controls as `RemoteAudio.Controls`;
  - `dmmt.api` (the local control API), which depends only on `fx`, `model` and `log`; the DM window is its `DmControlApi.Host` (`ControlVisibility`: the registered controls and their key images);
  - `dmmt.ui`, then `dmmt.app`; the root package `dmmt` holds only `DungeonMasterMapToolLauncher`, the main class.
- `web/src` contains the TypeScript browser client for Online Play. It is built into the resources served by the desktop host; see "Browser client" below.
- `dmmap-daggerheart/<category>/` contains the editable Daggerheart catalogs, one JSON file per entry plus `_category.json` (envelope fields and entry order). The host (`CatalogFolders`, `HostCatalog`) reads each folder once, caches it and serves each category as one combined envelope, the format of a single `<category>.json` file, which the browser and HTTP clients read; a single `<category>.json` file found in the catalog root is converted to a folder on first read. `docs/DAGGERHEART_DATA.md` defines the layout, envelope and automation metadata.
- `docs/SETTINGS.md` is the settings reference; `docs/API.md` documents the local DM control API.

## Desktop application

The desktop application is the DM's editor: the map view with its tools, the library sidebar, the controls panel, the
player window on a second screen, and the controllers that start Online Play, DM Link and the local control API. It
runs everything on the JavaFX application thread, so editor state needs no locking; slow file work runs in the
background through `BackgroundRunner` and blocks edits while it runs. The application class only wires the editor
together: each area of the editor is a collaborator class that states its dependencies in its constructor.

`dmmt.app.DungeonMasterMapToolApplication` builds the DM window and wires the editor together. Its `start` runs one named step
after another: render settings, the empty map and library, the map area with its overlays and DM controls, the library
sidebar, the status bar and local API controls, then the scene. The application holds the shared state and creates one
collaborator per area of the editor in fields declared at the end of the class.

- `dmmt.app.editor`: `EditorState` (the open map, its files, the active tool, the selection and `ioBusy`),
  `EditorHistory` (undo and redo with fog snapshots), the `EditorTool` enum and `EditorMath`.
- `dmmt.app`, the application's own classes: `LocalApiRoutes` (the local API route table), `BackgroundRunner` (background file work that sets and
  clears `ioBusy`) and `AppPreferences` (the values remembered between runs, see below). The first two talk to the
  editor only through a small `Host` interface.
- Also in `dmmt.app`, one package-private class per area:
  - map view and input: `DmMapView` (render layers, the shared canvases and the retained pointer overlay),
    `MapPointer` (pointer position and gestures), `MapContextMenu` (the one context menu on the map), `FrameLoop`,
    `RenderDiagnostics`, `DmCanvasController` (shared mouse and wheel gestures), `DmSceneInput` (keyboard shortcuts),
    `MapDropTarget`, `MapToolIndicators`, `OnlineMeasuring`, `PlayerViewportDragging`;
  - editor tools: `ToolHandler` with one handler per `EditorTool` (`SelectToolHandler`, `FogPaintToolHandler`,
    `EffectDrawToolHandler`, `TextToolHandler`, `LightPlaceToolHandler`, `RoomToolHandlers`, `WallToolHandlers`);
  - editing: `ImageLayerEditing`, `ImageLayerImport`, `WallPortalEditing`, `OverlayEditing`, `TextEditing`,
    `TokenEditing`, `LightEditing`, `CharacterLights`, `FogEditing`, `GroupSelection`, `SelectionClipboard`;
  - map session: `MapSessionController` (new, open, save, switch), `MapActivation` (making a map the open one),
    `MapLoadingOverlay`, `AutoSave`, `MultiLevelController`, `LibraryActions`;
  - controls: `ControlsPanel` with the section builders `MapToolSections`, `EffectTextSections` and
    `PlayerViewSections`, `ControlsSync`, `AtmosphereControls`, `ApplicationStatusBar`, and the view objects that
    hold the controls other classes keep in line: `OverlayControls`, `TextControls`, `PlayerViewControls`,
    `HistoryControls` (undo, redo), `MapToolToggles` (ping, laser, wall layer, image lock) and `SidebarTabs`;
  - player output: `PlayerWindowController`;
  - local API: `LocalApiHosting` (the server and the routes' host);
  - DM Link: `RemoteSessionCoordinator` (the session lifecycle), `RemoteWorkspaceCoordinator` (the client side of
    the shared workspace, and the entry point for commits and frame boundaries), `RemoteWorkspaceHosting` (hosting
    the workspace for a client), `ReplicaLinks` (a client's settings, operations, player and handout links),
    `LocalWorkspaceRetention` (the local workspace kept aside while a client), `RemoteEditGuard` (whether an edit is
    in progress), `RemoteViewStamp`, `RemoteHostServices`, `RemoteProtectedTargets`, `RemoteMapOperations`,
    `RemoteMapRequest`, `RemoteHostSaving` (a client saving the host's map);
  - Online Play: `OnlinePlayController`, `OnlineMapCoordinator`.

`ArchitectureTest` allows only `dmmt.app..` and `dmmt.ui..` to depend on `dmmt.ui`; every collaborator builds or
drives JavaFX views from `dmmt.ui`. Tests in `dmmt.app` use their package-private members directly, without reflection.

### Threading

Everything in the editor runs on the JavaFX application thread. Background work goes through `BackgroundRunner`, which
sets `EditorState#isIoBusy()` while it runs; edits and local API actions wait while it is set. Ending gestures before
an undo or redo follows a fixed order: the wall draft, the arrow-key nudge, the player viewport drag, then the text
edit. A map switch requested through the local API does not count as user input.

### Dependencies of the collaborators

The editor has dozens of collaborators that call each other. Instead of each one holding the whole application, it gets
the few objects it needs, so its dependencies are visible in its constructor and it can be tested on its own.

A collaborator states what it depends on in its constructor; it does not hold the application. The constructor takes:

- a context object for the objects a whole group of classes shares:
  - `EditingContext` for the editing classes: `EditorState`, `EditorHistory`, the renderer (screen and map
    coordinates), `DmMapView` (the canvases), `MapPointer`, `MapContextMenu` and a `StatusReporter`;
  - `SessionContext` for the map session classes: `EditorState`, `EditorHistory`, `BackgroundRunner`,
    `ProjectService`, the `StatusReporter` and a `Workspace` for the parts that exist only once the window is built
    (the window, the map library and its browser) or change with DM Link and Online Play;
  - `RemoteContext` for the DM Link workspace classes: `EditorState`, `EditorHistory`, `ProjectService`, the DM
    `LightingEngine` and renderer, the `StatusReporter`, the `AppSettings` (a client takes them from the host) and
    the `RemoteEditGuard`;
- the peers it calls, when they are created before it (for example `GroupSelection` gets the token, light, text,
  effect and image layer editing classes);
- the few shared objects outside its group that it needs (`brushSize`, `AppPreferences`, `MapPointer`,
  `ControlsSync`, `LightingEngine`, the control view objects);
- a nested `Host` interface for everything else: callbacks into the application, collaborators created later, and
  parts that exist only after `start` or only during a DM Link or Online Play session. Each `Host` method says what it
  provides rather than which class provides it (`dragInProgress()`, `remoteReplica()`).

`EditingHosts`, `ControllerHosts` and `RemoteHosts` hold the application's side of these interfaces. Their adapters look the
collaborator up when called, so the order in which the application creates its collaborators is constrained only by
constructor parameters, which the compiler checks. The application declares its collaborators in that order at the
end of the class.

The editing classes, the map session classes, `PlayerWindowController`, `OnlineMapCoordinator` and the DM Link
workspace classes follow this style. The input, view and controls classes (`DmCanvasController` with its tool
handlers, `DmMapView`, `DmSceneInput`, `FrameLoop`, `ControlsPanel` with its section builders, `LibraryActions`,
`OnlinePlayController` and the other DM Link session classes) take the application in their constructor; when
one of them changes, give it a context, its peers and a `Host` instead.

### Remembered values

`AppPreferences` defines every value the application remembers between runs (player screen and calibration, frame
rates, fog look, panels and last choices, auto-save, text defaults) as a typed `Pref` with its settings-file key and
the value used while the file has none. Code reads and writes them with `prefs.get(AppPreferences.X)` and
`prefs.set(...)`. `AppSettings` stores them in `dmmt-settings.ini` under their keys and sections; users keep that
file across updates, so the keys must not change (`AppPreferencesTest` lists them). Configurable behaviour with a range
and a description belongs in `Tuning` instead.

## Online Play host

The Online Play host is a web server (Javalin) inside the desktop application. It serves the browser client, keeps the
campaign (players, character sheets, chat history) on disk, publishes the DM's maps to the players, and is the
authority for everything players change: a browser asks, the host checks the request, saves the result and announces
it to every client. All of its services share one lock, so an action that touches sheets, dice and chat runs as one
transaction.

`dmmt.online` is the Online Play host. Its server and services never use JavaFX; `OnlineSessionController`, the one
class of `dmmt.online` that does, is the application side: it starts the server, publishes map states into it and
answers its `OnlineSessionServer.Host` callbacks.

`OnlineSessionServer` is an assembler. It owns the Javalin app and the session lifecycle (start, stop, hosting a
campaign) and keeps the public API the application calls; the work lives in services. The server creates one
`ServerContext`, which holds what every service shares (the configuration, the `CampaignStore`, campaign notes, assets,
the `Host`, the hosted `Campaign` and its `TextCatalog`) and constructs the services in a fixed order. Each service
extends `SessionService`, which gives it the shared collaborators, accessors for the other services and the JSON reply
helpers, and registers its own routes in `registerRoutes`.

- transport: `ClientChannels` (sockets, outboxes, broadcast), `PlayerSessions` (login, sessions, DM capabilities,
  roster), `GameSocket` (the WebSocket handshake and the dispatch of incoming messages), `MapPublisher` (published
  maps, deltas, snapshots, and the map commands players send, dispatched through a table by command kind);
- chat and dice: `ChatService`, `DiceService` (rolls, roll identity and visibility, roll updates) with `RollResolver`
  (rolling a roll request's dice and building its breakdown with the damage rules);
- sheets: `SheetStore` (reading and hydrating sheets), `SheetCommits` (death normalization, saving changed sheets with
  their messages, announcing them), `SheetService` (the sheet HTTP endpoints), `LinkedActorCopies`;
- game actions: `FeatureService` (feature actions, Bone and Valor damage), `FeatureSteps` (costs, limits and steps),
  `FeatureClaims`, `RestService`, `DeathMoveService`, `CardSharingService`, `PartyInventoryService` (the shared party
  inventory, stored as a sheet-shaped document under the reserved id `party-inventory` and committed with
  `SheetCommits.commitWithParty`), `DicePresetService` (the campaign's dice presets file, their HTTP endpoints and item
  claims; `DicePresets` is the model: checks, resolving a typed preset, its card), `SceneService` (scene end, new session, DM
  effects) and `AutomationBatchEndpoint` (applies one browser-built automation batch per transaction, checked by
  `AutomationBatch` and the `Batch*Ops` operation handlers);
- files and catalogs: `CatalogEndpoints`, `HandoutAssetEndpoints`.

**Messages.** The socket messages the host sends are the records of the sealed `ServerMessage` interface in
`dmmt.online.protocol`, one per `type`; services send them with `SessionService.messageJson` (or `messageTree`, for a
message they extend, store or pass to the desktop host). A chat or roll record is the fixed head of the message: the
service adds the optional fields to the tree, and the chat history stores the result. Two roll messages are trees:
a special card's feature roll (`FeatureSteps.featureRollMessage`, whose fields are in another order) and the browser-built
rolls an automation batch reposts. The browser declares the same set as
`ServerMessage` (`web/src/protocol.ts`) and `DmServerMessage` (`web/src/dm-chat.ts`); `ServerMessageContractTest` and
`web/src/protocol-contract.test.ts` keep both sides equal through the shared sample fixture
`src/test/resources/protocol/server-messages.json`. `SheetTrack` reads and sets the core tracks (HP, Stress, Hope, Armor)
of a saved sheet.

**One lock.** `ServerContext.lock` is the server instance, and every service guards its mutable state with it, so an
operation runs under one monitor from reading the sheets to committing and announcing them, and the application side
(which synchronizes on the server) excludes the services. Each service's javadoc names the state the lock guards and the
state that is thread-safe on its own. Do not give a service its own lock: actions span several services (a batch reads
sheets, rolls dice, saves and posts chat in one transaction).

The campaign classes (`Campaign`, `CampaignStore`, `CampaignNotes`, `CampaignHandouts`) and the pure rules classes
(`CharacterSheetRules`, `DeathMoves`, `BoneValorRules`) live in `dmmt.online`, the automation host in
`dmmt.online.automation`, and the game text catalog (`TextCatalog`, `TextTemplates`) in `dmmt.online.text`, which the
server and the automation host both use; neither subpackage depends on `dmmt.online` itself. `dmmt.online` is not part
of a package cycle, so the campaign and rules classes can move into packages of their own (`dmmt.campaign`,
`dmmt.daggerheart`) without creating one.

## Browser client

The browser client is what players use: the map, chat, the character sheet and the compendium. The same bundle also
serves the DM's chat page and compendium, which the desktop app shows in a WebView. It is plain TypeScript with no UI
framework: modules build DOM elements directly, and each part of a page takes a small host interface instead of the
whole page. The automation engine is kept free of game and page code so its rules can run anywhere, including the
catalog editor's test sandbox.

```mermaid
flowchart TB
  app["web/src/app: player page"] --> map["web/src/map: map canvas"]
  app --> dh["web/src/daggerheart: sheet and automation glue"]
  dh --> engine["web/src/automation: engine"]
  engine --> core["web/src/core"]
  engine --> rid["web/src/random-id.ts"]
```

`architecture.test.ts` enforces the engine's edges (it imports only itself, `core/` and `random-id.ts`), fails on an
import cycle not recorded in `architecture-baseline.json`, and keeps `test-support/` out of production code.

`web/src/main.ts` picks the page from the URL: the player page (`App`), a pop-out character sheet (`sheet.ts`), the DM
chat and compendium pages, or a tool pop-out.

- `web/src/core`: shared primitives with no feature knowledge: `dom.ts` (`el`, `button`, `openDialog`), `util/` (JSON
  guards, number formatting, text templates) and `session.ts`.
- `core/session.ts`: a `SheetSession` holds the client state of one connection: the DM page's bearer token, the sheet
  versions and patch baselines, the GM's Fear, the disabled actors, the after-roll claims and the used ally reactions.
  Each page calls `startSession` when it connects (the App when it is created, a DM sheet or DM chat page with its token).
  The App keeps its session and writes Fear and disabled actors into it; the sheet, roll and request code reads it
  through `currentSession()`. Tests start a fresh session instead of resetting module state.
- `web/src/app`: the player page. `app.ts` creates the parts and wires them together; each part takes a small host
  interface instead of the whole App:
  - map: `tools-panel` (tool rail, drawing and measuring options), `drawing-history` (drawing commands and undo),
    `token-moves` (move commands until the host's state catches up), `fog-sync`, `token-conditions` (the token menu and
    the condition effects on sheets), `status-overlays` (roster, Fear, countdowns, pause banner), `effects-overlay`,
    `tag-team-overlay` (the running Tag Team Rolls and their participants' buttons), `group-action-overlay` (the running
    Group Action Roll: the leader and the support rolls, Support, Lead, and the leader's Roll lead and Step down),
    `reaction-roll-overlay` (the open Reaction Roll: the recorded rolls and the roll button), all stacked in `.map-roll-panels` below the countdowns (`.map-right-column`);
  - sidebar: `sidebar` (section rail), `player-chat`, `actors-panel`, `settings-panel`;
  - sheets: `sheet-host` (loading, autosave and windows of the player's sheets, Quick Access);
  - party inventory: `daggerheart/party/` (`api`, `model` with the debounced revisioned save, `view`, `transfers` for take,
    put and drops, `window`); the DM's page is `dm-party.ts`. Its rows reuse the sheet's `sheet/inventory-rows.ts`
    (`InventoryCtx`, which `SheetCtx` satisfies) and `sharing.ts` `entryTools`;
  - dice presets: `dice-presets/` (`model` with the editor's checks and typing a preset, `store`, `panel` (the sidebar
    section and the DM's page `dm-presets.ts`), `editor`, `card` (the roll card), `suggestions` (the composer's command
    list));
  - `player-shortcuts` (keyboard shortcuts).
- `web/src/map`: the player's map canvas. `map-view.ts` (`MapView`) owns the state and the settings, schedules frames and
  draws the layers in order; it is the only module the App uses. `input.ts` (`MapInput`) handles pointer and keyboard input
  and holds the selection and the gesture in progress; `camera.ts` (`Viewport`) holds the camera, the canvas size and the
  world and screen transforms; `vision.ts` (`MapVision`) computes sight and light polygons and the fog cells they reveal;
  `image-cache.ts` loads map images and pyramid tiles. `layers/` has one module per drawn layer: `map-images`, `grid`,
  `doors`, `overlays` (drawings and effects), `tokens`, `lighting`, `weather` (particles and lightning exposure), `texts`,
  `fog`, `pings` and `annotations` (the tools' selections, previews and measurements).
- `web/src/entry-editor`: the catalog entry editor. Its "Test it" tab runs the working copy in a sandbox:
  `test-sandbox.ts` builds the catalogs, the settings, the sample sheets and the runtime context, `test-run.ts` runs
  buttons, rolls and after-roll buttons, and `test-results.ts` turns runs into the plain-words trace, the player view and
  the reasons an after-roll behaviour is or is not offered.
- Server messages: `app/message-router.ts` defines `MessageHandlers`, a map with one handler per `ServerMessage` type,
  so the compiler rejects a message type without a handler. The handlers live with the feature they serve in
  `app/handlers/` (`session`, `map`, `chat`, `sheet`); a message the page does not act on is listed with
  `ignoreMessage`. State messages of one frame arrive as a batch, and the App updates the page once after it.
- The character sheet: `daggerheart/view.ts` holds `renderSheetView`, which creates one `SheetCtx` per sheet, connects it
  to the host's `SheetViewOptions` and `SheetBus`, and rebuilds the page on every render. Its parts live in
  `daggerheart/sheet/` and take the `SheetCtx` as their first argument:
  - `context.ts`: `SheetCtx` (the character `c`, `opts`, `root`, the sheet's automation options `v2`, the view `state` that
    survives rebuilds, `layout`, `rolls`, `dialogs`, `render`, `canEdit`, `readOnly`); `options.ts`: `SheetViewOptions`
    and `SheetCore`, the part of the context the roll and dialog helpers see;
  - `sheet-bus.ts`: the contract with the rest of the page (`RollRequest`, `SheetBus` and the result types of its hooks);
    chat, API and roll-button code import it instead of the view;
  - the page: `header.ts`, `vitals.ts` (vitals, traits, the minimised strip), `page-tabs.ts` and one module per tab in
    `pages/` (`character`, `companion`, `beastform`, `cards`, `equipment`, `loot`, `background`, `effects`), and
    `quick-access-panel.ts`;
  - shared building blocks: `widgets.ts` (pips, tags, cards), `edit-controls.ts`, `sharing.ts` (chat, transfer, favorite
    and delete tools), `quick-entry.ts`, `search.ts`, `automation-rows.ts`, `dice-pools.ts`, `layout.ts` (card masonry,
    stat tooltips);
  - rolls and dialogs: `rolls.ts` (`SheetRolls`: sending rolls, the roll performers of automation rules, the bus's roll hooks),
    `roll-dialog.ts` (`openRollDialog`), `dialogs.ts` (`SheetDialogs`: death move, Help an Ally, damage);
  - automation on the sheet: `automation-context.ts` (`AutomationSheetOptions`, the runtime context, reports),
    `sheet-actions.ts` (source rows and action runs), `roll-panel.ts` (the roll dialog's automation options), `posted-roll.ts`
    (`event.roll` of a roll in chat), `roll-triggers.ts` (after-roll triggers) and `claim-tracker.ts` (`ClaimTracker`
    over `SheetSession.rollClaims`).

  The sheet modules import each other without cycles: pages import the shared building blocks and other pages below
  them, never the header, `page-tabs.ts` or `view.ts`; `architecture.test.ts` fails on a new cycle.
- `web/src/automation`: the generic automation engine (schema, expressions, evaluator, `runtime/`, `validate/`, the
  persisted state's shape in `state.ts` and the `TextSource` in `text-source.ts`). It imports only itself, `core/` and
  `random-id.ts`. `web/src/daggerheart/automation` holds the sheet's glue on top of it: `dispatch.ts` (a sheet's sources
  and runs), `surfaces.ts` (read models of rules), `widgets.ts` and `interactions.ts` (the sheet controls and dialogs),
  `lifecycle.ts` (effect end conditions) and `batch.ts` (host commits).
- `web/src/test-support`: test fixtures and helpers, which production code never imports.
- Stylesheets: `web/src/styles/index.css` imports every stylesheet in cascade order; `main.ts` and the pages in
  `web/checks` load only it. The files, in that order:
  - `base.css`: the colour variables on `:root`, resets and the shared primitives (buttons, inputs, icon buttons,
    `.hidden`, `.muted`, `.error`, `.row`);
  - `map-ui.css`: the tool rail and flyout, the overlays on the map (roster, effects, countdowns, Fear, pause banner,
    toast) and the token condition menu;
  - `app.css`: the player page shell (login, status, right sidebar, settings, actors list) and the app-wide dialogs
    (`app-message-dialog`, variant, Demiplane and `inventory-picker` dialogs);
  - `chat.css`: the chat log and composer, message cards, rolls, the source preview and roll breakdown popovers (top
    layer, above every window), dragging items to chat, the DM chat page;
  - `compendium.css`: the compendium window, the notes and handouts sections and windows, tool pop-outs;
  - `entry-editor.css`: the catalog entry editor;
  - `daggerheart/sheet.css`: the character sheet (scoped under `.dh`), its widgets, dialogs, floating window and
    Quick Access.

  At equal specificity a later file wins, so a rule that must beat a rule of another area goes into the later file or
  gets a more specific selector. Colours are variables on `:root` in `base.css` (the sheet adds `--hope`, `--fear`,
  `--hp` and similar on `.dh`); rules use `var(--name)`, not literals.
- UI scale (`web/src/ui-scale.ts`): every page is laid out for a 1920x1080 viewport and zoomed to the screen with CSS
  `zoom: var(--ui-zoom)` on `:root`, times the player's "UI size" setting; a pop-out follows the scale of the map
  window that opened it. Sizes stay in `px`. Viewport units are zoomed too, so rules use `--app-vw`, `--app-vh` and
  `--app-dvh` instead of `100vw`, `100vh` and `100dvh`. Pointer coordinates, `getBoundingClientRect` and `innerWidth`
  are viewport pixels: code that writes them into an element's style converts them with `toCssPx`, `cssRect` or
  `cssViewport` first. The map canvas and the 3D dice tray cancel the zoom and draw in device pixels; their
  screen-fixed overlays (labels, handles) grow with `uiScale()`.

## Contracts to preserve

These are the promises other code, saved files and other running copies of the app rely on: the saved map format,
the two network protocols and their version numbers, the automation transaction boundary and the security scope of the
local API. Breaking one breaks users' files or sessions without a compile error, so each change to them needs tests
and, for the protocols, a deliberate version decision.

- Maps use a versioned `.dmmap` JSON format. Reuse the existing model, persistence services and migration paths when changing saved data.
- Multilevel maps have a manifest and per-level map files. Route saves through the application's `SaveTarget` flow so a level save also updates the correct package metadata.
- DM Link and Online Play are distinct protocols. `RemoteCompatibility.VERSION` governs DM Link compatibility; `OnlineProtocol.VERSION` governs browser/host HTTP and WebSocket compatibility. Increment only the affected version for incompatible contract changes, not for compatible fixes or unrelated application changes. DM Link rejects a mismatch before approval and shows both versions; keep that error actionable and covered by tests. The browser client is always served by the host it talks to, so Online Play has no mismatch check: the host sends `OnlineProtocol.VERSION` in `hello`, `dmChatHello` and `/api/session`, and the browser does not compare it.
- Online Play automation executes locally against a staged snapshot, then submits one host batch per workflow. The host validates permissions, supported operations, bounds and stale values on copies, journals the whole batch atomically, and emits no action message for a rejected batch. Client-provided roll results are structurally validated but trusted, not recalculated; see [Host batch transactions](AUTOMATION_V2_SCHEMA.md#host-batch-transactions) and the trust boundary in [AUTOMATION_V2.md](AUTOMATION_V2.md#online-play-transaction-boundary).
- The local control API is opt-in and unauthenticated. Document its trusted-network scope; never describe it as safe to expose to the public internet.
- Catalog automation is data-driven. Do not infer executable rules from names or prose; use the documented metadata shapes and host validation. Keep current schema guidance in `docs/DAGGERHEART_DATA.md`; the automation design contract is in `docs/AUTOMATION_V2.md`, not in the user-facing README.
- Automation v2 is the only automation model. `src\main\resources\daggerheart\automation-v2.schema.json` is the shared structural contract, `web\src\automation` provides strict expression/reference validation and the runtime, and `src\main\java\dmmt\online\automation` is the host side; see `docs\AUTOMATION_V2_SCHEMA.md` for the detailed contract. A structural JSON Schema check alone is not semantic validation. Automation without `rules` (the retired version-1 format) is neither converted nor run: the browser reports it with a visible diagnostic (`v1-source` in the compendium, a notice on the sheet row or effect). Automation v2 changes neither `OnlineProtocol.VERSION` nor `RemoteCompatibility.VERSION`.
  - The browser engine is split by concern. `web\src\automation\runtime\` holds the runtime: `context.ts` (data model, frames,
    declarations), `pools.ts`, `events.ts`, `execution.ts` (one staged run), `passive.ts`, `api.ts` (entry points) and
    `steps\<family>.ts`, with every step type's handler registered in `STEP_HANDLERS` (`steps\index.ts`); the engine reads its player-visible texts
    through `text-source.ts`, where the game registers its text catalog, and imports nothing from `web\src\daggerheart`
    (`architecture.test.ts`). `web\src\automation\validate\` mirrors it: `shapes.ts` (JSON Schema),
    `scope.ts`, `contexts.ts` (placement rules), `texts.ts` (required texts), `size.ts`, `declarations.ts`, `validator.ts` and
    `steps\<family>.ts` with the same families, registered in `STEP_VALIDATORS`. Both tables are mapped types over `Step['type']`,
    so a step type without a handler or validator does not compile; `runtime\index.ts` and `validate\index.ts` are the public APIs.
- Reciprocal item/weapon catalog pairs represent the same inventory stock, one weapon per item unit. Reconcile edits against the previous hydrated sheet before legacy repair so deletion and transfers cannot recreate stock. Equipped weapon lights use the catalog `tokenLight` step and the token's separate `equipmentLight`, never replacing its manual `light`. DM character-light overrides belong to the campaign actor, not the player sheet or map token; store their radius in tiles and apply them to every representation only while light-granting equipment is equipped. DM Link edits use host-owned operations, never replica-owned campaign state. Online light snapshots default missing `castsShadows` to true for older hosts.
- The launcher sets a default JavaFX texture-pool limit before JavaFX starts, while preserving an explicit user override.
- The launcher sets the general and display locales to English before JavaFX starts, while preserving the system's format locale. JavaFX resource bundles use the general locale for built-in control text; JavaFX test startup uses the same policy.

## Browser resources and validation

The desktop app serves the browser client from its classpath, so a web change is visible only after it is built and
copied there. Java and TypeScript have separate test suites.

After changing web code or assets, run `mvn process-resources` from the repository root: it builds `web` into `web/dist` (git-ignored) and copies it to `target/classes/web`. The Java app serves the built classpath resources, not the live `web/src` files; restart the app to load the updated bundle.

Use the existing test suites for the changed surface (`mvn test` for Java and `npm --prefix web test` for the browser client). Prefer focused tests for changed behavior and contracts.

## Documentation maintenance

The docs describe the system as it is, for readers who do not know the code; history belongs in git.

Keep the root README a concise project introduction for prospective users. Put task instructions in the user guide and focused references. Update documentation when public behavior, settings, APIs, saved-data formats or protocol contracts change; do not append per-fix implementation notes or progress logs here.
