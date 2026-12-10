# Developer overview

This page is the entry point for a developer new to the code. It shows the parts of the system and how they talk,
names the ideas the rest of the code relies on, traces two common flows end to end, and says where to start reading
for each kind of task. The [glossary](#glossary) at the end defines the terms the other documents use.

For building, running and testing, see [Build and development](DEVELOPMENT.md). For the package structure and the
rules the code must keep, see [Architecture](ARCHITECTURE.md).

## The parts and how they talk

Everything runs inside one desktop application, started on the DM's computer. It opens the DM window (the editor) and,
on request, a player window on a second screen, a web server for Online Play, a DM Link host or client, and the local
control API. Players never install anything: they use a browser.

```mermaid
flowchart LR
  subgraph desktop ["Desktop application: one Java process"]
    dm["DM window: JavaFX editor"]
    pw["Player window: second screen"]
    chatview["DM chat page in a WebView"]
    server["Online Play server: Javalin"]
    localapi["Local control API: HTTP server"]
    link["DM Link host or client"]
  end
  player["Player page in a browser"]
  popout["Pop-out sheet and tool windows"]
  peer["Other DM desktop app on the LAN"]
  deck["Stream Deck plugin"]
  catalogs[("dmmap-daggerheart: catalog JSON")]
  files[("dmmap-projects and dmmap-campaigns: maps and campaigns")]

  dm -- "in-process calls" --> pw
  dm -- "in-process via OnlineSessionController" --> server
  chatview -- "HTTP + WebSocket on 127.0.0.1, OnlineProtocol.VERSION" --> server
  player -- "HTTP + WebSocket, OnlineProtocol.VERSION" --> server
  popout -- "HTTP + WebSocket, OnlineProtocol.VERSION" --> server
  peer -- "TLS 1.3 over TCP, RemoteCompatibility.VERSION" --> link
  link -- "in-process" --> dm
  deck -- "HTTP, unversioned, no authentication" --> localapi
  localapi -- "in-process: DmControlApi.Host" --> dm
  server -- "reads and writes" --> catalogs
  server -- "reads and writes" --> files
  dm -- "reads and writes" --> files
```

- **DM window** (`dmmt.app.DungeonMasterMapToolApplication`): the editor. See [Desktop application](ARCHITECTURE.md#desktop-application).
- **Player window** (`PlayerWindowController`): a second JavaFX stage in the same process that renders the player view
  of the open map. There is no protocol between the two windows.
- **Online Play server** (`dmmt.online.OnlineSessionServer`): a Javalin web server inside the app. It serves the browser
  client from the classpath and is the authority for campaigns, sheets and chat. `OnlineSessionController` connects it
  to the editor. The port is the `online.port` setting. See [Online Play host](ARCHITECTURE.md#online-play-host) and
  [Online Play](ONLINE_PLAY.md).
- **Browser pages** (`web/src/main.ts` picks one by URL): the player page, a pop-out character sheet (`/sheet/<id>`),
  tool pop-outs, and the DM's chat and compendium pages. The DM window shows the DM pages in a JavaFX WebView
  (`dmmt.ui.DmChatView`, `dmmt.ui.CompendiumWindow`), authenticated by a token in the URL hash; see
  [DM chat](DM_CHAT.md). The host sends `OnlineProtocol.VERSION` in its `hello` messages; the browser bundle is
  always the one the same host serves.
- **DM Link** (`dmmt.remote`): a second desktop app (B) controls this one (A) over TLS on a trusted LAN. Both must have the
  same `RemoteCompatibility.VERSION` and `RemoteWire.PROTOCOL_VERSION`. See [DM Link](DM_LINK.md).
- **Local control API** (`dmmt.api.LocalApiServer`, routes in `dmmt.app.LocalApiRoutes`): an opt-in, unauthenticated
  HTTP server for buttons and scripts, default port 7071. The Stream Deck plugin (`streamdeck-plugin/`) is one client.
  It has no version constant. See [Local control API](API.md).
- **Catalogs** (`dmmap-daggerheart/`): the Daggerheart content as JSON, read by `CatalogFolders` and `HostCatalog`. See
  [Daggerheart data](DAGGERHEART_DATA.md).
- **Maps and campaigns on disk**: maps are packages in the map library folder (`dmmap-projects` by default); campaigns
  (players, sheets, chat history, fog) live in `dmmap-campaigns` by default, managed by `CampaignStore`.

## Five things to understand first

1. **The editor is single-threaded.** Everything in the DM window runs on the JavaFX application thread, so editor state
   has no locks. Slow file work goes through `BackgroundRunner`, which sets `EditorState#isIoBusy()` while it runs;
   edits and local API actions wait while it is set. See [Desktop application](ARCHITECTURE.md#desktop-application) and
   [Threading](ARCHITECTURE.md#threading).
2. **A map is a `.dmmap` package.** `dmmt.model.DmProject` is the map data (image layers, walls, doors, fog, lights,
   tokens, effects, texts), saved as versioned JSON by `dmmt.service.ProjectService` in a folder with its assets. A
   multilevel map is a `.dmlevels` manifest (`MultiLevelManifest`) with one ordinary map package per level. See
   [Contracts to preserve](ARCHITECTURE.md#contracts-to-preserve) and the [user guide](USER_GUIDE.md#2-map-library-left-sidebar).
3. **The Online Play host is the authority, under one lock.** Browsers ask; the host checks, saves and announces.
   Every service of `OnlineSessionServer` synchronizes on `ServerContext.lock`, so an action that reads sheets, rolls
   dice, saves and posts chat is one transaction. Do not give a service its own lock. See
   [Online Play host](ARCHITECTURE.md#online-play-host).
4. **Automation runs in the browser and commits one batch.** A feature's rules run in the player's browser against a
   staged copy of the sheet. When the run completes, the browser sends one batch of operations to
   `POST /api/automation/batch`; the host checks it and applies all of it or none of it. The host trusts the roll
   results the browser reports. See [Automation v2](AUTOMATION_V2.md#online-play-transaction-boundary) and
   [Host batch transactions](AUTOMATION_V2_SCHEMA.md#host-batch-transactions).
5. **Catalog files are the source of truth.** Each entry in `dmmap-daggerheart/<category>/` is one JSON file; the app
   and the catalog editor read and write those files directly, and no code generates them. Rules come from data, never
   from feature names. See [Catalog layout](DAGGERHEART_DATA.md#catalog-layout) and
   [Catalog editor](CATALOG_EDITOR.md#catalog-files-are-the-source-of-truth).

## Flow: a player rolls from the character sheet

```mermaid
sequenceDiagram
  actor Player
  participant Sheet as Sheet vitals.ts and rolls.ts
  participant Dialog as roll-dialog.ts
  participant Host as SheetHost and Connection
  participant Socket as GameSocket
  participant Dice as DiceService and RollResolver
  participant Chat as ChatService
  participant Others as Player pages
  participant DM as DM chat page and DM window

  Player->>Sheet: click a trait tile
  Sheet->>Dialog: SheetRolls.duality opens openRollDialog
  Player->>Dialog: choose options, Roll
  Dialog->>Host: SheetRolls.send records the roll on the SheetBus, calls onRoll
  Host->>Socket: WebSocket message type roll
  Socket->>Dice: DiceService.onRoll under the lock
  Dice->>Dice: RollResolver.resolve rolls the dice and builds the breakdown
  Dice->>Dice: completeRoll adds roll identity and host-side effect lifecycle
  Dice->>Chat: ChatService.deliver
  Chat->>Chat: CampaignStore.appendHistory
  Chat->>Others: ClientChannels.broadcast roll message
  Chat->>DM: toDm: Host.dmMessage and sendToDmChat
  Others->>Others: chat handler adds the card, SheetHost.deliverRoll runs after-roll triggers
```

- Browser: `web/src/daggerheart/sheet/vitals.ts` (the trait tiles), `web/src/daggerheart/sheet/rolls.ts`
  (`SheetRolls.duality`, `SheetRolls.send`), `web/src/daggerheart/sheet/roll-dialog.ts` (`openRollDialog`),
  `web/src/app/sheet-host.ts` (`onRoll`, which sends `{type: 'roll'}` on the `Connection` from `web/src/net.ts`). A
  roll with host-owned options is sent as a sheet action instead (`useSheetAction`).
- Host: `GameSocket` dispatches `roll` to `DiceService.onRoll`, which uses `RollResolver` and `completeRoll`, then
  `ChatService.deliver` (history in `CampaignStore`, sockets in `ClientChannels`) and the Tag Team, Group Action and
  Reaction Roll services' `afterRoll`.
- Receivers: `web/src/app/handlers/chat.ts` (`roll` handler) on player pages; `web/src/dm-chat.ts` (`DmChatPage`) in
  the DM window's WebView; `OnlineSessionController.dmMessage` for the desktop side.

## Flow: a player uses a feature with automation

```mermaid
sequenceDiagram
  actor Player
  participant Sheet as Sheet sheet-actions.ts
  participant Runtime as Automation runtime
  participant Batch as batch.ts
  participant Endpoint as AutomationBatchEndpoint
  participant Ops as AutomationBatch and Batch ops
  participant Store as CampaignStore
  participant Clients as Player pages and DM chat

  Player->>Sheet: click the feature's action
  Sheet->>Runtime: runAndCommit, then runRule
  Runtime->>Runtime: Execution stages each step on a copy, asks for choices and rolls
  Runtime-->>Sheet: completed result with operations
  Sheet->>Batch: commit callback built by hostCommit
  Batch->>Endpoint: commitBatch: POST /api/automation/batch
  Endpoint->>Endpoint: handleAutomationBatch under the lock
  Endpoint->>Ops: AutomationBatch.apply checks permissions, bounds and stale values
  Ops-->>Endpoint: changed sheets, Fear, messages
  Endpoint->>Store: saveBatch: sheets and messages in one write
  Endpoint->>Clients: publishBatch: sheetChanged, roll updates, action messages
  Endpoint-->>Batch: response with the acting sheet and its version
  Batch->>Sheet: acceptSheetVersion
```

- Browser: `web/src/daggerheart/sheet/sheet-actions.ts` (`runSourceAction` and the claim and watch runs),
  `web/src/daggerheart/automation/surfaces.ts` (`runAndCommit`), `web/src/daggerheart/automation/dispatch.ts` (the
  sheet's sources), `web/src/automation/runtime/api.ts` (`runRule`), `web/src/automation/runtime/execution.ts`
  (`Execution`, one staged run) with the step handlers in `web/src/automation/runtime/steps/`,
  `web/src/daggerheart/automation/batch.ts` (`hostCommit`, `buildRequestBatch`, `commitBatch`), wired in
  `web/src/daggerheart/online-sheet-options.ts`.
- Host: `AutomationBatchEndpoint` (route, `applyBatch`, `saveBatch`, `publishBatch`), `AutomationBatch` and the
  `Batch*Ops` handlers (`BatchResourceOps`, `BatchEffectOps`, ...), `SheetStore.withSheetOperation`,
  `CampaignStore.saveSheetsAndResults`, `SheetCommits.sendFeatureState`, `ChatService.deliver`.
- A rejected batch changes nothing and posts no message; a stale sheet is answered with 409 and the latest sheet.

## Where to start reading

| Task | Start here |
|---|---|
| Desktop editor | `dmmt.app.DungeonMasterMapToolApplication#start`, then the collaborator for the area ([list](ARCHITECTURE.md#desktop-application)); `EditorState`, `EditorHistory`; a tool in `ToolHandler` and its `*ToolHandler` |
| Map data and saving | `dmmt.model.DmProject`, `dmmt.service.ProjectService`, `MapSessionController`, `MultiLevelController` |
| Online Play host | `dmmt.online.OnlineSessionServer`, `ServerContext`, `SessionService`; messages in `dmmt.online.protocol.ServerMessage`; the socket in `GameSocket` |
| Browser client | `web/src/main.ts`, `web/src/app/app.ts`, `web/src/app/message-router.ts` and `web/src/app/handlers/`; the map in `web/src/map/map-view.ts` |
| Character sheet | `web/src/daggerheart/view.ts` (`renderSheetView`), `web/src/daggerheart/sheet/context.ts` (`SheetCtx`), `sheet-bus.ts`, `rolls.ts`; the host side in `SheetService`, `SheetStore`, `SheetCommits` |
| Automation | [Automation v2](AUTOMATION_V2.md), then `web/src/automation/schema.ts`, `runtime/index.ts`, `validate/index.ts`; the sheet glue in `web/src/daggerheart/automation/`; the host in `AutomationBatchEndpoint` and `dmmt.online.automation` |
| Catalogs | [Daggerheart data](DAGGERHEART_DATA.md), `dmmt.online.CatalogFolders`, `HostCatalog`, `CatalogEndpoints`, `dmmt.online.automation.CatalogSources`; the editor in `web/src/entry-editor/` ([Catalog editor](CATALOG_EDITOR.md)) |
| DM Link | `RemoteSessionCoordinator`, `RemoteWorkspaceCoordinator`, `RemoteWorkspaceHosting` in `dmmt.app`; transport in `dmmt.remote` |
| Local control API | `dmmt.api.DmControlApi`, `LocalApiServer`, `dmmt.app.LocalApiRoutes` |

[Build and development](DEVELOPMENT.md#recipes) has step-by-step recipes for an editor tool, a sheet page, a server
message type and a step type.

## Glossary

| Term | Meaning |
|---|---|
| Actor | A character of an Online Play campaign (`Campaign.Actor`): a name, an owning player, artwork and a character sheet. A token can stand for an actor on a map. |
| After-roll button, claim | An after-roll rule's control on a roll's chat card. Using it records a claim on the stored roll (`featureUses`), so each character, source and rule uses it once per roll unless the rule is repeatable. See [Per-roll claims](AUTOMATION_V2_SCHEMA.md#per-roll-claims-and-audiences). |
| Used roll options | The list under a roll card's dice and above its buttons: each roll option used on the roll (roll dialog options, consumables, Experiences, and after-roll options used from the card) as its name with cost pills (Hope, Stress, Armor Slots, uses of a consumable, other resources by their label). Hovering a row shows its source. Stored on the roll as `usedOptions`; secret rolls and repeats list none. |
| AppPreferences vs Tuning | `AppPreferences` (`dmmt.app`) holds the values the app remembers between runs, such as window and panel state. `Tuning` (`dmmt.model`) holds every configurable setting with its key, range, default and description. Both are stored in `dmmt-settings.ini`. |
| Batch | The one request (`POST /api/automation/batch`) in which the browser commits a completed automation run: the operations, the sources' expected state and the chat reports. The host applies all of it or none. |
| Campaign | The Online Play data of one group: players, actors and their sheets, chat history, Fear, countdowns, notes and handouts (`Campaign`, `CampaignStore`). |
| Catalog, category, entry | The Daggerheart content in `dmmap-daggerheart/`. A category is one folder (for example `weapons`), served as one envelope; an entry is one JSON file in it. |
| Character sheet | A player character's full game state (traits, tracks, inventory, cards, effects, automation state), stored by the host per actor and shown by the browser's sheet view. |
| DM | The Dungeon Master, the person running the game and the desktop app. Daggerheart calls this role the GM. |
| DM Link | Remote control of one desktop app (host A) from another (client B) over TLS on a LAN. B works on a replica of A's workspace; A stays authoritative and saves. Unrelated to Online Play. |
| Effect | In automation, a named state an `applyEffect` step puts on a character, with a duration and end conditions. On a map, an area shape (circle, box, line, freehand) drawn by the DM. |
| Fear | Daggerheart: the GM's resource pool, gained when players roll with Fear and spent on GM moves. |
| Handout | An image or set of images the DM shows to players, from the handout board (`dmmt.handout`). |
| Hope | Daggerheart: a player character's resource, gained on rolls with Hope and spent on features and help. |
| Library | The app-managed folders of reusable content: the map library (`dmmap-projects`), the token library (`dmmap-tokens`) and the audio library. |
| Local control API | The opt-in HTTP API for external buttons and scripts (`dmmt.api`), without authentication; see [API](API.md). |
| Map, level, multilevel map | A map is one `.dmmap` package. A multilevel map is a `.dmlevels` manifest with one map package per level (floor); the DM and players move between levels. |
| Online Play | The browser session the desktop app hosts for players; see [Online Play](ONLINE_PLAY.md). |
| Player | A person playing in an Online Play session: an account of the campaign that owns actors and logs in from a browser. |
| Replica | In DM Link, client B's copy of host A's workspace, updated from A; B's edits are sent to A as operations. |
| Roll option | A before-roll rule shown as a choice in the roll dialog (for example spend Hope for a bonus); its steps fold into the roll and commit after the send. |
| Rule | One unit of automation: `{id, trigger, condition?, steps}` inside a source's `automation.rules`. |
| Source | Anything that carries an automation block: a catalog entry on a sheet (class feature, card, item, weapon, ancestry), or an effect. |
| Step | One typed instruction in a rule (`spend`, `roll`, `applyEffect`, `choose`, ...), run in order. See [Ordered step primitives](AUTOMATION_V2_SCHEMA.md#ordered-step-primitives). |
| Token | A piece on the map: an image with position, size, vision, light and conditions. It can be plain, an adversary with a statblock, or linked to an actor. |
| Trigger | When a rule runs: `passive`, `action` (the player invokes it), `roll` (before or after a roll), and others in the [schema reference](AUTOMATION_V2_SCHEMA.md#rules-source-scope-and-templates). |
