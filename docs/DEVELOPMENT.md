# Development and build

New to the code? Read the [developer overview](OVERVIEW.md) first; its glossary explains the project's terms.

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
`-Dskip.web` to skip the browser build when `web/dist` is already current. On Windows x64 the first build downloads the
native dice physics (Wasmtime, about 27 MB, checksum-pinned in `pom.xml`, profile `wasmtime-windows-x64`) and caches it
in the Maven repository; later builds work offline. The desktop condition icons come from
`web/public/condition-icons`, the browser client's copy.

`npm run build` first runs `web/scripts/generate-shapes.mjs`, which compiles the automation schema
(`automation-v2.schema.json`) into ready-made Ajv checks in `web/generated/` (git-ignored). The page loads these instead of
compiling the schema itself, which took most of a second per character sheet in the DM app's WebView.
`web/vite.config.ts` runs the same generator, so `npm test` and the dev server work on a fresh checkout. Both skip it while
the schema, Ajv and the script are unchanged. `shapes.test.ts` checks that the generated checks match Ajv compiling the
schema at runtime.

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
  `web/src`, `web/public`, the web config files, `package-lock.json`, the automation schema and shared text-key list differs
  from the last successful build (stored in `web/node_modules/.cache/dmmt-web-build.sha256`). Unchanged sources cost well
  under a second instead of about 30 s. Delete `web/dist` to force a rebuild; `-Dskip.web` skips the step entirely.
  Before that, it runs `npm install` when `package.json` or `package-lock.json` changed since the last install (stored in
  `web/node_modules/.cache/dmmt-web-deps.sha256`), so a branch that adds a library builds without a manual install.
- **Test JVMs:** `mvn test` spreads test classes over 4 JVMs (`test.forks` in `pom.xml`; `-Dtest.forks=1` for one).
  Each JVM runs one test at a time, so tests must not share files, ports or system properties across JVMs: use
  `@TempDir`, port 0 and the settings isolation described above. The longest class (`OnlineSessionServerTest`) bounds
  the wall time. The operating system clipboard is shared by all JVMs: a test class that reads or writes it, directly
  or through copy and paste, takes `@ExtendWith(SystemClipboardLock.class)`. A test that creates the application
  must put a `Tuning` value such as `online.port` in its settings file, because the application reloads `Tuning` from it.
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

## Logging

Code logs through `dmmt.log.Log` (`Log.of(MyClass.class)`, `{}` placeholders, a trailing exception is logged with its
stack). `LogSetup` writes the console and `logs/dmmt-N.log` beside the settings file. The default level is INFO;
`-Ddmmt.log.level=DEBUG` shows the detail lines, `-Ddmmt.log.level=TRACE` adds the editor's step-by-step lines, and
`-Ddmmt.log.dir=...` moves the folder. Online services inherit a `LOG` named after their own class.

What goes at which level:

- **INFO**: what happened, and who did it, by name (player and character names, never ids). App and online session
  start and stop, map switches, saves, logins, connections and disconnects with their length, players moving between
  maps, DM actions (scene, session, effects, Reaction Roll, Group Action), player rolls, applied automation, the
  game-action API requests, the buttons players press in the browser, and every change to a character sheet that a
  player cares about (`SheetChangeLog`: marked HP and Stress, Hope, armor slots, gold, resources, uses, items,
  equipment, cards, effects). Requests that were refused (4xx) are INFO as well.
- **TRACE**: every undoable editor step (`EditorHistory`, one line per step, camera pans included) and each settings
  step (the settings window logs one INFO summary when it closes).
- **DEBUG**: detail of something already logged at INFO, and high-frequency events:
  tool hints, busy messages, sheet saves.
- **WARN**: something was refused or skipped that points at a bug, misuse or bad data: failed logins and lockouts, refused
  socket messages, invalid catalog entries, server failures (5xx), warnings sent by a browser.
- **ERROR**: a failure that lost work or data: a save that failed, an uncaught exception, an error sent by a browser.

Never log a password, a session cookie, a DM sheet or DM chat token, or chat text. Pass any value a client sent through
`Log.clean` so it stays on one short line.

Browser pages forward their `console.warn`/`console.error` output and uncaught errors to the host log
(`web/src/client-log.ts` → `POST /api/client-log`). The host accepts it from logged-in players and from the DM's sheet and
chat pages, at most `PlayerSessions.CLIENT_LOG_LINES_PER_MINUTE` lines per page and minute. The same file reports the
buttons, links, tabs, check boxes and choice lists a player uses (`POST /api/client-actions`, batched, at most
`PlayerSessions.CLIENT_ACTIONS_PER_MINUTE` a minute), named by their label with the dialog or row they sit in; it never
reports what was typed. The person behind a socket message or API request is `ActingPerson`, so lines about the change
it makes (a sheet write) name who made it; the DM's desktop acts as "DM".

### Host timings

While Online Play runs, `dmmt.log.Timings` measures the work that can make the game feel slow: the JavaFX thread's map
publishing (`fx publish`), its sheet reads and its wait for the shared lock, the delay of work posted to the JavaFX thread
(`fx queue delay`, sampled every 100 ms), each socket message by type, each `/api/` request by route, the round trip of
map commands the desktop answers, the phases of an automation batch (`batch: ...`), store commits, chat history rewrites and file moves retried because another process
held the file. A single sample of 100 ms or more is logged at once (`Slow: ...`); about once a minute an INFO block sums
up each operation (count, average, maximum, total).

Every browser page does the same for its own work (`web/src/client-timings.ts`): main-thread stalls (a 100 ms probe that
measures how late it runs, skipped while the page is hidden), each server message by type, map state batches and the phases
of a sheet commit (saving pending edits, the host batch, showing the result). About once a minute the page sends what it
measured (`POST /api/client-timings`), and the host logs it as one INFO block, `Browser timings of <who> (<page>)`.

To measure a busy table without players, `tools/loadtest/run-bots.ps1` drives simulated players against a running host:
`setup <campaign id>` copies a campaign into a throwaway "Load test - ..." campaign in which every player's password is
their name; after the DM hosts it, `run --url http://localhost:PORT --minutes 3` logs in
every player but the last, moves their tokens, pings, draws, chats, rolls (all at once every 30 seconds; most are
their character's duality rolls, whose Hope and critical results they claim as the card's button does), marks and clears
HP, Stress and Hope with the sheet's compact patches and saves sheets, prints the round trips it saw, and puts back the
notes, tracks, drawings and token positions it changed. `pad-history <messages>`, run while the campaign is not hosted,
adds older chat lines until its history has that many, to measure roll-card updates (which rewrite the history file) at
the size of a long campaign. With physical
dice on, each bot answers its own throws with random faces about 2.5 seconds later; the DM app simulates and shows the
bots' dice itself (they can land on other faces than the bot's card shows, since the bots do not simulate).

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

### Add a setting

A setting is either a `Tuning` setting (behaviour and look a DM may change: a key, default, range and comment, edited in
the settings window) or an `AppPreferences` value (something the app itself remembers: a last choice, a panel state, a value a
DM control changes). `ping.durationMs` is a `Tuning` setting; `autosave.minutes` is a preference.

1. **Tuning:** add a constant to `dmmt.model.Tuning` with the factory of its kind (`integer`, `decimal`, `bool`, `color`,
   `choice`, `text`, `numbers`): section title, key, default, range, the `restart` flag and the comment, as in
   `PING_DURATION_MS = integer(PING, "ping.durationMs", 1200, 100, 60000, false, "How long a ping animation lasts in
   milliseconds.")`. The factory appends the range to the comment, and `restart` appends "Restart required.". Code reads
   the value where it uses it (`Tuning.PING_DURATION_MS.get()` in `DmCanvasController`), so a file edit applies on the next
   use; `AppSettings` loads every value through `Tuning.apply`.
2. **Preference:** add a `Pref` to `dmmt.app.AppPreferences` (`integer`, `decimal`, `flag`, `text`) and an `Entry` with the
   same key, default and comment to its section in `AppSettings.sections()`, as `autosave.minutes` has. Read and write it
   through `AppPreferences.get` and `set`. Add the key to the expected set of `AppPreferencesTest.keysMatchTheSettingsFile`.
3. **Settings window:** `AppSettings.editableSettings()` lists every `Tuning` setting, and `SettingsWindow` builds its editor
   from the kind, range and options. `AppSettings.placement` decides the collapsible group inside the category and
   `AppSettings.label` the short name; `AppSettingsTest.everyGroupHasAtLeastTwoSettings` fails for a group of one. Add the
   key's search words to `src/main/resources/dmmt/settings-keywords.properties`;
   `AppSettingsTest.everySettingHasSearchKeywordsFromTheDocumentation` fails for an editable setting without any.
4. **Settings file:** `AppSettings.renderDefaults()` writes every entry with its comment, so a running app adds the new key
   to an existing `dmmt-settings.ini` on its next start. `DefaultSettingsFileTest` checks that the defaults round-trip;
   refresh the repository's `dmmt-settings.default.ini` with
   `mvn test -Dtest=DefaultSettingsFileTest -Dupdate.default.settings=true`.
5. **Documentation:** add a `` ### `key` `` entry to `docs/SETTINGS.md` under the section of its category, with the
   **Default**, **Range** and **Applies** line, a description and a *Keywords* line, as `ping.durationMs` has.
   `SettingsDocumentationTest.everySettingIsDocumented` fails for a key of the defaults the document does not name.
6. **DM Link:** a connected client uses the host's settings. `AppSettings.sharedValues()` sends every key with a default to the
   client except `CLIENT_LOCAL_KEYS`, and `AppSettings.validateSharedEdit` checks a client's edit against the kind and range
   from `editableSettings()`. A value that belongs to one computer (a last folder, a toggle state) goes into
   `CLIENT_LOCAL_KEYS`.

### Add a DM control reachable through the local API

Every control in the DM controls panel can be hidden in Settings and called through the local API (`docs/API.md`). Both come
from one registration. `player.freeze` (the Freeze toggle of the Player view tab) shows every step.

1. Build the control in the section builder of its tab: `MapToolSections`, `EffectTextSections` or `PlayerViewSections`, which
   `ControlsPanel` creates. `PlayerViewSections.playerRow` builds `player.freezeToggle` with `Icons.toggle`. The API can drive a
   button or toggle, a `Slider`, a `ColorPicker`, a `ComboBox` and an integer or decimal `Spinner` (`DmControlApi.collect`); a
   registered node must contain exactly one of them, otherwise `DmControlApi` reports an ambiguous control.
2. Add the id to `AppSettings.SIDEBAR_CONTROLS`: an `addControls(controls, "<section>", "<name>|<label>")` entry such as
   `"freeze|Freeze player view"` in the `player` section. The label is the checkbox text in Settings > DM controls tabs; the
   id `<section>.<name>` is what `ui.controls.hidden` (`AppSettings.HIDDEN_CONTROLS_KEY`) stores.
3. Register the node with `app.dmControlVisibility` (`ControlVisibility`): `registerRow(section, row, ids...)` names one id per
   child of the row (`null` for a decoration, `""` for a nested registered row), as in
   `registerRow("player", playerRow, "window", "freeze", "scaleTest", "handout")`; `register(id, nodes...)` registers single
   nodes. `ControlVisibility.register` rejects an id that `SIDEBAR_CONTROLS` lacks.
4. Nothing else is needed for the API: `DungeonMasterMapToolApplication` builds `DmControlApi` from
   `ControlVisibility.registeredNodes()`, so `LocalApiRoutes` lists the control in `GET /api/controls` and runs it at
   `/api/controls/player/freeze`, hidden or not, and the control's context menu offers **Copy API URL**. A control outside the
   DM controls panel (a header or status bar button) is added with `DmControlApi.add(id, node)` instead.
5. Give it an API name in `src/main/resources/dmmt/api/control-names.properties` (`player.freeze=Freeze`) and a description
   in `control-tooltips.properties`, which is also the hover text in the app. `ControlNamesTest` fails for a
   `SIDEBAR_CONTROLS` id without a name, `ControlTooltipsTest` for a name without a description.
6. The Stream Deck key image (`GET /api/controls/<path>/image`) is drawn by `ControlKeyImages`: the control's own icon, else
   its tab's icon. A value control without an icon of its own (a slider, spinner or colour picker) gets a case in
   `ControlKeyImages.selectIcon`; `ControlKeyImagesTest` covers the choice.
7. Test: `ControlsPanelVisibilityTest` builds the real panel and fails unless every `SIDEBAR_CONTROLS` id of its tabs is
   registered; `ControlVisibilityTest` covers hiding and the Settings checkboxes; drive the control's behaviour through the
   API like `LocalControlApiTest`.
8. Add the control's suffix to its section row of the table under `ui.controls.hidden` in `docs/SETTINGS.md`, and describe it
   in `docs/API.md` when it takes parameters or behaves differently from a plain button, toggle or value control.

### Add a DM chat slash command

The DM chat page (`web/src/dm-chat.ts`, `docs/DM_CHAT.md`) parses slash commands into `dm*` commands that the host runs and
answers with one `dmResult`. `/group` shows every step.

1. Parse the command in `dmCommand` (`web/src/dm-chat.ts`): match it with `command('/name')` (the name followed by a space
   or the end of the text, so `/groupie` stays a chat message) and return a command object such as
   `{ type: 'dmGroup', trait, difficulty }`, or `{ error }` for text the page can reject itself (`groupCommand`). The page
   adds a `reqId`, sends it, and `DmChatPage.result` clears the input on an ok `dmResult` or shows the error. List the
   command in the composer's `placeholder`.
2. Accept the type on the host: add it to the `case "dmChat", "dmEmote", ...` arm of `ChatService.onDmChatMessage` (the DM
   chat socket's messages reach it from `GameSocket.onMessage`); any other type is answered with "The DM chat page cannot
   send this message.". That arm sends the `ServerMessage.DmResult` with the command's error, so the new command needs no
   message type of its own.
3. Run it in `ChatService.dmChatCommand`: check each field's JSON type, then call the feature's service, which returns an error
   text or `null` (`dmGroup` calls `GroupActionService.start(trait, difficulty)` or `end(id)`). An exception from a field
   check becomes the error too.
4. Texts that tell the DM why the command failed or what it posted are game text: add their keys to
   `src/main/resources/daggerheart/texts-keys.json` and texts to `texts.json`, and read them with `TextCatalog.sharedText`
   (`dmChat.command.groupUsage`, `.groupNone`, `groupAction.error.trait`, `.difficulty`, `.running`, and the prompt `chat.groupActionPrompt`); the page's own `{ error }` texts read the same keys with `sharedText`. Then run
   `node web/scripts/generate-test-texts.mjs` (see "Test texts").
5. Test the parsing in `web/src/dm-chat.test.ts` ("parses every DM command"), and the host in `DmChatServerTest`
   (`commandsRunTheDmMethodsWithTheirChecks`; add the command to the forged list of
   `thePageCannotActAsAPlayerAndPlayersCannotReachDmCommands` so a player socket is shown to be refused). Test the service
   itself like `OnlineServerGroupActionTest`.
6. Add a row to the command table under "Page to server: commands" in `docs/DM_CHAT.md` (fields, what it runs, its errors)
   and the command to the composer list under "The page".

### Add a trigger event

A trigger event is a `{type: "event", event}` rule trigger that the game produces at a fixed point. The engine has no
generic dispatcher: each event has its own producer, which picks the rules of that event and runs them. `scene.ended`
shows every step; it is produced on the host.

1. Declare the event in `TRIGGER_EVENTS` (`web/src/automation/schema.ts`) and in the enum of
   `$defs/trigger` (the `type: "event"` branch) of `src/main/resources/daggerheart/automation-v2.schema.json`.
   `entry-editor/coverage.test.ts` fails while the schema enum and the editor's `EVENTS` differ.
2. Give it its event data, the `event` scope a rule reads, in `eventScope` of both validators:
   `web/src/automation/validate/scope.ts` and `dmmt.online.automation.Scope.eventScope`. An event without data returns
   `undefined` (`null` on the host); `eventValue` (`runtime/events.ts`) then rejects any data a producer passes.
3. Add placement rules: which activation it allows (`Activation only applies to damage.before and rest choices` in
   `validate/validator.ts` and `AutomationValidator.eventTriggerChecks`), and which categories or steps it admits, with their
   messages in `validate/contexts.ts` and `Contexts`. Add shared cases to
   `src/test/resources/daggerheart/automation-v2/validation-conformance.json`.
4. Write the producer where the state change happens, after it and never before a visible roll. On the host,
   `SceneService.runPeriodRules` runs `scene.ended` for every saved character through `PassiveStatFold.runHostEvent(sheet,
   event)`, which runs `change` steps of a core track or shared pool and `report` steps only. In the browser, a producer
   filters the source's rules by event, as `rest-rules.ts` does for `REST_EVENTS` and `damage-mitigation.ts` for
   `damage.before`, and evaluates them through the runtime API of `web/src/automation/runtime/index.ts` (`ruleCondition`,
   `runRule`, ...).
5. Describe it for the entry editor in `EVENTS` (`web/src/entry-editor/descriptors.ts`): name, `when` phrase, help and, where
   one exists, an example entry. `EVENTS` is typed over `TriggerEvent`, so a missing descriptor does not compile. Each field of
   its event data needs words in `EVENT_FIELD_WORDS` (`entry-editor/expression-words.ts`);
   `entry-editor/expressions.test.ts` fails for a field without them.
6. If an effect may end on the event, it is also an end event: add it to `END_EVENTS` (`schema.ts`), the enum of
   `$defs/effectEnds`, `END_EVENT_LIST` (`descriptors.ts`) and `BatchEffectOps.EFFECT_EVENTS` on the host, and call
   `endEffects` (`web/src/daggerheart/automation/lifecycle.ts`) or `EffectLifecycle.end` from the producer (see "Effect
   lifecycle" in `docs/AUTOMATION_V2_SCHEMA.md`).
7. Document the event in the trigger table of `docs/AUTOMATION_V2_SCHEMA.md` ("Rules, source scope and templates"), with its
   data and producer.

### Add an effect field

An effect's `kind` is only `buff` or `debuff`; new behaviour of effects comes from a new field of the effect definition
(`Effect` in `web/src/automation/schema.ts`). `tags` (read by `hasEffectTag`) shows every step; `lockedHp` shows a field the
runtime evaluates.

1. Declare the field in `Effect` (`schema.ts`) and in `$defs/effect` of `automation-v2.schema.json`. The stored instance type
   `ActiveEffect` (`web/src/daggerheart/engine.ts`) extends the definition, so it carries the field unless the stored shape
   differs (as `lockedHp`, stored as the evaluated number, does).
2. Check it in the effect validator of both sides with identical codes and messages: `checkEffect`
   (`web/src/automation/validate/steps/effects.ts`) and `EffectSteps.effect` (`dmmt.online.automation`). A field holding an
   expression is checked with `v.value(...)`; the host cannot evaluate one in a `linked` or `partyGrant` copy, which both
   validators reject. Add shared cases to `validation-conformance.json`.
3. Apply it in `applyDefinition` (`web/src/automation/runtime/steps/effects.ts`): the definition is copied into the
   `applyEffect` operation, so a plain field needs nothing; an expression is evaluated there (as `lockedHp` is), and a field
   that changes which effects are replaced goes into the held-effect entry (as `group` and `tags` do). The damage and rest
   code that applies effects outside a run (`damage-mitigation.ts`, `rest-rules.ts`) evaluates `lockedHp` itself; check
   whether your field needs the same.
4. Accept it on the host: `BatchEffectOps.validateEffect` lists the allowed fields of a committed effect, and a batch with any
   other field is rejected ("Unsupported field ... in automation batch."). Add the field there with its bounds (`tags`: 1 to
   16 distinct IDs). `BatchEffectOps.applyEffect` stores the definition on the holder's sheet as it is.
5. Read it where it acts: in a run's queries (`hasEffectTag` in `runtime/execution.ts`), on the sheet (the effects page
   `daggerheart/sheet/pages/effects.ts` disables Remove for a `lockedHp` effect), and on the host if it acts there. A field
   that ends an effect belongs in its `ends` or `while` and the lifecycle (`endEffects` and `settleEffects` in
   `daggerheart/automation/lifecycle.ts`, `EffectLifecycle` on the host); a host-applied watch rule
   (`isHostWatch`) admits only literals.
6. Describe it in `SHAPES.effect` (`web/src/entry-editor/descriptors.ts`), wrapped in `advanced(...)` when most authors do not
   need it; `entry-editor/coverage.test.ts` fails for a schema field without a descriptor.
7. Document it under "Effects" in `docs/AUTOMATION_V2_SCHEMA.md`.

### Change a protocol incompatibly

The app speaks two separate protocols, each with its own version (see "Contracts to preserve" in `docs/ARCHITECTURE.md`).
Raise only the version of the protocol that changed, and only for a change an existing peer cannot handle; an additive
change (a new optional field, a new message an older peer ignores, a new operation an older host rejects with an error)
leaves both unchanged.

1. **DM Link** (desktop to desktop): `RemoteCompatibility.VERSION` (`src/main/java/dmmt/remote/RemoteCompatibility.java`).
   Raise it when remote messages, commands, workspace snapshots, the settings contract or asset-transfer semantics change
   incompatibly. Both computers exchange it in the TLS hello (`RemoteTlsChannel`), and a mismatch is rejected before host
   approval with an error naming both versions (`RemoteTlsChannel.CompatibilityException`). `RemoteWire.PROTOCOL_VERSION` is
   the version of the framing itself.
2. **Online Play** (host to browser): `OnlineProtocol.VERSION` (`src/main/java/dmmt/online/OnlineProtocol.java`). Raise it
   when the HTTP or WebSocket messages change incompatibly. The host sends it as `protocol` in `hello`, `dmChatHello` and
   `GET /api/session`. The browser client is served by the host it talks to and does not compare the number.
3. Change the messages on both sides and their contract tests: for Online Play `ServerMessageContractTest` and
   `web/src/protocol-contract.test.ts` (see "Add a server message type").
4. Run the version tests: `RemoteTlsTest.mismatchedBuildsAreRejectedOnBothSidesBeforePairing`,
   `RemoteSessionTransportTest.approvalOnlyRejectsDifferentCompatibilityVersionBeforeApprovalOrStateTransfer` and
   `RemoteCompatibilityTest` for DM Link; the `hello` assertions of `OnlineServerMapTest`, `OnlineServerChatTest` and
   `DmChatServerTest` for Online Play.
5. Update the docs of the changed messages (`docs/DM_LINK.md`, `docs/ONLINE_PLAY.md`, `docs/DM_CHAT.md`), and search `docs/`
   for the old DM Link version number, which some feature notes name. Change `docs/ARCHITECTURE.md` only when the rule
   itself changes.

## Contributing and releases

**Before pushing**, run both suites: `mvn test` (Java; it also builds and type-checks the browser client) and
`npm --prefix web test` (the browser tests). While working, run the affected tests alone (`mvn test -Dtest=<Class>`,
`npx vitest run <file>` in `web`); the full suites are the bar for a push.

**CI** (`.github/workflows/build.yml`) runs on every push and pull request to `master`, on tags `v*` and on demand. The
`build` job, on Windows, runs `npm --prefix web ci` and `npm --prefix web test`, then `mvn verify` (a failing test is
rerun up to twice, `-Dsurefire.rerunFailingTestsCount=2`, and a pass on rerun is logged as a flake), builds the Windows app
image with `jpackage` (including `dmmap-daggerheart` as `dmmap-daggerheart-shipped` and the compatibility launcher),
checks it with `packaging/verify-package.ps1` and uploads `DungeonMasterMapTool-windows.zip`; when a step fails it uploads
the surefire reports. On a `v*` tag the `jars` job also builds the Linux and macOS jars (`mvn package -DskipTests`; the
shaded jar bundles the JavaFX natives of the OS it is built on), and the `release` job creates a GitHub release with
all artifacts and generated release notes. A release is therefore made by pushing a `v*` tag.

**Local package:** `packaging\build-exe.bat` builds `dist\DungeonMasterMapTool` with tests (`skiptests` skips them,
`console` attaches a console window); `packaging\build-exe-console.bat` runs it with both. It copies the catalog JSON
files without `.entry-backups` (`packaging/catalog-copy-exclude.txt`) and ends with `verify-package.ps1`, which checks the
package against the sources (see "Build and run").

**Documentation:** update the canonical doc in the same change when public behaviour, settings, APIs, saved-data formats
or protocols change: `docs/SETTINGS.md` for settings, `docs/API.md` for the local API, `docs/AUTOMATION_V2_SCHEMA.md` for
automation, the user guide for user-visible features. `docs/` holds durable reference only; plans, progress logs, audits
and mockups do not belong there.

---
