# Maintainability refactoring plan

Status: Phase 0 done on branch `refactor/maintainability` (2026-12-04); see "Progress" at the end. Everything else is a proposal.

Goal: a software engineer can find, understand, change and extend any feature without AI help. Concretely:
- No production file is longer than about 800 lines.
- Every package or folder has one job, and dependencies point one way.
- Every concept is defined in one place.
- Names and comments describe what the code does now, not how it got there.

Line numbers below are approximate. They come from an audit done on commit `4c554ddd`.

---

## 1. Diagnosis

### 1.1 Size

| | Main | Tests |
|---|---|---|
| Java (`src/main/java`, `src/test/java`) | 109k lines | 68k lines |
| TypeScript (`web/src`) | ~66k lines | ~55k lines, plus 29k lines of snapshots |

Largest production files:

| File | Lines | What it actually is |
|---|---|---|
| `DungeonMasterMapToolApplication.java` | 14,127 | The entire desktop app: about 426 fields and about 730 members |
| `online/OnlineSessionServer.java` | 7,660 | HTTP/WS transport, sessions, and most Daggerheart rules |
| `web/src/automation-v2/convert-v1.ts` | 7,058 | The one-time v1 converter, still called on every catalog load |
| `web/src/automation-v2/runtime.ts` | 3,333 | One `Execution` class of about 2,080 lines with 4 switches covering about 100 step types |
| `render/CanvasMapRenderer.java` | 3,295 | All render passes, configured through static volatile settings |
| `web/src/daggerheart/view.ts` | 3,026 | `renderSheetView`, one function of about 2,190 lines with about 120 closures |
| `ui/MapBrowser.java` | 2,890 | Local and remote library code interleaved |
| `online/AutomationBatch.java` | 2,595 | An `apply()` switch of about 480 lines |
| `web/src/render.ts` | 2,358 | The `MapView` class (92 methods); coherent and well tested |
| `online/automation/AutomationValidator.java` | 2,258 | Deliberate port of `validate.ts` |
| `web/src/daggerheart/v2-sheet.ts` | 2,011 | Sheet automation, roll panel and posted rolls |
| `web/src/automation-v2/validate.ts` | 2,008 | One `Validator` class of about 1,440 lines with about 113 cases |
| `web/src/app.ts` | 1,900 | The `App` class: a 220-line message switch plus every panel |

### 1.2 Pain points, ranked by how much they slow a human down

1. **God classes.** The two Java giants and three TypeScript monoliths (`renderSheetView`, `Execution`, `Validator`) hold most feature logic. Nothing in them can be unit-tested in isolation. 26 Java test files call private App methods by reflection (229 calls), so renaming a method silently breaks a test.
2. **v1 automation still lives in runtime code**, although the migration was a one-time job:
   - `catalog.ts:164` runs `convertV1Automation` on every load.
   - `DmCustomEffects.create` builds new v2 effects through `toV2(v1Shape(...))`.
   - The host converts saved v1 DM effects at hydrate time (OSS:774).
   - The sheet model (`daggerheart/data.ts`) is still typed with `v1-types.ts`. Because of that, about 8 `isV2` duck-type guards and about 26 `'v1'/'v2'` branches are scattered through the code.
3. **The code narrates its own history.** There are about 1,159 "Task XX" references in TypeScript and about 746 in Java. Comments read like "as v1's host did …". 94 TypeScript test files and 23 Java test classes are named after task IDs (`g3b2-…`, `AutomationBatchK8Test`), not after features. None of this makes sense without `AUTOMATION_V2_EXECUTION.md` open.
4. **Layering is muddled and has cycles.**
   - Java: `dmmt.online` mixes three subsystems: transport, campaign persistence and rules. `ui`, `render` and `remote` import it only to get `Campaign`. The cycles are `model↔service`, `service↔render`, `render→ui`, `api↔ui`, `remote→ui` and `lighting↔render`.
   - TypeScript: `automation-v2`, the supposedly generic engine, imports 20 `daggerheart/*` modules, one of them a view. `daggerheart` imports `el` from `login.ts`. One import cycle ties together 69 production modules, counting runtime imports only: most of `daggerheart`, the `automation-v2` runtime, `api.ts`, `chat.ts`, `login.ts` and others. Two smaller cycles exist besides it (`text-catalog`↔`texts`, `expressions`↔`expression-words`). Test fixtures sit in production folders.
5. **One concept is implemented in many places.**
   - The automation step tree is walked by 5–6 separate implementations, and step-type constants are copied between `runtime.ts` and `validate.ts`.
   - Adding a step type touches about 8 files in two languages.
   - The text-key registry exists three times: `TEXT_KEYS` in TypeScript, `TextCatalog.KEYS` in Java, and `texts-keys.json`.
   - Java creates `new ObjectMapper()` in 35 files, has the atomic-write code in 7 classes, a private `sheet(...)` test builder in 34 test files, and `json(...)` in 18.
6. **Stringly-typed protocol.** Java builds 56 message types with about 1,480 `.put("key", …)` and about 3,780 `.path("key")` calls, plus a few hand-concatenated JSON strings. `protocol.ts` is typed, but the Java side has no equivalent, so the two can drift silently.
7. **Compatibility code for a situation that cannot occur.**
   - `Hello` carries 28 capability flags. The client has 39 "update the host" branches.
   - `openRollDialog` takes about 25 positional parameters, most of them `supports…()` callbacks.
   - The client bundle ships inside the host jar, so client and host versions can never disagree.
8. **Errors are swallowed.**
   - The WebSocket catch-all (OSS:445) answers `"Request failed"` without logging anything.
   - There are 34 `catch (… ignored)` blocks.
   - `slf4j-nop` silences Jetty and Javalin.
   - There are two logging systems.
9. **Hidden global state.**
   - TypeScript: 22 module-level `let`s and 71 module-level `Map`/`Set`s, for example the `api.ts` `configure*` toggles and the claim sets in `v2-sheet.ts`.
   - Java: `CanvasMapRenderer` uses static volatile settings. `OnlineSessionServer` declares its mutable fields all over the file and mixes `synchronized`, a lifecycle lock, `ConcurrentHashMap` and plain `HashMap`.
10. **Repository friction.**
    - The built web bundle is committed: 299 files, touched by 260 of 1,121 commits.
    - Duplicate condition-icon folders.
    - A tracked `.bak` doc.
    - `web/checks/` holds manual HTML harnesses that nothing runs automatically; 3 of 24 were broken.
    - Snapshot files total 29k lines, and nobody reviews them.

### 1.3 What is already good (keep it)

**Java:**
- `Tuning` is a typed settings registry.
- About 440 records.
- `model`, `service` and `online` are free of JavaFX.
- The Javalin route table is clean.
- `OnlineSessionServer.Host` is a clean seam to the UI.
- `remote` consists of small single-purpose classes.
- The dependency list is small.

**TypeScript:**
- Strict `tsconfig` with almost no `any`.
- A single `el()` DOM helper, with almost no `innerHTML`.
- `protocol.ts` is a discriminated union.
- `store.ts` is small.
- `entry-editor/descriptors.ts` is data-driven and checked against the schema. Use it as the model for other code.

**Deliberate duplication:** the Java ports of the automation code (`AutomationValidator`, `Expressions`, `HostEvaluator`, `PassiveStatFold`, `BrowserStatRules`) exist because the host is the authority. Keep them, but govern them with shared fixtures (Phase X3). Do not restructure them independently of their TypeScript originals.

---

## 2. Target architecture

### Java packages, dependencies pointing downward only

```
dmmt.app            Application bootstrap, wiring, stage (~600 lines)
dmmt.ui.*           JavaFX views/controllers (editor, library, party, audio, online, remote)
dmmt.online.server  Javalin transport: routes, sessions, channels, broadcaster
dmmt.online.protocol  message records (one per WS/HTTP message type)
dmmt.daggerheart.*  rules + automation host (validator, evaluator, batch ops, death, rest, …)
dmmt.campaign       Campaign, CampaignStore, notes, handouts
dmmt.render         render passes, fed by an injected RenderSettings
dmmt.audio / dmmt.remote / dmmt.lighting / dmmt.api
dmmt.service        library, settings, IO helpers (Json, AtomicFiles)
dmmt.model          plain data, depends on nothing above
```

ArchUnit tests enforce the dependency direction.

### TypeScript folders

```
web/src/
  core/          dom.ts (el, button, dialog), util/json.ts, store, api client
  app/           App shell, message-router.ts (typed handler map), panels
  map/           MapView orchestrator + input/camera/vision/layers
  automation/    generic engine: schema, expression, step-tree, validate/, runtime/ (step handler registry)
  daggerheart/   rules, data model (v2-typed), automation host glue (surfaces, dispatch, lifecycle)
  sheet/         sheet shell, pages/, roll-dialog, roll-panel, edit-controls (SheetCtx-based)
  entry-editor/  unchanged structure; split test-run.ts
  test-support/  fixtures and DOM helpers; production code cannot import them
```

A dependency check (dependency-cruiser, or the existing `graph.mjs` script) runs in `npm test` and fails the build on new cycles and on `automation → daggerheart` imports.

---

## 3. Plan

Rules for every step:
- One concern per PR or branch.
- Pure moves and renames come before behaviour changes.
- `mvn test` and `npm test` must pass at every step.
- No feature work is mixed into a refactor commit.

Each phase can be handed to its own session, following the existing `AUTOMATION_V2_EXECUTION.md` style.

### Phase 0: Shared groundwork (S, low risk)

| Step | Change |
|---|---|
| 0.1 | Build the web bundle during Maven (`frontend-maven-plugin` or `exec` in `generate-resources`, output to `target/classes/web`). Untrack `src/main/resources/web` and update `packaging/verify-package.ps1`. |
| 0.2 | Delete `docs/AUTOMATION_V2_SCHEMA.md.bak`, the duplicate `condition-icons` folder and the broken harnesses in `web/checks/`. |
| 0.3 | Add `.gitattributes` to normalise line endings. Some Java files use CRLF, which breaks grep. |
| 0.4 | Record a baseline: test counts, and the current package and folder dependency graph as ArchUnit and import-graph baselines. These only forbid *new* violations. Coverage reports are deferred to X1, the only step that deletes tests on purpose. |
| 0.5 | Write a comment and naming policy into `docs/DEVELOPMENT.md`: no task IDs, no history narration, and test files named by behaviour. |

### Phase X: Cross-language work (do this before the per-side phases where noted)

| Step | Change | Effort/Risk |
|---|---|---|
| X1 | **Remove v1 completely.** Do this before Phase F3 and Phase J2.<br>(a) Run a throwaway script that freezes the *converted* v2 output for every test fixture that converts v1 at test time (about 73 TypeScript tests), then point those tests at the frozen JSON or at the live catalogs.<br>(b) Delete `convert-v1.ts` (after moving the ~250 live lines into `dm-effects.ts` and `vitality.ts`), `data-migration*`, `migration-v1-reference.ts`, `inventory*.ts`, `hold-back.ts`, `v1-archive.ts`, the 32 parity tests, v1 snapshots, the v1 fixtures (about 6.3 MB), and the stale npm scripts.<br>(c) Retype the `data.ts` automation fields as v2, then delete `v1-types.ts` and the `isV2` guards.<br>(d) Java: create DM effects directly as v2, drop the hydrate-time conversion and the `isLegacy` branches, and remove v1 tests and fixtures.<br>(e) Before merging, check that every real campaign and the ~7 characters load without diagnostics. | L / medium |
| X2 | **Remove host-capability flags.** Delete the `Hello` capability booleans, the "update the host" branches and the `supports…` callbacks. This shrinks `openRollDialog` to an options object. | S–M / low |
| X3 | **Shared contracts.**<br>(a) Make one `texts-keys.json` the single source for text keys; TypeScript imports it and Java reads it. Delete `TEXT_KEYS` and `KEYS`.<br>(b) Add a protocol contract test: a shared fixture of sample messages that both test suites parse, plus a check that the Java message set matches `protocol.ts`.<br>(c) Give every Java port a shared conformance fixture that both `mvn test` and `npm test` run. | M / low |
| X4 | **Strip history prose.** Do this per file, *as part of* the phase that touches the file rather than as a separate big-bang pass, to avoid churn. | M / low |

### Java track

| Phase | Work | Effort/Risk |
|---|---|---|
| **J1 Safety net** | Create a `dmmt.testkit` package: `Sheets.sheet(...)`, `Json.json(...)`, an `OnlineServerHarness` (start, log in, WS inbox) and FX helpers. Delete the 34 and 18 private copies. Add golden-message characterization tests for `OnlineSessionServer` (login, sheet save/patch, roll, feature, batch, chat, death move). Rename the 23 task-ID test classes. Split `OnlineSessionServerTest` (9,490 lines) along the same lines as the OSS split. | M / low |
| **J2 Quick hygiene** | Log the exception in every catch-all and ignored IO catch. Replace `slf4j-nop` with `slf4j-jdk14` and keep one logger (`dmmt.log.Log`). Introduce `Json.MAPPER` and replace the 35 `new ObjectMapper()` calls. Add `AtomicFiles.write` and use it in the 7 places. Run an IDE pass that turns the ~985 inline fully-qualified names into imports. Move all OSS fields to the top of the class and document which lock guards each one. | S / low |
| **J3 Split the App** (one PR per extraction, pure moves) | 1. `EditorHistory` (undo/redo, fog snapshots).<br>2. `EditorState` holder (project, file, level, camera, selection, tool) that every extracted class receives.<br>3. `LocalApiRoutes` (move onto Javalin or a route table; add a `requireIdle()` guard).<br>4. `PlayerWindowController`.<br>5. `MapSessionController` (open, save, autosave, switch) and `MultiLevelController`.<br>6. `WallPortalEditing`, `OverlayEditing`, `TextEditing`, `TokenEditing`, `LightEditing`.<br>7. `DmCanvasController`, which turns the 850-line `installDmInteractions` plus the `EditorTool` enum into one strategy class per tool.<br>8. `ControlsPanel` and sidebar builders.<br>9. `OnlineMapCoordinator` and `RemoteWorkspaceCoordinator`.<br>10. `BackgroundRunner`.<br>As each piece moves, replace the reflection-based tests with tests against the new class. Target: the App is under 800 lines. | L / medium (FX thread and `ioBusy` invariants) |
| **J4 Split OnlineSessionServer** | Transport first: `Broadcaster`/`ClientChannels`, `PlayerSessions`, `MapPublisher`. Then `ChatService`, `DiceService`, `SheetService`, `FeatureService` (features, rest, foraging, crafting), `DeathMoveService`, `CardSharingService`, `AutomationBatchEndpoint`, `CatalogEndpoints` and `HandoutAssetEndpoints`. Each service receives a `SessionContext` (campaign, store, texts, broadcaster) and owns its own state and lock. Keep the `Host` interface. Afterwards move `Campaign*` to `dmmt.campaign` and the rules classes to `dmmt.daggerheart`. | L / medium–high (concurrency; J1 golden tests are essential) |
| **J5 Typed protocol** | Create `dmmt.online.protocol` records, one per message type, serialised with `Json.MAPPER`. Replace hand-built JSON. Add typed accessors for repeated sheet paths. | M / low–medium |
| **J6 Remaining large classes** | `AutomationBatch`: replace the `apply()` switch with an operation registry (`Map<String, OpHandler>` plus `OpContext`). `CanvasMapRenderer`: split into `LightingPass`, `FogPass`, `WeatherPass`, `TokenDecorations`, `TextPass` and `OverlayPass`, with an injected `RenderSettings` instead of static volatiles. `MapBrowser`: introduce a `LibrarySource` interface with local and remote implementations, plus `LibraryContextMenu` and `LibraryDragDrop`. `PartyDock`: extract `PortraitStrip` and `ActorTreeMenu`. Move the App's `PREF_*` keys into the `Tuning`/`Preferences` registry. | L / medium |
| **J7 Data, not names** | Move the rules keyed on card names (`CopycatCards`, `InvisibilityEffects`, `BrowserStatRules:115`) into catalog metadata, and the tier formula (OSS:4885) into one `Rules.tier(level)`. This is what `ARCHITECTURE.md` already requires. Break the remaining package cycles (an `Icons` leaf package, `model` no longer depending on `service`). Tighten ArchUnit to the target graph. | M / medium |

### Frontend track

| Phase | Work | Effort/Risk |
|---|---|---|
| **F1 Primitives and folders** | Move `el` from `login.ts` to `core/dom.ts` (re-export at first), together with `button` and an `openDialog({title, body, actions})` helper. Add `util/json.ts` to replace the 4 `isObject` copies, and deduplicate `signed`. Create `automation/step-tree.ts` to replace the 5–6 walkers, and `step-sets.ts` to replace the copied `PASSIVE_ONLY` etc. Move fixtures and test helpers into `test-support/`, with a lint rule that production code may not import them. Break the `text-catalog ↔ texts` cycle by moving the formatter into a leaf module. | S / low |
| **F2 App shell** | Replace `App.handle()`'s switch with a typed handler map keyed on `ServerMessage['type']`, which checks exhaustiveness. Extract `settings-panel`, `tools-panel`, `token-conditions` and `sheet-host`. Turn module singletons (`api.ts` `configure*`, `engine.ts gmFear`, claim sets) into a `SheetSession` object passed in explicitly. | M / low–medium |
| **F3 Sheet view** (after X1, X2) | Introduce `SheetCtx {c, opts, render, canEdit, bus, session}`. Split `renderSheetView` page by page into `sheet/pages/*.ts`, one PR per page. Extract `header`, `vitals`, `edit-controls`, `roll-dialog`, `sharing` and `sheet-bus`. Split `v2-sheet.ts` into `sheet-actions`, `roll-panel`, `posted-roll` and `roll-triggers` (with a `ClaimTracker` class replacing the module-level sets). Move hard-coded player-visible strings into `texts.json` (about 100 in `view.ts`, `app.ts` and `mancer.ts`), following a written rule for what counts as UI chrome and what counts as game text. | L / medium |
| **F4 Automation engine** | Split `runtime.ts` into `runtime/context.ts`, `pools.ts`, `execution.ts`, `passive.ts`, `api.ts` and `steps/<family>.ts`, registered in a `Record<Step['type'], Handler>` table. Split `validate.ts` the same way, mirroring the runtime families. Make "add a step type" a documented checklist that a test enforces (every schema step has a runtime handler, a validator, a descriptor and a summary). Keep the Java validator's structure aligned with the new split. | L / medium |
| **F5 Layering** | Move the Daggerheart-specific parts of `automation-v2` (surfaces, dispatch, lifecycle) into `daggerheart/automation/`. Rename `automation-v2` to `automation`. Break the 8-file cycle by extracting the types that `engine.ts` exports into `daggerheart/types.ts`. Tighten dependency-cruiser to the target graph. | M / medium |
| **F6 Map and remaining modules** | `render.ts`: extract `map/input`, `camera`, `vision` and `layers/*`, keeping `MapView` as the orchestrator. Lower priority, because it is coherent and well tested. Split `surfaces.ts` into four modules and `entry-editor/test-run.ts` into three. | M / low |
| **F7 Names and tests** | Rename the `*-v2.ts` files that no longer have v1 siblings (`rest-v2` → `rest-rules`, `mitigation-v2` → `damage-mitigation`, `v2-sheet` → `sheet-automation`, …). Rename the 94 task-coded test files by feature. Replace large snapshots with targeted assertions where a snapshot only locks in incidental output. Split CSS per area (`map-ui.css`, `entry-editor.css`, `sheet.css`) and move hard-coded colours into the existing variables. | M / low |

### Suggested order

```
0 ──► X1 (v1 removal) ──► X2 (capability flags) ──┬──► J1 ► J2 ► J3 ► J4 ► J5 ► J6 ► J7
                                                  └──► F1 ► F2 ► F3 ► F4 ► F5 ► F6 ► F7
X3 alongside J5 / F4;  X4 continuously.
```

After X2, the Java and frontend tracks are independent and can run in parallel.

Do X1 first. It deletes the most code (roughly 10k production lines and 20–30k test and snapshot lines), it removes the dual-model reasoning that makes every later step harder, and it is already the owner's decision.

---

## 4. Quick wins (each under a day, any time)

- Log the exception at OSS:445 and in the ignored IO catches (OSS:931, 1872, 7516).
- Replace `slf4j-nop` with a real binding.
- Delete the `.bak` doc, the duplicate icons and `witch-view.ts` (dead in production).
- Delete `inventory-doc.ts`, `catalog-folders-cli.ts`, `data-migration-cli.ts` and their npm scripts.
- Replace `new ObjectMapper()` with one shared instance. Add `AtomicFiles.write`.
- Replace inline fully-qualified names with imports (IDE pass).
- Fix the contradictory javadoc on v1 modifiers in `CharacterSheetRules` and `BrowserStatRules`.
- Move `el` into `dom.ts`. Use one `isObject`.
- Extract `EditorHistory` from the App.

## 5. Definition of done

- No production file is over about 800 lines, and no function is over about 80 lines. Tested by `CodeSizeTest` (Java) and `code-size.test.ts` (TypeScript), with a shrinking allow-list.
- ArchUnit (`ArchitectureTest`) and the import-graph test (`architecture.test.ts`) enforce the target dependency graph, with no cycles.
- No task IDs in comments in `src/` or `web/src`, checked by `TaskIdCommentTest` and `task-id-comments.test.ts`. History narration is removed by hand; "v1" stays where it describes current handling of leftover data.
- No test depends on the production data in `dmmap-daggerheart/`, checked by `ProductionDataGuardTest` and `production-data-guard.test.ts`. Only the two validity-only tests read it.
- Built artefacts are not tracked in git.
- Each cross-language contract (protocol, text keys, automation ports) has one shared fixture that both test suites run.
- `docs/ARCHITECTURE.md` describes the new layout, and `docs/DEVELOPMENT.md` has short recipes for "add a message type", "add a step type", "add a sheet page" and "add an editor tool".

---

## Progress

### Phase 0: done (2026-12-04)

- **0.1 Web bundle built by Maven.**
  - Vite writes to `web/dist` (git-ignored).
  - `pom.xml` runs `npm run build` in `generate-resources` (exec-maven-plugin). A profile runs `npm ci` first when `web/node_modules` is missing. `-Dskip.web` skips both.
  - `web/dist` is a Maven resource with `targetPath` `web`.
  - `src/main/resources/web` (299 files) is no longer tracked.
  - CI sets up Node 20 and runs `npm test` before `mvn verify`.
  - `verify-package.ps1` needed no change: it still checks `web/index.html` and every HTML asset reference inside the jar.
  - The build instructions in `ARCHITECTURE.md`, `AUTOMATION_V2.md`, `DAGGERHEART_DATA.md`, `web/README.md` and `.github/copilot-instructions.md` now say "run `mvn process-resources`".
- **0.2 Removed.**
  - `docs/AUTOMATION_V2_SCHEMA.md.bak`.
  - `src/main/resources/condition-icons`: the desktop now gets the icons from `web/public/condition-icons` through a Maven resource, so the classpath path is unchanged.
  - The 3 broken `web/checks` harnesses: `blood-hunter`, `companion` (both read the removed single-file `classes.json`) and `roll-dialog-scroll` (imports the removed `sorcerer-view.ts`). The other 21 still load and are kept as manual visual checks.
- **0.3 `.gitattributes`.**
  - `text=auto`, CRLF for `.bat`/`.cmd`, and binary types listed explicitly.
  - The index was already LF everywhere, so nothing was renormalised.
- **0.4 Baselines.**
  - Java: `src/test/java/dmmt/ArchitectureTest.java` (ArchUnit 1.4.1) with a frozen store in `src/test/resources/archunit_store`. It covers package cycles, `dmmt.ui` imported from lower layers, and `dmmt.model` depending on other packages. A strict rule says `model`, `service`, `lighting`, `log` and `online.automation` use no JavaFX.
  - Browser: `web/src/architecture.test.ts` with `architecture-baseline.json`, recording 3 cycles (the largest has 69 modules) and 47 `automation-v2 -> daggerheart` imports.
  - Test counts at the end of Phase 0: `mvn verify` 3,185 tests (0 failures, 2 skipped); `npm test` 264 files, 4,868 tests, all passing.
- **0.5 Conventions.** Added as "Code conventions" in `docs/DEVELOPMENT.md`.

### Build speed: done

- **Slow IntelliJ build.** It came from javac's generic inference over the ~750-argument `Map.ofEntries` in `TextCatalog.KEYS`: 4–5 min per compile. An explicit type witness brings the full main compile to about 25 s. X3a (keys as data) removes the map entirely.
- **Web build.** Maven calls `web/scripts/build-if-stale.mjs`, which skips `npm run build` when the hashed inputs are unchanged.
- **Test JVMs.** Surefire runs 4 JVMs (`-Dtest.forks=1` for one).
- **Snapshots.** `*.snap` is checked out with LF line endings.
- **IDE settings.** The ones the owner has to change are in `docs/DEVELOPMENT.md`, "Build performance".

### X1 (Java part, d) and J2: done

- DM effects are built directly as v2. Equivalence with the old v1-shape conversion was checked on the fixture and on 200,000 random definitions before the old path was deleted.
- Hydrate-time conversion, the catalog copy conversion endpoint (`POST /api/dm/catalog/{category}/convert`), the v1 field checks and the v1 tests are gone. Leftover v1 automation is refused with `SourceAutomation.legacyProblem`.
- J2:
  - Catch-alls log.
  - `slf4j-jdk14` replaces `slf4j-nop`.
  - `JsonMappers.MAPPER` is the shared mapper.
  - `AtomicFiles` is used for every replace-by-temp-file write. It retries a move held by another process (Windows scanners).
  - Inline fully-qualified names were replaced with imports.
  - OnlineSessionServer's fields are documented with the lock that guards each.

### Java track: done

- **J1 safety net.** `dmmt.testkit` (Json, Sheets, Fx, Await, WsInbox, OnlineServerHarness, GoldenJson) replaces private helper copies. Golden transcripts in `src/test/resources/golden/online-server/` pin the server's messages. The 9,300-line OnlineSessionServerTest is split into 14 `OnlineServer<Area>Test` classes, and test classes are named by behaviour.
- **J3 the App.** It went from 14,127 lines to about 740.
  - One handler class per editor tool.
  - Collaborators get explicit dependencies (`EditingContext`, `SessionContext`, small `Host` interfaces, adapters in `EditingHosts` / `ControllerHosts`) instead of the whole application.
  - Preferences live in `dmmt.app.AppPreferences`, with the same settings keys.
- **J4 OnlineSessionServer.** It went from about 7,700 lines to a 537-line assembler.
  - The work moved into about 20 services in `dmmt.online` (sessions, channels, map publisher, chat, dice and `RollResolver`, sheets, features, rest, death moves, card sharing, batch, catalog and handout endpoints).
  - All services share one lock, the server instance. `sessionId` is now volatile.
  - The capability gates and the legacy `sheetFeature` / `sheetInventory` pushes are removed (owner approved).
- **J5 typed protocol.** Records in `dmmt.online.protocol.ServerMessage`, one per message type, serialise byte-identically. `SheetTrack` replaces the repeated path chains. A shared contract fixture keeps the Java and TypeScript message sets equal.
- **J6 large classes.**
  - AutomationBatch is an operation registry.
  - CanvasMapRenderer is split into render passes, with injected `RenderSettings` and identical pixels.
  - MapBrowser is split into a `LibrarySource` with local and remote implementations, plus menu, drag-drop and thumbnails.
  - PartyDock is split into portrait strip, tree menu and cells.
- **J7 data, not names.**
  - Card rules come from catalog data: `borrowCard`, `replaceAncestry`, `emptiesOffLoadout`, `startingKit`, `startingPotion` and class `guide`.
  - The tier formula lives in one place on each side.
  - The package cycle shrank from 9 packages to 3 (service, render, lighting). The model and ui rules are strict, and new strict layer rules were added.
- **Automation validator.** The Java validator is split by step family, with a `StepChecks` registry and a test that every schema step type has a check.
- **File safety.** Map, level, manifest and tag files are read into memory and replaced atomically under a shared lock. This fixed a real Windows bug where a save could fail while a background load read the file.

### Frontend track: done

- **F1 primitives.** `core/dom.ts` (`el`, `button`, `openDialog`), `core/util/*`, `automation/step-tree.ts` and `step-sets.ts`, and `test-support/`.
- **F2 app shell.** `app/` with panels, a typed `message-router.ts` (a missing handler is a compile error) and a per-connection `SheetSession`.
- **F3 sheet view.**
  - `daggerheart/sheet/` has one module per page plus header, vitals, roll dialog, roll panel, sheet actions, roll triggers and `ClaimTracker`.
  - `view.ts` went from 3,016 lines to 194.
  - About 400 player-visible strings moved to texts.json.
- **F4 automation engine.** `automation/runtime/` and `automation/validate/` hold one step handler and one validator per step type in mapped tables. `step-types.test.ts` enforces the add-a-step-type checklist.
- **F5 layering.**
  - The engine (`web/src/automation`, renamed from `automation-v2`) imports nothing from the game; a strict test enforces this.
  - The Daggerheart glue lives in `daggerheart/automation/`.
  - The engine gets its texts through a registered `TextSource`.
- **F6 map.** `render.ts` became `map/` (view, camera, input, vision, `layers/*`). The "Test it" sandbox is split into three modules.
- **F7 names.**
  - No `-v2` file or identifier names remain.
  - Task-coded test files are renamed by behaviour.
  - Stylesheets are split by area under `web/src/styles/`, with colours in variables and identical rendering.

### Cross-language: done

- **X1:** v1 automation is removed on both sides, and coverage was restored with behaviour tests. The Java v1 test oracles were replaced by direct expectations.
- **X2:** the host-capability flags are removed.
- **X3:** one shared key list, `src/main/resources/daggerheart/texts-keys.json`, replaces the four hand-kept lists. A protocol contract fixture is shared by both suites.
- **X4:** task IDs and history narration are stripped from comments on both sides.

### Test data: done

Tests use only test-owned data, by owner decision:
- the fictional entries in `src/test/resources/test-catalogs/`;
- generated test texts (`node web/scripts/generate-test-texts.mjs`).

`ProductionDataValidityTest` and `production-data-validity.test.ts` are the only tests that read `dmmap-daggerheart/`, and they check validity only. Guards on both sides fail when any other test reads it. Real-data sweeps and large snapshots of real wording were replaced by generic tests per mechanism.

### Open points for the owner

- **Remaining package cycle** (service, render, lighting). AppSettings applies texture and fog defaults that live in `render.OverlayTextures` and `CanvasMapRenderer`. Breaking it means splitting OverlayTextures' settings data from its rendering, while keeping the settings file byte-identical.
- **Code still over the size limits**, recorded in the shrinking allow-lists:
  - Java: 17 files and 33 methods (for example `PassiveStatFold`).
  - TypeScript: 6 files and 51 functions (for example `openRollDialog`, `buildRollPanel`).
- **Remaining name lookups in production code:**
  - `RestService.FORAGED_ITEMS` holds real consumable ids.
  - `DeathMoves` uses the `resources.death-mask` pool id.
  - `SpecialCardActions.migrateVitality` names its effect "Vitality".
  - The `Copycat/` key prefix stays because saved data uses it.
- **Player-visible text still in code:** "Compendium - ", "ACTION USED", "Combo Strike rolls", the "DAMAGE TAKEN" protocol markers (these must stay parseable in stored history), and about 25 automation-authoring error messages.
- **Generic starting traits** stay in code (`GENERIC_TRAITS`).
- **Legacy doubling labels and the "Death move - " title prefix** are kept: no stored data needs them, but tests pin them.
- **Unconfirmed finding:** a rejected `AutomationBatch.apply` may leave `automationState` changed on the sheet object it was given. Worth a focused test.
- **DM chat unread after a reconnect:** messages that arrive while the DM chat page is disconnected come back through `dmHistory` on reconnect and are not marked unread. Whether they should be is a product decision.
- **Raw sandbox message:** the entry-editor sandbox shows a raw `blocked.unavailableCondition …` text when a condition depends on a pool whose source is not on the sheet.
- **Test names that still carry real entry names:** `VowkeepersPanoplyWatchRulesTest`, `WitchItemsAndLinkedPoolsTest`, `MartialPreparationGrantsTest`, `z1-witch-linked.json`, `UPDATE_WITCH_ITEMS_FIXTURE`. Their data is fictional; only the names remain.
- **Possible production performance work** found while profiling slow tests:
  - The Test-it sample sheets recompute derived stats repeatedly.
  - The automation tab revalidates the whole entry on every field.

### Decisions taken without the owner (review these)

- **Root-package collaborators.** The App's collaborators that use `dmmt.ui` live in the root package `dmmt`, not in `dmmt.app`. `ArchitectureTest` allows only `dmmt` and `dmmt.ui..` to depend on `dmmt.ui`, and loosening an architecture rule was left to the owner.
  - *Open question:* should the rule also allow `dmmt.app..`? If so, moving the classes is a mechanical package move.
- **Damage tags.** Creating a DM effect still refuses two damage modifiers that differ only in their damage tag. This preserves behaviour, although v2 could apply both.
- **Old sheet readers.** Legacy readers that are not v1 automation are kept:
  - The v1 `usage` map: real data still has entries.
  - `FeatureOrigins.fillLegacy`, `markLegacyVulnerable` and `PartyGrants.migrateStored`: no real data matches them. They are candidates for removal.
- **Possible race (fixed).** `sessionId` (now in `ClientChannels`) is volatile.
- **Second Vitality use.** The host does not refuse a second permanent Vitality; the browser's catalog `require` step does. This is in line with "no anti-cheat checks on the host".
- **Every equipment entry has an image.** This was a content rule of an old test. It is no longer checked, because the validator allows an empty image.
- **Descriptor examples.** The editor's step examples name real entries. `production-data-validity.test.ts` checks that they resolve, which is a code-to-data link rather than pure format.
- **Known flake.** Tests sometimes fail with "Failed to delete temp directory … used by another process" (Windows Defender or indexer). A failing class passes when rerun alone. Defender exclusions for the repository and `~/.m2` would avoid this; that security trade-off is the owner's call.
