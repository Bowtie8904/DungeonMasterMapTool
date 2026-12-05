# Development and build

| What | Details |
|------|---------|
| Operating system | Windows (primary target), macOS or Linux with JavaFX support |
| Java | **JDK 25 or newer** (the build uses release 25) |
| Build tool | [Apache Maven](https://maven.apache.org/) 3.8+ (or use the `.mvn` wrapper folder if present) |
| Node.js | **20 or newer** with npm on the `PATH`: Maven builds the browser client in `web` |
| Displays | One screen is enough; a **second screen** is needed for the player view |
| Memory | 2 GB free RAM recommended; large maps (>4096 px) use a disk cache |
| Map source (optional) | `.dd2vtt` / `.uvtt` files, e.g. from Dungeon Alchemist, or your own images |

## Build and run

Windows builds made with `packaging\build-exe.bat` (including its console wrapper) and CI include
the nine Daggerheart catalogs as `app\dmmap-daggerheart-shipped`; the app copies them into its editable `app\dmmap-daggerheart`
on first start and updates that folder after an update without replacing entries the DM changed (see
`docs/DAGGERHEART_DATA.md`, "Shipped catalogs and app updates"). Browser HTML, JavaScript/CSS,
desktop and browser condition icons, the application icon and desktop styles are bundled inside
`app\DungeonMasterMapTool.jar`. Keep the complete application folder, not just its EXE.
Each Windows build checks these resources against the source files before reporting success.
You can repeat the resource check with `powershell -NoProfile -ExecutionPolicy Bypass -File packaging\verify-package.ps1`
(use `-AppImage <folder>` for another app image). This checks package contents, not a live play session.

Every Maven build compiles the browser client: `generate-resources` runs `npm run build` in `web` (and `npm ci` first when
`web/node_modules` is missing) and copies `web/dist` to `target/classes/web`. The built bundle is not committed. Add
`-Dskip.web` to skip the browser build when `web/dist` is already current. The desktop condition icons come from
`web/public/condition-icons`, the browser client's copy.

```powershell
# run from the source tree
mvn javafx:run

# or build a runnable "fat" jar and start it
mvn package
java -XX:+UseCompactObjectHeaders -jar target\DungeonMasterMapTool-1.0-SNAPSHOT-all.jar

# run the unit tests
mvn test

# run the separate Online Play browser tests
npm --prefix web test
```

Main class: `dmmt.DungeonMasterMapToolLauncher`.

Tests use temporary copies of `src/test/resources/dmmt/service/test-settings.ini`, never the project-root
settings files, in both Maven and IDE JUnit runs. Keep any additional settings fixtures in test resources.
Profiler accounting tests use deterministic timing rather than real-time waits.
Remote rejection tests check certificate pins and compatibility versions separately so TCP backlog contention cannot mask the intended rejection.
Remote asset-transfer integration tests use a longer finite TLS deadline to allow for slow CI runners; they still check
that stopping the server promptly releases sockets and unpublished staging files.
To regenerate the optional built-in defaults reference, explicitly run
`mvn test -Dtest=DefaultSettingsFileTest -Dupdate.default.settings=true`.

Data locations:

- **Map library:** `dmmap-projects` beside `dmmap-audio` by default (created on first use, git-ignored; configurable with `library.folder`).
- **Settings:** `dmmt-settings.ini` next to the jar (see [Settings reference](SETTINGS.md)); override with `-Ddmmt.settings=<path>`.
- **Image tile cache:** `%LOCALAPPDATA%\DungeonMasterMapTool\image-cache` (fallback `~/.dmmt/image-cache`); entries unused for 60 days are pruned.

## Build performance

- **Browser build:** Maven runs `web/scripts/build-if-stale.mjs`, which runs `npm run build` only when a content hash of
  `web/src`, `web/public`, the web config files, `package-lock.json` and the automation schema differs from the last
  successful build (stored in `web/node_modules/.cache/dmmt-web-build.sha256`). Unchanged sources cost well under a
  second instead of about 30 s. Delete `web/dist` to force a rebuild; `-Dskip.web` skips the step entirely.
- **Test JVMs:** `mvn test` spreads test classes over 4 JVMs (`test.forks` in `pom.xml`; `-Dtest.forks=1` for one).
  Each JVM runs one test at a time, so tests must not share files, ports or system properties across JVMs: use
  `@TempDir`, port 0 and the settings isolation described above. The longest class (`OnlineSessionServerTest`) bounds
  the wall time.
- **javac generic inference:** a generic varargs call with hundreds of generic arguments, such as
  `Map.ofEntries(Map.entry(...), ...)` with hundreds of entries, makes javac's inference superlinear (minutes for one
  file). Keep long lists as data (a JSON resource read at startup) rather than code literals.
- **IntelliJ:** build with IntelliJ itself (Settings > Build Tools > Maven > Runner: *Delegate IDE build/run actions
  to Maven* off). IntelliJ does not run the browser build; run `npm --prefix web run build` (or any Maven build) after
  web changes so `web/dist` is current. Mark `.claude` (agent worktrees with full copies of the sources) as excluded.

## Technology stack

| Area | Technology |
|------|------------|
| Language / runtime | Java 25 (LTS) |
| UI and rendering | JavaFX 25 (Canvas rendering, custom dark CSS theme) |
| Icons | Ikonli with Material Design Icons 2 |
| Rich text editing | RichTextFX |
| Geometry / line of sight | JTS Topology Suite |
| JSON (dd2vtt import, `.dmmap` save format) | Jackson |
| Remote session certificate generation (internal) | Bouncy Castle PKIX; Java TLS 1.3 for connections |
| Boilerplate reduction | Lombok |
| Build | Maven (maven-shade-plugin for the fat jar, javafx-maven-plugin for `javafx:run`) |
| Tests | JUnit 5 |

Maps are saved in a versioned JSON format (`.dmmap`) that is identical for imported and custom maps, so every feature works on both.

## Code conventions

These rules apply to all new and changed code. Existing code is brought in line as it is touched.

**Comments describe the code as it is now.**

- Explain what code does and why, as a contract a reader can rely on. Do not narrate history ("previously", "now",
  "as v1 did", "moved from", "the user decided"): that belongs in commit messages.
- No task or ticket IDs ("Task K8", "G3b2") in code, comments, file names or test names (comments are tested, see below).
  A plan document may use IDs; the code must make sense without it.
- Do not leave commented-out code. Delete it; git keeps it.

**Names say what a thing is.**

- Test classes and files are named after the behaviour they cover (`DamageMitigationTest`, `rest-rules.test.ts`), not
  after the task that added them.
- No version suffixes (`-v2`, `V2`) once the previous version is gone.

**Structure.**

- Aim for production files of at most 800 lines and functions of at most 80. These are advisory targets, not build gates.
  Consider splitting oversized files and functions when practical; added lines do not fail the build.
- Add a new concept in one place. Before writing a helper, search for an existing one (`web/src/core/dom.ts` `el`, `button`
  and `openDialog` for DOM, `web/src/core/util/` for JSON guards and number formatting, `automation/step-tree.ts` for
  walking automation steps, `service/JsonMappers` for Jackson, `Tuning` for settings).
- Player-visible text lives in the catalog JSON (`texts.json`), not in code defaults. See the next section for what
  counts as player-visible text and what may stay in code.
- Browser styles go into the stylesheet of their area (`web/src/styles/`, the sheet's in `daggerheart/sheet.css`; see
  `docs/ARCHITECTURE.md`, "Browser client"), and colours into a variable on `:root` in `styles/base.css`, never a literal.

**Game text and UI chrome.**

Game text goes into `dmmap-daggerheart/texts.json` (read with `sharedText`, `sharedPlural` or `sharedJoin`) or into the
catalog entry it belongs to. Players search for it there when they want to change it. Game text is:

- anything that names or explains a Daggerheart rule, stat, resource, roll, card, feature or action: the character
  sheet's tabs, card titles, field labels and their tooltips ("Evasion", "Short rest: refreshes short-rest abilities
  ..."), the Character Mancer's steps, hints and problems, and the labels of controls that start a game action
  ("Spellcast roll", "Help an Ally", "Level up");
- everything posted to chat: roll titles, breakdown labels, report titles and lines;
- outcome messages: why a game action is blocked or failed, and every "Not connected. ..." message, because players
  quote these when they report a problem.

UI chrome may stay in code. It is the text of the app's own generic controls, which would read the same in any game
system: Cancel, Close, Back and Next of dialogs; search boxes and their placeholders; the card/list view switch; the
edit-mode switch; the favorite, post-to-chat, transfer and delete icons and their confirmations; expand and collapse
hints; validation of a number field; and the map, drawing, token, sidebar, settings and login UI. When in doubt, treat a
text as game text.

Each new key goes into the key list `src/main/resources/daggerheart/texts-keys.json`, with its kind and placeholders,
and its text into `texts.json`. The key list is the only one: the host reads it as `TextCatalog.KEYS` and the browser
imports it as `TEXT_KEYS`. `production-data-validity.test.ts` and `ProductionDataValidityTest` check that `texts.json` matches it; after adding a key, rerun `node web/scripts/generate-test-texts.mjs` for the test texts (see "Test data"). Name keys after where the text shows and what it says
(`sheet.header.shortRest`, `sheet.notConnected.roll`), not after the code that reads it.

**Dependency rules are tested.**

- Java: `src/test/java/dmmt/ArchitectureTest.java` (ArchUnit). The package layering is checked strictly: only `dmmt.ui`
  and `dmmt.app` use `dmmt.ui`; `model`, `log`, `fx` and `handout` sit at the bottom; the core packages and `audio`
  do not use `online` or `remote`, and `online` does not use `remote` (the test lists every rule). Only package cycles are
  frozen, at the cycle among `service`, `render` and `lighting` recorded in `src/test/resources/archunit_store`; new
  cycles fail. When a change removes a frozen violation, ArchUnit updates the store: commit it with the change.
  `model`, `service`, `lighting`, `log`, `online.automation` and `online.text` must not use JavaFX at all.
  ArchUnit reads class files, so it misses a compile-time constant read from another package (javac copies the value);
  such an import still counts as a dependency. A stored cycle entry lists sample dependencies with class, member and line number, so a pure move or rename of a line that
  takes part in a frozen cycle (for example a `JsonMappers.MAPPER` field) can fail the cycle rule although no dependency
  changed. Either keep such lines where they are, or refreeze with `-Darchunit.freeze.refreeze=true` and check in the diff
  that only names and line numbers changed, never the set of cycles or packages.
- Browser client: `web/src/architecture.test.ts` compares the import cycles with `web/src/architecture-baseline.json`. The
  test fails on any difference, including an improvement; after an intended change, rewrite the baseline with
  `UPDATE_ARCH_BASELINE=1 npx vitest run src/architecture.test.ts` (in `web`) and commit it. Two rules have no baseline: the
  automation engine (`web/src/automation/`) imports only itself, `core/` and `random-id.ts`, never `daggerheart/` or the app;
  and no production module imports from `web/src/test-support/`, which holds the test fixtures and helpers. Where the engine
  needs the game, the game passes it in: the game registers its text catalog as the engine's `TextSource`
  (`automation/text-source.ts`), and the persisted state's shape and limits live in the engine (`automation/state.ts`).

**Size targets are advisory; task IDs are tested.**

Four tests check the conventions above, each well under two seconds. They run with the normal suites (`mvn test`,
`npm test`) and need no lint tool. Each has an allow-list of the exceptions that existed when it was introduced. The
task-ID allow-lists only shrink: never add an entry, fix the code instead.

- **File and function size:** `src/test/java/dmmt/conventions/CodeSizeTest.java` (production Java in `src/main/java`) and
  `web/src/code-size.test.ts` (production TypeScript in `web/src`, without tests, `test-support/` and `test-setup.ts`)
  emit non-blocking diagnostics when a file has more than 800 lines or a method or function more than 80.
  Line counts never fail these tests, including growth of existing oversized code and newly oversized code.
  - Java is read with a brace scan (`JavaSource`): comments and literals are blanked, then each block directly inside a
    type is classified by the text before it. A method counts from the line of its name to its closing brace. Constructors
    count; initializer blocks, enum constant bodies and lambdas do not; methods of anonymous and local classes count
    towards the enclosing method. Entries are `path#Type.method`, with `~2`, `~3` for later overloads.
  - TypeScript is parsed with the TypeScript compiler API (`web/src/test-support/typescript-source.ts`). Every function
    with a body counts, from its first line (without leading comments) to its last. A nested function also counts towards
    the enclosing one, as in ESLint's `max-lines-per-function`. Entries are `path#outer/inner`; an unnamed function is
    named after the variable or property it is assigned to, or the call it is passed to (`forEach()`).
  - The allow-lists are `src/test/resources/code-size-allowlist.txt` (`entry size` per line) and
    `web/src/code-size-allowlist.json` (`files` and `functions`, entry to size). Recorded sizes provide a diagnostic baseline,
    not a growth cap. Growth and entries back within the target (or gone) are reported without failing the build.
    The lists must remain sorted (Java also checks for duplicates), but do not need updates for added lines.
  - **To address a diagnostic:** consider extracting a helper, a sub-view or a class with one job. Remove obsolete baseline
    entries when convenient; refactoring and baseline cleanup are not prerequisites for a successful build.
- **Task IDs in comments:** `src/test/java/dmmt/conventions/TaskIdCommentTest.java` (`src/main/java` and `src/test/java`)
  and `web/src/task-id-comments.test.ts` (all of `web/src`) fail on a plan task ID in a comment: "Task K8", "task 3.2", a
  bare code such as `G3a`, `TX2c` or `DC4`, or a numbered step in parentheses such as `(3.35.2)`. Real names of that shape
  are exempt (`ID3v2`, `MP3`, `MD5`, `SHA256`, `COM1`, `F1` to `F12`, ...), as are hex colours and comments holding SVG path
  data. Strings, fixtures and data files are not checked, nor are "v1" mentions.
  - The allow-lists are `src/test/resources/task-id-allowlist.txt` and `web/src/task-id-allowlist.json`, one entry
    (`path ID`) per occurrence.
  - **To fix a violation:** rewrite the comment to say what the code does and why, without the ID, then remove the entry.
    If a real name trips the check, add it to `NAMES` in both tests.

## Test data

`dmmap-daggerheart/` is production data: it changes often, with fixes, and no test may need adjusting for that.

- **No test depends on the content of `dmmap-daggerheart/`**, neither its catalogs nor the wording of its `texts.json`.
  Tests check functionality and format, never the real wording.
- **Test catalogs:** `src/test/resources/test-catalogs/` is a catalog folder in the real format (one folder per category,
  one file per entry) holding small, fictional entries named after the mechanism they exercise ("Test Linked Lantern",
  "Test Pool Card"). Both sides read it: `TestCatalogs` (Java: `read`, `entry`, `copy`, `copyAll`, `write`) and
  `web/src/test-support/test-catalogs.ts` (`testCatalog`, `testCatalogText`, `testEntry`, `testCatalogFiles`,
  `testRulesData`). A generic mechanism (item linking, pools, a step type, a resource track, a format) is tested once,
  with one such entry, not once per real entry that uses it. Specific behaviour (summoner circles, say) gets its own
  test-owned entry modelled on the mechanism. Never copy a production entry, and never freeze one into a fixture.
- **To add a test entry:** check first whether an entry in `test-catalogs/` already shows the mechanism (Java and browser
  tests share them). Otherwise add one file to the category folder, in the format of its neighbours (one-space JSON):
  - id `test-...` and name `Test ...`, named after the mechanism; fictional texts.
  - A subclass needs a foundation card of the same path: the entry-editor sweeps (`entry-editor/test-run.test.ts`) build
    a sample character with every test entry and run every button of it.
  - A button or roll label must not repeat the name of its feature or entry (`daggerheart/texts.test.ts`).
  - Run `TestCatalogsTest`, `test-catalogs.test.ts`, `texts.test.ts` and `entry-editor/test-run.test.ts`: they validate
    every test entry and sweep all of them.
  - Tests read it with `TestCatalogs.entry(category, id)` or `testEntry(category, id)` and take expected wording from the
    entry itself, not from a literal. A fixture shared by both sides is written by its test from test entries (the
    `UPDATE_*` variables of the writer tests).
- **Test texts:** `src/test/resources/test-catalogs/texts.json` holds every key of `texts-keys.json` with neutral wording
  derived from the key and its placeholders (`"report.spent {cost}"`). Every test reads it: `web/src/test-setup.ts`
  installs it in the browser tests; on the host `TestTextsExtension` installs it for every test class, and `pom.xml`
  (`testResources`, test classpath only) makes it the classpath `daggerheart/texts.json`, so a catalog folder a test hosts
  without texts gets it too. A test that checks a shown text compares it with `sharedText(key, ...)` of the texts in use,
  never with a literal. After adding a key to `texts-keys.json`, run `node web/scripts/generate-test-texts.mjs` (it keeps
  existing test texts); the two catalog tests fail until then. To give a key its own test wording, edit the test texts
  file directly.
- **The one exception:** `ProductionDataValidityTest` and `web/src/production-data-validity.test.ts` read the production
  folder themselves, and only check that every file parses, every entry passes the catalog and automation validators, the
  files are in the host's write format and `texts.json` holds exactly the known keys and placeholders. They never assert
  content, counts or wording.
- **The guards are strict:** `ProductionDataGuardTest` (every class in `src/test/java`) and `production-data-guard.test.ts`
  (every test file, `test-support/` helper and `test-setup.ts` in `web/src`) fail on any reference to the production data
  outside the two validity tests: a `dmmap-daggerheart` path (the catalog format name `"format": "dmmap-daggerheart"` does
  not count), the code's production paths (`CATALOG_DIRECTORY`, `SHIPPED_TEXTS_FILE`, `installTextsFile()` without a
  file) or the removed helpers `LiveCatalogs`, `catalog-fixtures` and `entry-catalog`. There is no allow-list.

## Recipes

### Add an editor tool

1. Add a constant to `EditorTool` (`dmmt.app.editor`) with its label, description, icon and the `reveal` and `rect`
   flags; extend the classification methods (`isFogTool`, `supportsBrushSize`, ...) if the tool belongs to a family.
2. Write its handler in `dmmt.app`: extend `EditorToolHandler`, which supplies the status text and
   cursor, and override the `ToolHandler` methods the tool needs (`onPress`, `onDrag`, `onRelease`, `onAltScroll`,
   `onScroll`, `drawPreview`). Keep gesture state in the editing class that owns the edited elements and act only
   while that state is set; record finished edits through `EditorHistory`.
3. Register the handler in `DmCanvasController.createToolHandlers`. `EditorToolHandlersTest` fails for a tool without
   a handler.
4. Put the tool's button into a row of a DM controls section (`MapToolSections`, `EffectTextSections`) and register the
   row with `dmControlVisibility`; a new control id also needs an entry in `AppSettings.SIDEBAR_CONTROLS`.
5. Cover the tool's gestures with a test that drives the canvas handlers, like `MapBuildingToolsTest`.


### Add a sheet page

1. Add the page's id to `Page` in `web/src/daggerheart/sheet/context.ts`, and the id with its title key to `PAGES` in
   `sheet/page-tabs.ts` (the tab bar shows `sharedText(key)`). Add the title to `texts.json` and the key list
   `texts-keys.json` (see "Game text and UI chrome").
2. Write `sheet/pages/<page>.ts` with `export function <page>Page(ctx: SheetCtx): HTMLElement`. Read the character
   from `ctx.c` and the host's options from `ctx.opts`; change the character in place and call `ctx.render()` (or
   `ctx.render(false)` for a change that needs no save); check `ctx.canEdit()` before an edit-mode change. Keep view
   state that must survive a rebuild (a search query, an expanded row) in `SheetViewState`.
3. Build with the shared parts: `card`, `vital` and `pips` from `sheet/widgets.ts`, `actionRow` for an automation
   source's row, `share` for the chat and transfer tools, `ctx.rolls` for rolls and `ctx.dialogs` for the core dialogs.
   A page module imports only modules below it (see "Browser client" in `docs/ARCHITECTURE.md`), never `view.ts`.
4. Render it from `pages()` in `sheet/page-tabs.ts`; if the tab shows only for some characters, skip it in `tabs()`
   and fall back to `char` in `pages()`, as the companion and beastform pages do.
5. Test it through `renderSheetView` with a `SheetBus`, like `daggerheart/beastform-page.test.ts`.

### Add a server message type

1. Add a record to the sealed `ServerMessage` interface in `dmmt.online.protocol`: its `type()`, its fields in the order they
   are sent (`@JsonPropertyOrder` when `type` is not first), `@JsonInclude(NON_NULL)` on a field that is left out when
   absent, and a `JsonNode` for an opaque part (a sheet, map state, a stored chat entry). The service sends it with
   `SessionService.messageJson`, or `messageTree` when it extends, stores or hands the message to the desktop host; it never
   builds a message `ObjectNode` by hand.
2. Add a sample to `ServerMessageContractTest.samples()` and rewrite the shared fixture
   `src/test/resources/protocol/server-messages.json` with `mvn test -Dtest=ServerMessageContractTest -Dprotocol.update=true`.
3. Add the variant to `ServerMessage` in `web/src/protocol.ts` (or to `DmServerMessage` in `web/src/dm-chat.ts` for the DM
   chat page) and its type to `PLAYER_TYPES` or `DM_CHAT_TYPES` in `web/src/protocol-contract.test.ts`. That test fails
   while the fixture and the browser's message types differ.
4. `npx tsc --noEmit` now fails in `web/src/app/app.ts`: `MessageHandlers` needs a handler for every message type.
   Add the handler to the module in `web/src/app/handlers/` that serves the feature (`session`, `map`, `chat`, `sheet`),
   or start a new module there and spread it into `App.handlers`. A message the player page does not act on gets
   `ignoreMessage`, with a comment saying why.
5. A handler reaches the page only through its module's host interface (`MapHandlersHost`, ...); add what it needs there
   and on the part of `web/src/app` that owns it.
6. State the handler keeps per connection belongs in `SheetSession` (`web/src/core/session.ts`), not in a module-level
   variable.
7. Test the handler through `routeMessage` with a small host, like `app/token-moves.test.ts`.

Removing a message type is the reverse: delete the record and its sample, rewrite the fixture, and delete the variant, its
contract-test entry and its one handler line.

### Add a step type

An automation step type lives in the shared JSON Schema, the browser engine (`web/src/automation`), the entry editor and
the Java host. Steps 2 to 5 are enforced: `STEP_HANDLERS` and `STEP_VALIDATORS` are mapped types over `Step['type']`, so a step
without a handler or validator does not compile, and `web/src/automation/step-types.test.ts` fails for a schema step type
without a handler, a validator, a descriptor with a name, help and summary sentence, or a plain-words summary. On the host,
`StepChecksTest` fails for a schema step type without a check in `StepChecks`, and for a check of a type the schema lacks.

1. Declare the step in `src/main/resources/daggerheart/automation-v2.schema.json` (`$defs/step`: the `type` enum and its
   fields) and in the `Step` union of `web/src/automation/schema.ts`. If its placement belongs to a group (passive-only,
   allowed in claim rules, before- or after-roll dice), add it to `automation/step-sets.ts`.
2. Write the runtime handler in the family file of `web/src/automation/runtime/steps/` (resources, dice, requests, choices,
   control, effects, entities, character, report or pipeline) and register it in `STEP_HANDLERS` (`runtime/steps/index.ts`). A
   declaration that only a pipeline reads uses `emitDeclaration` (and an entry in its `DECLARATIONS` table); one that no run
   supports uses `unsupportedStep`. Mirror a placement rule in `contextProblem` (`runtime/execution.ts`).
3. Write the validator in the same family file of `web/src/automation/validate/steps/` and register it in `STEP_VALIDATORS`
   (`validate/steps/index.ts`); a step whose schema shape and placement are all there is to check uses `NO_CHECKS`. Placement
   rules go in `Validator.allowed` (with their messages in `validate/contexts.ts`), required player texts in
   `requiredStepTexts` (`validate/texts.ts`), and a source-level declaration's checks in `validate/declarations.ts`.
4. Port the checks to the host's validator (`dmmt.online.automation`, laid out like `validate/`) with identical codes and
   messages: the step check goes in the family class (`ResourceSteps`, `DiceSteps`, ..., `PipelineSteps`) and its entry in that
   class's `checks()`, which `StepChecks` collects (`StepChecks.NO_CHECKS` for a step without checks); placement rules go in
   `Contexts.allowed`, required texts in `RequiredTexts` and source-level declaration checks in `SourceDeclarations`. Add
   shared cases to `src/test/resources/daggerheart/automation-v2/validation-conformance.json`;
   `validation-coverage.test.ts` fails for a validator message no shared case reaches. A step that emits an operation the host
   applies also needs its operation in `AutomationBatch`.
5. Describe the step for the entry editor in `STEPS` (`web/src/entry-editor/descriptors.ts`): name, group, help, example,
   fields, defaults, summary sentence and placement. Steps with nested step lists also need their children in `stepLines`
   (`entry-editor/summary.ts`). `entry-editor/coverage.test.ts` checks every schema field against the descriptors.
6. Document the step in `docs/AUTOMATION_V2_SCHEMA.md`.

---
