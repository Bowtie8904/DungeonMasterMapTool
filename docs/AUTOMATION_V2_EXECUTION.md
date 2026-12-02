# Automation v2: execution plan

This file turns the backlog in [AUTOMATION_V2.md](AUTOMATION_V2.md) into subtasks, each sized for one
agent session. It also tracks their execution status. The design contract stays in AUTOMATION_V2.md,
the schema in [AUTOMATION_V2_SCHEMA.md](AUTOMATION_V2_SCHEMA.md), and the field work list in
[AUTOMATION_V2_INVENTORY.md](AUTOMATION_V2_INVENTORY.md). When this file and the contract disagree, the
contract wins: fix this file, or raise a contract change (see "Contract changes").

Unlike AUTOMATION_V2.md, this file is meant to change while work runs. Status columns are updated by
the orchestrator when a subtask merges. Sessions do not edit status columns.

## Roles

- **Orchestrator** (one long-running session, Opus): schedules subtasks, writes each session's brief
  from this file, verifies results, merges, regenerates the inventory, updates status, and owns
  contract edits. It does not implement subtasks except wave 0 and integration fixes.
- **Subtask session** (one per subtask, own git worktree and branch): implements exactly one row
  below and stops. It never edits AUTOMATION_V2.md, this file, or another subtask's rows.
- **Reviewer** (subagent the orchestrator spawns per finished subtask): reads the diff and the
  subtask row cold, without the session's own summary, and reports parity gaps, feature-name
  branches, lossy conversions and missing tests.

## Subtask session brief (template)

The orchestrator fills this template for each session:

```
You are implementing subtask <ID> of the automation v2 migration in E:\DungeonMasterMapTool\DungeonMasterMapTool.
Read first: docs/AUTOMATION_V2.md (contract; especially "Scope and design principles",
"Migration acceptance criteria", "Field ownership and completion rules"), the parent task's row in its
backlog table (<parent>), the relevant AUTOMATION_V2_SCHEMA.md sections (<sections>), and the subtask
row in docs/AUTOMATION_V2_EXECUTION.md (<ID>).
Scope: <inventory rows / behaviors>. Owned files: <files>. You may read anything.
You may make small edits outside the owned files only when the change is required for the scope;
list each one in your final report.
Not in scope: <non-goals, including other subtasks' rows>.
Done when: <exit criteria> and every verify command below passes.
Verify: <commands>.
Rules: no feature-name branches in shared code; no lossy conversions; never remove a v1 path before task M (v1 sources still run on the v1 engine: homebrew catalogs, stored copies, effects active in live games);  once P1 has merged, any change to
`validate.ts`, `expression.ts` or the JSON Schema must update the Java validator and the shared conformance
fixtures in the same change; no row reassignment without a
named blocker (report it instead, do not reassign); do not lower automationEntries; do not commit
build output under src/main/resources/web/assets; do not edit docs/AUTOMATION_V2.md or
docs/AUTOMATION_V2_EXECUTION.md. If the agreed primitives or handlers cannot express a behavior, stop
and report a proposed reusable extension instead of adding a special case.
Finish by committing on your branch and reporting: rows converted, new coverage floor, files touched
outside your owned set, open problems, and anything you could not verify.
```

## Verification commands

Run from the worktree root unless noted. A worktree created for a subagent may start from `master`: create the subtask branch from `rewrite-hardcoded-automation` explicitly. In a new worktree, run `cd web; npm ci` first. Never junction or
symlink `web/node_modules` to another checkout: removing a worktree on Windows can delete the linked
folder's contents, which emptied the main checkout's `node_modules` once.

| Purpose | Command |
|---|---|
| Focused browser tests | `cd web; npx vitest run <paths>` |
| All browser tests | `cd web; npm test` |
| Type check and build | `cd web; npm run build` |
| Regenerate inventory doc | `cd web; npm run automation:inventory` (then `git diff --exit-code docs/AUTOMATION_V2_INVENTORY.md` must be clean after committing) |
| Coverage floor | `cd web; npx vitest run src/automation-v2/coverage.test.ts src/automation-v2/inventory.test.ts` |
| Focused Java tests | `mvn -q -Dtest=<TestClass>[,<TestClass>] test` |
| All Java tests | `mvn -q test` (about 5 minutes since the stop-deadlock fix; run it in one piece). Known flaky on Windows: `OnlineMapSwitchTest` and any `OnlineSessionServerTest` case ("Failed to close extension context", a locked temp `history.jsonl`) `TokenBrowserTest` (JavaFX `NullPointerException` on `data`) `ChatPanelTest` preview cases (under heavy machine load `comboStrikePreviewFitsItsFullDescriptionWithoutScrolling` fails even alone; rerun when the machine is idle) such as `breakdownSourcePreviewOpensOnKeyboardFocusAndEscapeClosesIt` and `comboStrikePreviewFitsItsFullDescriptionWithoutScrolling` (JavaFX focus/hover) `LocalApiRoutingTest.copyAddressSettingChangesControlAndMapUrlsLiveWithoutRebinding` ("DM API action failed") `ImportedRoomLabelsTest` ("headless import must complete", a timeout under load) and `RemoteAssetTransferTest.stopWaitsForAnInterruptedBulkWorkerToReleaseItsSocketAndUnpublishedStagingFile` (`SocketTimeoutException`) and `IndoorLightingRenderTest` (a JavaFX render assertion under load), `OnlineSessionServerTest` inbox waits ("No roll message", e.g. `wolfHopeStress…`) under full-suite load. If one of these is the only failure, rerun that class alone and report it. |
| Before running the Java app | `cd web; npm run build`, then `mvn process-resources` from the root |

Every subtask runs its focused tests, the coverage/inventory tests, `npm run build`, and, if it touches
Java, the focused Java tests. The orchestrator runs `npm test` and `mvn -q test` after each merge.

## Merge protocol

Almost every subtask edits `convert-v1.ts`, `inventory.ts`, `coverage-baseline.json` and the generated
inventory doc, so merges are serial even when development runs in parallel.

1. The session commits on its own branch, without built assets.
2. The orchestrator checks the diff against the subtask row and runs a cold review subagent.
3. The orchestrator rebases the branch onto `rewrite-hardcoded-automation`. It resolves conflicts in
   `inventory.ts` and the baseline by taking the union of conversions and the higher `converted`
   count. It then reruns `npm run automation:inventory` and the coverage tests. When a merge converts
   entries used by the shared period-reset fixture, `rest-resets.test.ts` "is the fixture of the sheets
   built here" fails: regenerate it with `PERIOD_FIXTURE_OUT=1 npx vitest run src/daggerheart/rest-resets.test.ts`,
   check that the diff is only the newly converted entries, and run
   `OnlineSessionServerTest#sceneEndAndNewSessionMatchTheSharedPeriodResetFixture`.
4. The orchestrator runs the full suites. On failure it sends the problem back to the session (or a
   fresh one) rather than patching around it.
5. The orchestrator merges, runs `npm run build`, commits the rebuilt assets in a separate commit, and
   updates the status column here and the parent's label in AUTOMATION_V2.md when the parent's exit
   criteria hold.

The converted floor must never drop across a merge.

## Scheduling

- A subtask is **ready** when every subtask in its Depends column is merged.
- Keep at most 6 subtask sessions in flight (user decision 2026-12-02, after the OnlineSessionServerTest speed-up; it was 4). Prefer the critical path:
  O1 → O2 → P3 → P4 → F1 → R1/R2 → R3, and G2a → G2b → G3a → K/L → L2 → M.
- Run two ready subtasks in parallel only if their owned files are disjoint, except for the shared
  converter/inventory files covered by the merge protocol.
- Waves below are indicative. The Depends column is authoritative.
- From R onward, every conversion subtask also rewrites the maintained-catalog sources it converts as
  v2 `rules` blocks and ports their host reads (contract, task R).

### Model choice

- **Opus**: defines a contract or handler interface that later subtasks build on; needs Java/TypeScript
  conformance; cuts over live paths; or carries high parity risk across host and browser.
- **Sonnet**: converts rows onto an interface that already exists and has a pilot to copy, or does
  bounded browser-only or host-only work.
- **Haiku**: not used for implementation. Parity errors cost more than the savings.

## Wave 0: contract fixes (orchestrator, before wave 1)

| ID | Work | Model | Status |
|---|---|---|---|
| X1 | In AUTOMATION_V2.md, reconcile acceptance criterion 7 with D2 and R. Fields that convert before P exists (D2 and earlier) have their host reads ported by R; criterion 7 applies to subtasks that start after P merges. D2-owned fields read on the host today: `chatDamage`, `maximizeDie`, `sendRoll`, `magicOnly` (`OnlineSessionServer`), `resourceRoll` (`OnlineSessionServer`, `ArcanaSageRules`). | Opus | merged |
| X2 | Complete the Java host file list under "Current implementation references". Add `ArcanaSageRules`, `ArmorFeatureRules`, `ChatActionReports`, `DeathMoves`, `DmCustomEffects`, `DmEffectProtection`, `DruidEffects`, `HelpAllyRules`, `InvisibilityEffects`, `OnlineTokenConditions`, `PairedEquipment`, `SpecialCardActions`, `SplendorActions` and `WitchEffects`, and confirm each one reads automation fields. | Opus | merged |
| X3 | Make split ownership machine-checkable. Add `G2`, `G3` and `L2` to `Owner` in `inventory.ts`, reassign rows per the G2/G3 and L/L2 lists in the backlog table, update the contract's note that "the inventory keeps the family letter", regenerate the inventory doc, and keep all tests green. | Sonnet | merged |

## Subtasks

Columns: **Depends** lists subtasks or finished parent tasks; **Owned files** lists the main files a
session may change freely (tests next to them are implied); **Status** is `open`, `running`, `review`
or `merged`.

### D2 (finish): sheet and dialog parity

Parent row: D2. Use `web/src/automation-v2/d2-parity.test.ts` and
`web/src/daggerheart/d2-sheet-parity.test.ts` as the pattern. Until F1 merges, in-roll state commits use
the staged commit callback.

| ID | Scope (inventory rows) | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| D2-b | Item 2, effect options and counters: `EffectDef.counter`, `unique`, `die`; `RollOption.effectValue`; `Automation.effectCounters`, `classResourceOnly`. | X3 | `convert-v1.ts`, `inventory.ts`, `d2-parity.test.ts`, `v2-sheet.ts`, `surfaces.ts` | Sonnet | 1 | merged |
| D2-d | Items 4 and 5: `RollOption.table`, `costConditions`, `timing`, `chatOnly`; `RollTrigger.timing`, `chatOnly`. Inert `RollOption.selectAmount`, `confirm` and `actionRoll` become documented no-ops, with a test proving v1 ignored them. The G-owned `RollTrigger` inherited overrides stay with G2. | X3 | `convert-v1.ts`, `inventory.ts`, `d2-parity.test.ts`, `schema.ts` | Sonnet | 1 | merged |
| D2-c1 | Item 3, damage side: `ActionDef.damage`, `chatDamage`, `magicOnly`, `sendRoll`; `RollOption.multiplier`, `maximizeDie`, `damageDie`, `proficiency`, `secondaryWeaponDie`, `magicDamage`. | D2-d | `convert-v1.ts`, `inventory.ts`, `roll-event.ts`, `v2-sheet.ts`, `damage-view.ts` (dialog side only) | Sonnet | 2 | merged |
| D2-c2 | Item 3, resource and composition side: `ActionDef.resourceRoll`, `hopeDice`; `RollOption.allResourceDice`, `linkedDamageTrait`, `linkedDamageMultiplier`, `combo`, including composition and boundary cases with D2-c1 fields. | D2-c1 | same as D2-c1 | Sonnet | 3 | merged |
| D2-c3 | `ActionDef.damage` (split from D2-c1): a generic damage-request step and interaction, the damage dialog's cancel hooks, and the action's cost and blocker passed into the dialog. v1 logs no report for damage actions, so v2 must not either. About 35 maintained entries depend on it. | D2-c1 | `convert-v1.ts`, `inventory.ts`, `damage-view.ts`, `v2-sheet.ts` (damage side), `interactions.ts` | Sonnet | 3 | merged |
| D2-a | Item 1: `RollOption.traitChoices`, `chooseTrait`. Remove D2's cross-source passive-modifier block for inline options and Experience refunds, and convert the same-source combinations. Also add a generic v2 presentation for option and trigger rows that are shown disabled with a blocker message (v1 `actionBlocker`), and use it to convert the forms D2-d left open: `RollOption.selectAmount` with `min` above 0, Spellcast `RollOption.actionRoll`, rest/downtime `timing` on `RollOption`/`RollTrigger`, and `RollOption.resourceRoll` (v1 disables the option row while the resource is empty). Reuse D2-c2's generic `require` step for the blocker where it fits. Closes D2: no D row open, no coverage entry names D. | O2, D2-c2, D2-c3 | `convert-v1.ts`, `inventory.ts`, `v2-sheet.ts`, `surfaces.ts` | Sonnet | 4 | merged |

### O: passive modifiers in browser derived values

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| O1 | Fold v2 passive operations into sheet totals and breakdowns: traits, Evasion, thresholds, HP/Stress maximums, Proficiency, armor score, loadout capacity. Keep v1 stacking, condition and effect-gating semantics. Make `dispatch.ts` fold passive operations. Mixed v1/v2 parity tests. | — | `dispatch.ts`, `data.ts`/`rules.ts` derived-value code, `view.ts` breakdowns | Opus | 1 | merged |
| O2 | Roll bonuses: roll defaults, previews and the roll dialog, plus conditional and effect-gated roll modifiers. Closes O. | O1 | `rollbuttons.ts`, `roll-source.ts`, `v2-sheet.ts` (roll dialog), `dispatch.ts` | Sonnet | 2 | merged |

### P: Java host v2 foundation

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| P1 | Validate mixed v1/v2 envelopes in `CatalogFiles`/`HostCatalog` per the schema, with file/entry/field diagnostics. Share conformance fixtures with the TypeScript validator under `src/test/resources/daggerheart/automation-v2/`. | X2 | `CatalogFiles.java`, `HostCatalog.java`, new Java v2 package, shared fixtures | Opus | 1 | merged |
| P2 | Java evaluator for the host expression subset (conditions, passive modifiers, costs, bounds), with conformance tests that run the same fixtures as `evaluate.test.ts`. Include the equipped-weapon damage-die accessor that D2-c1 adds for `secondaryWeaponDie`. | P1 | new Java v2 package, shared fixtures, `evaluate.test.ts` (fixture loading only) | Opus | 2 | merged |
| P3 | Compute `CharacterSheetRules` host stat totals from v2 passive modifiers at parity with O1/O2. Browser/host parity tests for mixed sources. | P2, O2 | `CharacterSheetRules.java` | Opus | 3 | merged |
| P4 | One accessor through which host code reads a source's automation, whether v1 or v2. Route existing reads in `CharacterSheetRules` through it as the pattern, and document it for later ports. Closes P. | P3 | new accessor, `CharacterSheetRules.java` | Opus | 4 | merged |

### F: Brawler pilot and sheet commit integration

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| F1 | Connect D1's commit callback to G1 with one atomic multi-run path. Requested-roll option state joins the outer batch, and D1's block on such runs is removed. Add manual v2 resource adjustment, show G1 `automationRolls` on chat messages, and pass party members to `sheetContext` for `selectTargets`. Convert `RollOption.table` (reassigned from D2-d): roll the table once inside the post-send commit path and reveal nothing before the send, reusing the staged implementation behind `withOptionTables` in `convert-v1.ts` and the face replay in `v2-sheet.ts`; remove the converter's rejection. | P4, D2-a | `v2-sheet.ts`, `batch.ts`, chat message rendering, `surfaces.ts` | Opus | 5 | merged |
| F2 | Brawler stance/Focus through v2 modes and a reusable `stance-focus` handler: `EffectDef.stance`, `ActionDef.shiftStance`, `refocus`, `Automation.stances`. Generic display and reports for v2 modes and item use. Reuse fixture with a differently named mode feature. Remove `brawler.ts`/`brawler-view.ts` paths that this replaces. | F1 | new handler module, `brawler*.ts`, mode display in `surfaces.ts`/`widgets.ts` | Opus | 6 | merged |
| F3 | `RollTrigger.advanceEffect` (Guardian), `ActionDef.check`, `Automation.unarmedWeapon`, `criticalMelee`, including their host reads through P4 (`WarriorAutomation`, `CharacterSheetRules`). Closes F. | F1 | `convert-v1.ts`, `inventory.ts`, `WarriorAutomation.java` | Sonnet | 6 | open |
| F4 | F3 follow-up (added by the orchestrator 2026-12-02): `Automation.unarmedWeapon` (a reusable generated-weapon capability: a source grants an active weapon profile while no other weapon is active, with its trait choice and its own modifiers; replaces the sheet-level generation in `brawler.ts`) and `Automation.criticalMelee` (a reusable bonus on the claimed roll reward plus critical-only `outgoingDamage` proficiency, keeping v1's single reward claim). Host reads through P4 (`criticalMeleeReward`, `claimRollReward`). Closes F. | F1b, F2, F3 | `convert-v1.ts`, `inventory.ts`, `brawler.ts`, roll-reward host path | Opus | 8 | merged |

### R: cut-over

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| R1 | Browser: replace the live loaders (`compendium.ts`, `rules.ts`, `persist.ts`) with `loadCatalogSources`. Run converted sources through the v2 runtime, D1 surfaces and F1's commit path, and legacy sources through `engine.ts`. No source runs in both. End-to-end parity tests. | F2, F3, O2 | browser loaders, `dispatch.ts` | Opus | 7 | merged |
| R2 | Host: mixed loading through P. Port every host read of the converting (A2, including fields converted in D2) fields through the P4 accessor. Assess `OnlineProtocol.VERSION` and `RemoteCompatibility.VERSION`. | F3, P4 | `HostCatalog.java`, `OnlineSessionServer.java`, `CatalogSheets.java` and the X2 host files | Opus | 7 | merged |
| R3 | Rewrite every converting maintained-catalog source in `dmmap-daggerheart/*.json` as a v2 `rules` block, keeping the version-1 envelope. Prefer a checked-in conversion script that is rerun and reviewed over hand edits. Document v2 authoring in `docs/DAGGERHEART_DATA.md`. Closes R. | R1, R2 | `dmmap-daggerheart/*.json`, conversion script, `DAGGERHEART_DATA.md` | Opus | 8 | merged |

### G2: host-authoritative posted-roll automation

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| G2a | Host-applied posted-roll changes: modifier, outcome, difficulty, Duality dice, damage dice rules, event-roll dice edits and damage adjustment. Decide how edits treat kept/dropped dice that `RollDetail` does not transmit. `RollTrigger` rows: `reroll`, `rerollAnyDie`, `rerollDualityDie`, `swapDuality`, `dualityDieBonus`, `advantage`, `disadvantage`, `containsDie`, `damageDiceBelow`, `halfProficiencyDamage`, `weaponDamage`. | P4 | `OnlineSessionServer.java` (posted-roll path), new host roll-edit module, `batch.ts` | Opus | 5 | merged |
| G2b | Persist per-source/rule/roll claims for manual and automatic triggers on the host. Ally/any after-roll triggers with sheet-derived identity on the roll message. `RollTrigger` rows: `exclusiveRollGroup`, `repeatable`, `spendHopeAmount`, `choices`, `tokenGain`, `endEffect`, `keepItem`, and inherited `table`, `costConditions`, `selectAmount`, `confirm`, `actionRoll`. Reconnect and duplicate-delivery tests. | G2a | host claim store, `roll-event.ts` | Opus | 6 | merged |
| G2c | Host-generated chat follow-up actions, plus the inherited trigger overrides `RollTrigger.damage`, `RollTrigger.resourceRoll` and `RollTrigger.sendRoll` (host-run chat rolls and damage from a posted-roll trigger; unowned after G2b), plus `RollTrigger.halfProficiencyDamage` (Glancing Blow; reassigned from G2a: needs a weapon `requestDamage` from an after-roll rule with half Proficiency and host validation): `ActionDef.chatDamage` (reassigned from D2-c1: the host builds the chat damage button in `OnlineSessionServer`), the damage forms D2-c3 maps to `v1-chat-damage` (attack plus damage: ribbet, ice-gloves, vampire; damage in effect actions: the arcane shards, dragonbloom-tea, abyssal-sap, boomcoin, demon-toad-bile). v1 opens those dialogs from the chat damage button by feature or effect name. Proposed design: a weapon field on `requestRoll` passed through `performRoll`, and `bus.damage` resolving a v2 rule's `requestDamage` (carrying `critical` and `attackFear`) for features and pending effects. `ActionDef.followUpAction`, `hostRollAction`, `hostOwned`, `allowSourceOwner`, `deferSourceUse`; `Automation.spellcastSuccessSteps` (Thought Delver). Authorization and claims. | G2b | `ChatActionReports.java`, `ChatCards.java`, chat control | Opus | 7 | merged |
| G2d | The posted-roll operations G2a left blocked: after-roll difficulty changes, damage dice rules and damage adjustment on a posted roll, through G2a's `PostedRollEdits`. Also `RollOption.expendOn`, `requiresRollOutcome`, `preserveEffect`, `matchingDice`, `effect`, `extraHopeDie`, `keepItem`. Transactional post-roll resource/item/Fear consequences through G1 batches. Closes G2. | G2b | `convert-v1.ts`, `inventory.ts`, host post-roll path | Sonnet | 7 | merged |
| G2e | G2 follow-up (added by the orchestrator 2026-12-02): `ActionDef.followUpAction` and `chatDamage` (a batch report follow-up that the host attaches as `actionFollowUp`, plus a v2 chat button); `RollOption.extraHopeDie` (a reusable posted-roll primitive, e.g. `dualityDice {operation: "extraDie", die: "hope"}` in `PostedRollEdits`); `RollOption.expendOn` (a reusable `RollDie.option` tag in `RollDetail`, then an after-roll `forEach` trigger); `RollOption.damage`; the pending-effect attack damage forms (`requestRoll.weapon` naming a rule of an effect the action applies). Closes G2. | G2c, G2d | `convert-v1.ts`, `inventory.ts`, `PostedRollEdits`, chat follow-up path | Opus | 8 | merged |

### G3: host effect, resource and chat-benefit lifecycle

All G3 subtasks touch the host effect path, so run at most two at once and merge serially.

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| G3a | Effect lifecycle: `EffectDef.endOnAction`, `endOnAttack`, `endOnDamage`, `endOnDealtDamage`, `endOnMarkedHp`, `endOnMarkedHpCount`, `endAfterIncomingDamage`, `maintainOnAction`, `onlineCondition`, `unloadedWeapon`, `surgeResource`, `resources`, `tokenResource`, `requiresEffect`; `ResourceDef.whileEffect`; `Modifier.consume`; `Step.fallbackEffect`. Defines the host effect-lifecycle interface the rest of G3, K and L use. | G2d | host effect lifecycle module, `OnlineTokenConditions.java` | Opus | 8 | merged |
| G3b | Chat benefits: all `ChatBenefit.*`, `Automation.actionBenefits`, `ActionDef.chatBenefits`. | G3a, G2c | `ChatCards.java`, chat benefit UI | Sonnet | 9 | merged |
| G3b2 | G3b follow-up (added by the orchestrator 2026-12-02; G3b found no existing primitive could express chat benefits): a reusable chat-claim primitive. A rule's `invite {rules, allowSourceOwner?, maxClaims?, excludeSourceActor?}` names `trigger {type: "claim", exclusive?, sourceOnly?}` rules of the same source; the host attaches v1's `actionBenefits` wire shape; a claim batch (`claim {message, benefit}`, actor = claimant) checks eligibility, one claim per owner, exclusive and `maxClaims`, and writes `claimedBy` in the same store transaction; the browser runs a foreign source's claim rule for the claimant with a `sourceActor` handle. Then convert `ActionDef.chatBenefits`, `allowSourceOwner`, `Automation.actionBenefits` and `ChatBenefit.*` (except `transferStress`, G3c). | G3b, G2e | `rollbuttons.ts` benefit buttons, host `attachActionBenefits`/`claimActionBenefit`, `AutomationBatch.java`, `convert-v1.ts`, `inventory.ts` | Opus | 10 | merged |
| G3c | Cross-actor transfers: `ActionDef.transferHope`, `distributeHope`; `ChatBenefit.transferStress` (coordinate with G3b: whichever merges second integrates). | G3a | host transfer path | Sonnet | 9 | merged |
| G3d | Consumables and tokens (all `ActionDef`): `portions`, `castTokens`, `selectedAmount`, `spentTokenDamage`, `layerRoll`. | G3a | consumable/token paths | Sonnet | 9 | merged |
| G3e | Fear, blood, toggles and targeting: `removeFear`, `giveFear`, `bloodAutomation`, `toggleEffect`, `ActionDef.endEffect`, `target`. | G3a | host effect toggle path | Sonnet | 10 | merged |
| G3f | Token light and movement: `Automation.tokenLight`, `tokenLightSettings`, `EffectDef.blocksMovement` (`ActorEquipmentLights`, `MoveValidator`). | G3a | `ActorEquipmentLights.java`, `MoveValidator.java` | Sonnet | 10 | merged |
| G3g | Equipment: `Automation.equipEffect`, `usesOverrides` (`PairedEquipment`). Closes G3 when no G-owned row remains. | G3a | `PairedEquipment.java`, equipment paths | Sonnet | 10 | merged |
| G3h | G3 follow-up (added by the orchestrator 2026-12-02): the reusable extensions earlier G3 subtasks proposed. (1) A generic `watch` rule producer in the browser (`watchTransitions` between the previous and current sheet, committed through G1) and on the host (`HostEffectLifecycle.afterChange`), for `Automation.equipEffect` (vowkeepers-panoply; K5's armor effects reuse it). (2) A passive `counterMax {source, counter, max}` step for `Automation.usesOverrides`, read by the browser runtime, the host batch, `PassiveStatFold` and v1 `usesMax`/`effectiveFeatureUses` for mixed sheets. (3) A per-roll record `requestRoll {record: {name: NumberValue}}` read as `event.roll.recorded.<name>`, for `castTokens`/`spentTokenDamage` (Unleash Chaos). (4) `EffectDef.surgeResource` (an effect-end consequence such as an `effect.expired` rule), `Step.fallbackEffect` (e.g. `hasPool`), `unloadedWeapon`. | G3a, G3d, G3e, G3g | `convert-v1.ts`, `inventory.ts`, runtime/host lifecycle, validators | Opus | 11 | merged |

### N: shared and cross-source resource pools

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| N1 | Schema, runtime and persisted state for resources declared by one source and used or reset by another (Warlock Favor, Summoner circles, Assassin poison). Ownerless character pools (`scars`, `permanentHp`) as core tracks or explicit owners. External `@value` bindings. Saved-value migration. Document the contract in the schema reference. | P4 | `schema.ts`, `runtime.ts`, `automation-state.ts`, `AUTOMATION_V2_SCHEMA.md` (pool section) | Opus | 5 | merged |
| N2 | Host validation of cross-source spends and resets. Source-tag roll selector identity (Signature Move). Rows `EffectDef.dicePool`, `ActionDef.rollDicePool`, `RollTrigger.banishDifficulty`, `Automation.banishDifficulty`, `dicePool`. Closes N. | N1 | `convert-v1.ts`, `inventory.ts`, host validation | Sonnet | 6 | merged |

### H: multi-target dice pilot

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| H1 | Reusable `multi-target-dice` handler for Deathrun/Bone-Valor: `EffectDef.deathrun`, `deathrunRoll`, `deathrunRemaining`; `RollOption.deathrun`; `RollTrigger.deathrunResult`. Remove the Deathrun-only paths (`BoneValorRules.java`, browser equivalents). Reuse fixture with altered parameters. | F2, R3 | new handler, `BoneValorRules.java`, `bone-valor` browser code | Opus | 9 | merged |

### I: straightforward JSON behaviors

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| I1 | Ancestry choices (`ActionDef.ancestryChoice`), Vitality (`EffectDef.vitality`, `vitalityTotalChanges`), effect `group`/`features`, `ResourceDef.sessionHope`. | R3 | `ancestry-choice.ts`, `vitality.ts`, `feature-groups.ts` | Sonnet | 9 | merged |
| I2 | Warlock: `ActionDef.patronDice`, `spendFavor`; `Automation.hopeReward`; level-based die progression. | R3, N2 | `warlock*.ts` | Sonnet | 9 | merged |
| I3 | Druid: `ActionDef.channel`, `aura`, `channelRawPower`, `menacingReach`; `EffectDef.earthAuraGrant`; `Automation.elementChoice`, `channelBenefit` (`DruidEffects.java`). | R3 | `druid*.ts`, `DruidEffects.java` | Sonnet | 10 | merged |
| I4 | Slayer and dice: `RollOption.rerollBelow`, `rerollBelowProficiency`, `diceResource`; `RollTrigger.damageDice`, `rerollResourceDice`, and `rerollAnyDie`/`damageDiceBelow` (reassigned from G2a: they only modify `damageDice`; use G2a's host event-roll `editDice` plus a dice selection step). | R3, G2d | `convert-v1.ts`, `inventory.ts`, posted-roll edit path | Sonnet | 10 | merged |
| I4b | I4 follow-up (added by the orchestrator 2026-12-02; I4 found no primitive fits): (1) a reusable `selectDice {roll, where, min, max, as}` step (a dice picker binding chosen die indexes) plus an `editDice` selector by those indexes, for `damageDice`, `damageDiceBelow`, `rerollAnyDie` (a chosen Hope/Fear die routes to `dualityDice` reroll; subtracted dice allowed); (2) `rollModifier.diceResource` tagging contribution dice, read by rules as `RollDie.resource`, for `diceResource`/`rerollResourceDice`; (3) `outgoingDamage.rerollBelow` (a number value evaluated at staging), sent with the damage request, for `rerollBelow`/`rerollBelowProficiency`. Unblocks Fearsome Attack, Manipulate Magic, Volatile Magic, Wrathful mastery, Not Good Enough, Foraged Luck Charm, Deadly Raptor. | I4 | `convert-v1.ts`, `inventory.ts`, runtime/host roll edits, validators | Opus | 12 | merged |
| I5 | `ActionDef.specialAction` (Mass Disguise, Night Terror; `SpecialCardActions.java`). Closes I. | R3 | `special-card-view.ts`, `SpecialCardActions.java` | Sonnet | 10 | merged |
| I6 | I1 follow-up (added by the orchestrator 2026-12-02): `ActionDef.ancestryChoice` through a core-owned `replaceAncestry {ancestry, feature}` step and an ancestry/feature catalog collection for `choose.optionsFrom`; downtime timing needs RD1. | I1, RD1 | `convert-v1.ts`, `inventory.ts`, ancestry paths | Opus | 12 | open |
| I7 | I3 follow-up (added by the orchestrator 2026-12-02): `Effect.tags` + a `hasEffectTag()` expression for Druid channel benefits (each benefit a host watch rule) and auras, with a catalog data change naming each aura feature's element; `weaponName(slot)`/`weaponRange(slot)` expressions and `{param}` placeholders in effect text for `menacingReach`. | I3 | `convert-v1.ts`, `inventory.ts`, expressions, validators | Opus | 12 | merged |

### J: transformation, companion and card workflows

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| J0 | Generic v2 entity display and entity-change reports, with mode display coordinated with F2. `Automation.entity`, `ActionDef.summon`. | H1, N2 | `surfaces.ts`, `widgets.ts` (entity sections) | Opus | 10 | merged |
| J1 | `wildshape-transformation` handler: `EffectDef.beastform`, `weapon`; `ActionDef.beastform`, `assumeBeastform`, `evolution`; `Automation.beastforms`, `beastformFree`; all `BeastformDef.*`. | J0 | new handler, `druid-view.ts` form parts | Opus | 11 | open |
| J2 | `companion-lifecycle` handler: `EffectDef.requiresCompanion`, `ActionDef.requiresCompanion`, `ActionDef.companion`, `Automation.companion`, `companionTraining`; all `CompanionRules.*`, `CompanionOption.*`; `MitigationOption.companionIntercept`, `companionArmored` (with L1's mitigation interface if it has merged, otherwise define and hand over). | J0 | `companion.ts`, new handler | Opus | 11 | merged |
| J3 | `card-borrowing` handler (Copycat): `ActionDef.copycat` (`CopycatCards.java`). | J0 | `copycat*.ts`, `CopycatCards.java` | Sonnet | 12 | merged |
| J4 | `card-vaulting` handler: `ActionDef.vaultSource`, `codexSwap`, `chooseEffects`; also the Vitality card action (I5) and `channelRawPower` (I3). | J0 | `sorcerer*.ts` | Sonnet | 12 | merged |
| J5 | `paired-mutagen` handler: `ActionDef.mutagens`, `EffectDef.lockedHp`. Closes J. | J0, RD1 | blood-hunter modules | Sonnet | 12 | blocked on RD1 (see carried items) |

### K: host-linked, reactive and custom-effect workflows

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| K1 | `host-roll-modifier` (Help Ally): `EffectDef.helpAlly`, `ActionDef.helpAlly`, `RollOption.helpAllyDie`, `Automation.helpAllyEvasion`, `helpAllyExperience`, `helpAllyDie`. | G3g, H1 | `help-ally.ts`, `HelpAllyRules.java` | Opus | 11 | merged |
| K2 | `linked-grant` (Witch, Invisibility, lunar phases): `EffectDef.exclusiveSource`, `witchGrant`, `witchLinked`, `activationId`, `requiresSourceEffect`, `linkedTokenResource`, `endOnSourceSevere`; `ActionDef.witchAction`; `Automation.lunarPhases`. | G3g, H1 | `witch*.ts`, `WitchEffects.java`, `InvisibilityEffects.java` | Opus | 11 | merged (partial; see carried items) |
| K3 | `splendor-workflow`: `ActionDef.splendorAction`, `otherPlayerOnly`, `benefitsPerAmount`, `excludeSourceActor`. | K2 | `splendor*.ts`, `SplendorActions.java` | Sonnet | 12 | merged |
| K4 | `party-grant`: `EffectDef.partyDowntimeGrant`; `Automation.partyDowntime`, `grantsFeatures`, `groupGrantedFeatures`. | K2 | party grant paths | Sonnet | 12 | open |
| K5 | `reactive-armor` and `resource-overflow`: `Automation.armorFullEffect`, `armorHalfEffect`, `armorFullHeldEffect`, `zeroHopeClearArmor`, `overflowHope` (`ArmorFeatureRules.java`, `ArcanaSageRules.java`). | G3g | `ArmorFeatureRules.java`, `ArcanaSageRules.java` | Sonnet | 12 | merged |
| K6 | `dm-custom-effect` typed lifecycle: `EffectDef.dmManaged`, `dmUsesRemaining`, `dmUsesMax`, `dmConsumeOnRoll` (`DmCustomEffects.java`, `DmEffectProtection.java`, `DmEffectsDialog.java`). Closes K. | G3g | DM effect Java and browser modules | Opus | 12 | merged |

### L: incoming damage and mitigation

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| L1 | Mitigation framework: `adjustDamage` on `damage.before`. `MitigationOption` core arithmetic and gating (`id`, `label`, `description`, `passive`, `defaultOn`, `when`, `cost`, `uses`, `reduce`, `negate`, `halve`, `double`, `thresholds`, `severity`, `hp`, `replaceHp`, `armorSlots`, `armorSeverity`, `armorCost`, `armorBlocked`, `saveArmor`, `insteadOfArmor`, `markedHpOnly`, `finalSevere`). All `MitigationWhen.*`. Ordering tests. Damage resolution stays code-owned. | G3a, H1, N2 | `damage.ts`, `damage-view.ts`, host damage path | Opus | 10 | merged |
| L2a | Stored rolls and effect-coupled options: `MitigationOption.roll`, all `MitigationRoll.*`, `storeRoll`, `storeDamage`, `storeHalvedDamage`, `effect`, `endEffect`, `endEffectIfNoHp`, `preserveEffect`, `preserveAfterIncomingDamage`, `requiresEffect`, `excludesEffect`, `followUp`. | L1 | same as L1 | Opus | 11 | merged |
| L2b | Remaining `MitigationOption` fields: `texts`, `report`, `reportRoll`, `hiddenRoll`, `protectionZone`, `destroyResourceOnMax`, `giveFear`, `clearStress`, `gainTokens`, `gainHope`, `markStress`, `loadoutDomain`, `patronDice`, `reflectHp`, `recoveryChoice`, `consumeItem`, `quantity`. | L1 | same as L1 | Sonnet | 11 | open |
| L2c | Entry-level mitigation: `EffectDef.mitigation`, `Automation.mitigation`, `conditionalMitigation`, `conditionalDamageRewards`, `unarmoredBase`; and the dice pools reassigned from N2 (`EffectDef.dicePool`, `ActionDef.rollDicePool`, `Automation.dicePool`: Prayer Dice create effects with ally `audience: any` roll triggers carrying `endEffect`, and mitigation with `reduce`/`requiresEffect`/`endEffect`). Closes L. | L2a, L2b, G2b | `convert-v1.ts`, `inventory.ts` | Sonnet | 12 | open |

(The IDs L2a–L2c belong to parent L. Rest/death subtasks below use the prefix RD to avoid confusion
with parent L2.)

### L2: rest, downtime, death, creation and import

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| RD1 | v2 rest/downtime actions in the rest dialog. `RestBenefit` core: `id`, `label`, `texts`, `rest`, `move`, `bonus`, `cost`, `costConditions`, `uses`, `steps`, `condition`, `defaultOn`, `extraMoves`, `reroll`, `table`, `selectAmount`, `confirm`, `report`, `timing`, `chatOnly`, `actionRoll`. `ActionDef.downtime`. | L2c | `rest.ts`, `rest-view.ts`, `rest-summary.ts` | Opus | 13 | open |
| RD2 | `RestBenefit` gating and targets: `chooseAlly`, `castBeforeRest`, `minHope`, `minimumHope`, `requiresZeroHope`, `requiresResource`, `resourceEmpty`, `requiresFeature`, `excludesFeature`, `requiresEffect`, `excludesEffect`, `loadoutDomain`, `usesSource`, `weaponRange`, `weaponRanges`, `consumeItem`, `keepItem`. All `RestMoveModifier.*`. | RD1 | same as RD1 | Sonnet | 14 | open |
| RD3 | Resets and rest-coupled state: `ResourceDef.session`, `sessionReset`, `resetValue`, `minimumReset`; `ActionDef.refreshUses`; `Automation.rest`, `restReroll`, `automaticRestUse`, `automaticRestUseOnAttempt`; `EffectDef.rest`, `consumeLongRestMove`. | RD1 | `rest.ts`, `automation-state.ts` resets | Sonnet | 14 | open |
| RD4 | Death: `Automation.deathMove`, `ActionDef.deathMove`, `doomsday`; `EffectDef.unconsciousHp`, `spectralHp`, `phaseMovement`, `lifeWard` (`DeathMoves.java`). Doomsday scar/core-state mutation and healing floor, as described in the backlog. | L2c, N2 | `death.ts`, `death-view.ts`, `DeathMoves.java` | Opus | 13 | open |
| RD5 | Creation, burden and import: `Automation.creation` (Mancer as a data-driven wizard), `ignoreWeaponBurden`, `Step.itemId`, configurable Demiplane aliases. Closes L2. | RD1 | `mancer.ts`, `creation`, `demiplane.ts` (aliases only) | Sonnet | 14 | open |

### Q: embedded and persisted v1 automation

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| Q1 | Browser: convert v1 automation in custom sheet cards, Customize copy entries, Campaign effects, Copycat borrowed cards and Demiplane import output. Unconvertible sources stay on v1 with a visible diagnostic, and original data is never discarded. | R3 | `persist.ts`, `data.ts` migrations | Opus | 9 | merged |
| Q2 | Host: `CatalogSheets`, campaign storage and DM customized entries. Assess `RemoteCompatibility.VERSION` and `OnlineProtocol.VERSION`. | Q1 | `CatalogSheets.java`, campaign store | Sonnet | 10 | merged |
| Q3 | Rows `EffectDef.manualChanges`, `sourceActorId`, `sourceKey` (core effect-instance data). Closes Q. | Q1 | `convert-v1.ts`, `inventory.ts`, effect-instance code | Sonnet | 10 | merged (not yet run on real data) |

### M: integration, cleanup and documentation

Starts only when every other subtask is merged.

| ID | Scope | Depends | Owned files | Model | Wave | Status |
|---|---|---|---|---|---|---|
| M1 | Per-source state map overflow: preserve prior state and report a problem, with boundary tests. Public runtime expression-evaluation API; replace D1's trial-run probe in `surfaces.ts`. | all except M | `automation-state.ts`, `evaluate.ts`, `surfaces.ts` | Sonnet | 15 | open |
| M2 | Advance every maintained envelope to `version: 2`. Retire `engine.ts`, the browser legacy-source path, legacy state mirrors and bespoke views. Keep on-load conversion for external catalogs and saves; unconvertible sources fail visibly. | M1 | browser loaders, `engine.ts`, `*-view.ts` | Opus | 16 | open |
| M3 | Remove Java v1 automation reads and the host legacy-source path. | M1 | host Java | Opus | 16 | open |
| M4 | Update `DAGGERHEART_DATA.md`, user/Online Play docs and compatibility docs to the shipped format. | M2, M3 | docs | Sonnet | 17 | open |
| M5 | Final verification of M's exit criteria: coverage 994/994, every inventory row converts, no live v1 path, full suites green, and a cold review of the whole branch. | M4 | none (report only) | Opus | 17 | open |

## Carried items

Known limitations found while merging, each with the subtask that must resolve or confirm it. A subtask's
brief includes the items it owns.

| From | Item | Owner |
|---|---|---|
| O1 | v2 passive `modify`/`grant` values must be whole numbers (visible rejection), but v1 `modifierValue` passes a fractional `markedHpMultiplier` or `evalValue` through unrounded. No maintained data does this today. Confirm the end-to-end parity or decide the rounding explicitly. | R1 |
| D2-b | Effect stacking is derived from the v1 action shape (`hostRun`: `target`, `check`, or `chatBenefits` without `actionRoll`). Host-run shapes are still rejected, so the host-path stacking is only unit-tested. Whichever subtask first converts one of those action shapes must add end-to-end tests for host-path stacking and an explicit rejection for an effect reachable by both paths. | F3 (`check`), G3b (`chatBenefits`), G3e (`target`) |
| D2-d | The JSON Schema cannot express where `spend.preview` is allowed; `validate.ts` enforces it, and the Java validator must match (P1 conformance fixtures). | P1 |
| O1, O2 | Feature-action duality rolls now give the first roll bonus the feature weapon, which the dialog's recompute already used. For a pure-v1 character this only changes the first bonus of a weapon-gated modifier when a weapon shares the feature's name. Accepted as a consistency fix. | (none, recorded) |
| O2 | The v1 dice preview line shows a raw `d4` where converted v2 shows `1d4` (`view.ts` "extra dice" line). Cosmetic, before the send only. | R1 (document or align) |
| O2 | Tests for invalid dice sides and non-numeric roll-modifier values are missing (the code reports both as problems). | D2-a |
| D2-c1 | `SEND_ROLL_PREEMPTED_BY` lacks `helpAlly` and `splendorAction`, which v1 returns on before `sendRoll`. Both are rejected as unknown fields today. Add them to the list when converting those fields. | K1 (`helpAlly`), K3 (`splendorAction`) |
| D2-c1 | On the half-Proficiency weapon-damage path the client sends `weaponDamage.maximizeDie` (and v2 Proficiency/multiplier) for v2 options, but the host only honours v1 options and would reject with "options changed". | R2 |
| D2-c1 | `maximizedDie()` returns `NaN` if the dialog has a weapon but the v2 panel was built without `input.weapon`. Also confirm the `/kh0/` to `/kh0/` blocker change is intended. | D2-c3 |
| D2-c3 | A v2 action that posts a roll through the host (`requestDamage`, `requestChatRoll`) pays its costs in the later host commit. If that commit is rejected (stale or disconnected), the roll is already in chat and nothing was paid; v1 pays locally when it sends. The commit path must order or couple the post and the payment so a posted roll is never left unpaid. | F1 |
| D2-c2 | After "Not connected", v2 offers a "Try again" prompt that re-posts the same roll; v1 kept the amount dialog open so the player could also change the amount. Documented in the schema reference and the inventory note. Accepted as a minor flow difference. | (none, recorded) |
| P2 | P2 uses its own shared fixture (`evaluation-conformance.json`, asserted by `EvaluationConformanceTest` and `evaluation-conformance.test.ts`) instead of the fixtures in `evaluate.test.ts`. Accepted deviation. | (none, recorded) |
| P2 | `HostEnv.forSheet` takes the disabled-actor set (copycat-disabled sources) as a parameter, where the browser reads a global set. Host callers must pass the same set, or effect-granted features from disabled sources count on the host but not in the browser. P3 must pass it and test it. | P3 |
| P2 | `HostValues.fromJson` throws `IllegalArgumentException` for a nested JSON null instead of an `EvaluationException` with code `value`; a null in `HostEnv.forSheet`'s `extra` now fails at construction. Make host callers' sheet data errors visible as evaluation diagnostics. | P3 |
| P2 | Some `ts`-tagged evaluation fixtures pin TS behaviour for malformed sheets (an empty armor row or an item without `qty` counts as equipped, a companion option without `id`, `at(xs, 1e300)` gives absent, `hasEffect` key-over-name). Confirm each against v1 browser behaviour when host reads are ported. | R2 |
| P3 | The host's v1 stat fold in `CharacterSheetRules` already differs from the browser's (pre-existing, independent of v2). It ignores `hopeMin`, `requiresArmor` and `armorFull`; ignores `markedHp*`/`markedStressMultiplier`/`min`/`max`; evaluates `@hope`, `@armor_*`, `@total_*` and resource keys as 0; has no companion-training features, no disabled-actor filtering, and counts effect `conditionalModifiers`; uses a different loadout-capacity walk and a Proficiency floor of 0 instead of 1. It does not compute Evasion, Armor Score, thresholds or HP/Stress slots, so host-folded v2 modifiers that read `actor.stats.evasion`/`armorScore`/`majorThreshold`/`severeThreshold` fail visibly. P3 folds v2 at browser semantics and leaves host v1 untouched (option A); its shared fixture pins the divergent v1 host values. Make the host fold browser-exact, as one walk including the missing values. This changes live host v1 totals (a bug fix), so the orchestrator confirms it with the user before merging. | R2 |
| P3 | Gaps in the host evaluation subset make sources that are valid in the browser fail hard on the host. Reads of `actor.stats.evasion`/`armorScore`/thresholds, and of `track()`, `entities` and `event`, throw on the host. Example: a v2 "+1 Proficiency while Evasion >= 12" feature would make every host attack damage roll, Unyielding Armor, Deathrun and `@total_proficiency` cost fail after the cut-over. Before R makes such sources live, add host support for these reads (computing Evasion, Armor Score and thresholds on the host, as in the P3 v1-divergence item), or reject them at load with a visible diagnostic naming the host limitation. | R2 |
| P3 | Malformed-data-only differences in `PassiveStatFold`: a non-number `qty`, a non-array `effect.features`, duplicate shared automation objects, and two trait rows with the same name for Spellcast. Also, `hostV1Divergence` reasons in `host-stat-parity.json` are a per-scenario list rather than the observed causes. | R2 (confirm when porting host reads) |
| P4 | Stored versus catalog automation copies (P4 kept today's rules; `SourceAutomation.resolve`). (1) When the catalog cannot be read, `catalogAutomation`/`Snapshot.automation` silently fall back to the stored copy, so a v2 source could run from a stale v1 copy: make an unreadable catalog fail the request. (2) Totals read the stored copy and actions read the catalog copy, so between a catalog change and the next save the same source can be v1 for totals and v2 for actions: keep the catalog copy as the source of truth for indexed sources (or refresh the stored copy before totals). (3) `deathSources` reads the catalog by name only, and a catalog v1 copy beside a stored v2 copy resolves to v1: move `deathSources` onto `resolve` and confirm catalog-wins for mixed versions. | R2 |
| N1 | Host pool writes (`AutomationBatch` `{actor, pool}` references) check the key only against a pattern, not against the pools the character's sources declare. A client can write any `resources` key, including v1-owned ones, another feature's pool or `Copycat/...` keys. There are no upper bounds (`set` up to 1e6, no maximum or `groupMax`), fractional values are not rejected, and the client's `before` is trusted for an absent or non-number saved value. Validate against declared pools and their bounds. (The player can already save their own sheet, so this is an integrity gap, not an authorization hole.) | N2 |
| N1 | Runtime group caps (`groupMax`) are not enforced, and stored v2 pool values are not re-clamped when their maximum changes (v1 clamps its own resources). The `gold` pool is still undecided. | N2 |
| N2 | Shared pools whose sources are v2 are never reset on rest, because v1 `applyRest` reads only v1 definitions (e.g. Toxic Concoctions' `resetOn: longRest`). Entries that count as complete through shared pools (e.g. Venomancer) depend on this. Confirm Toxic Concoctions' completeness before R. | RD3 |
| F1 | F1 reached the "fails review twice" stop condition. The user reviewed it and approved the merge on 2026-12-02. Rebased onto N2: state-field edits send `reports: []`, each run is the running source for its own pool/state writes, and `surfaces.resourceRoom` uses N2's `resourceCapacity` (a local resource's group room counts only its own source, as in v1; an unreadable sibling makes the room unavailable). Merged as efa7689. | (done) |
| G2b | Merged as f00d516 after the user dropped the roll-attribution check on 2026-12-02 (friends' app: cheating is not a concern). The host trusts the character a roll names, as v1 does; the merged version is 3ffc33f, before the attribution fix. The coverage floor is 635 after merging with F3. | (done) |
| F1b | User decision 2026-12-02: no host round trip may precede a visible roll. Merged: rolls (dialog, requested rolls, `requestDamage`, `requestChatRoll`, table options, trigger repeats) are sent first and their cost batches commit alongside; a batch rejected after the send leaves the roll in chat with a notice (as v1 can). After-roll triggers, automatic and manual, wait for the requesting run's commits after the roll is visible. Only the pre-existing v1 `hostOptions`/`hostAction` path still calls the host before its roll. | (done) |
| F2 | Merged; the user approved the catalog flag `damageTypeChoice` on the Otherworldly stance (2026-12-02). It uses primitives, not a `stance-focus` handler (report arrays and `explicitReport` added in TS/Java/schema). Left open: `brawler.ts`/`brawler-view.ts` stay until the entry leaves the legacy path (K4 `grantsFeatures`, L mitigation); stance end conditions need G3a (the `damage.after` producer must report a negated hit with `amount` 0); creation and level-up still write only v1 `knownStances` (owner R or RD5). | G3a, K4, R |
| G2d | Merged partly (floor 640): `RollOption.effect` (paid rule + free active rule that never charges uses), `matchingDice` (`outgoingDamage.matchingDice`), `requiresRollOutcome` (optional `event.roll.attackOutcome`, damage rolls only), `keepItem` (no-op), and transactional post-roll consequences. Open: `expendOn` needs a reusable `RollDie.option` tag in `RollDetail` (then an after-roll `forEach` trigger expresses it); `extraHopeDie` passed to G2c (host-owned option path); `preserveEffect` belongs with G3a's `endOnDealtDamage`/`endOnMarkedHp` lifecycle. The blocked posted-roll `rollDifficulty`/`damageRules`/`adjustDamage` operations have no v1 consumer and stay blocked. The host's "Sacred Resonance" label match is left for M3. Accepted difference: v1 re-locks a ticked active effect row when its cost is unpayable; v2 leaves it enabled. | G2c, G3a, M3 |
| G2c | Merged partly (floor 679). Open: `ActionDef.followUpAction` and `chatDamage` need a batch report "follow-up" the host attaches as `actionFollowUp` plus a v2 chat button (octarine-wall is also blocked by G3 `giveFear`); `allowSourceOwner` only parameterizes `chatBenefits` (G3b); `RollOption.extraHopeDie` needs a reusable posted-roll primitive such as `dualityDice {operation: "extraDie", die: "hope"}` in `PostedRollEdits`; the pending-effect attack damage (dragonbloom-tea, abyssal-sap, demon-toad-bile, arcane shards) needs `requestRoll.weapon` to name a rule of an effect the action applies (also blocked by G3 `endEffect`); `RollOption.damage` is unconverted with no G2 subtask listing it. Accepted differences: Glancing Blow posts a plain weapon damage roll (label and consequence line lost; Stress and half Proficiency kept); host report wording follows the v2 runtime. Host-path stacking for hostOwned actions has no end-to-end test (carried D2-b item). | G2 follow-up, G3, G3b |
| G3a | Merged (floor 700 with G2c). Lifecycle interface: browser `lifecycle.ts` (`endEffects`, `settleEffects`), host `EffectLifecycle`/`HostEffectLifecycle` (`afterRoll` produces `damage.dealt`/`attack.made`/`action.used` once per posted roll of the holder; `afterChange` produces `hp.marked` `{count, damage:false, stress}` for saved changes, the browser damage application produces `damage:true`). Schema: `EffectEnd.unlessOption`, `Effect.while`, `Effect.onlineCondition`, resource `while`. Open (proposed extensions): `surgeResource` (an `effect.expired` rule), `unloadedWeapon` (no catalog user), `fallbackEffect` (`hasPool`); `actor: "source"` ends need K producers; mitigation preservation (`hpMaintenance`) belongs to L via `unlessOption`. Accepted: `endOnMarkedHpCount` and stances end only on damage, as v1's browser did. | G3 follow-up, K, L |
| G2e | Merged; closes G2 (floor 702). New primitives: `Rule.followUp` (host attaches `actionFollowUp` per run source), after-roll `dualityDice {operation: "extraDie"}` (v1 `applyExtraHopeDie` shares `PostedRollEdits.extraDualityDie`), `RollDie.option` + `optionTag()`, `requestRoll.weaponEffect`. Automatic after-roll rules now run in two passes: roll-changing runs commit first, the rest evaluate on the updated roll (wait after the roll is visible; 15 s timeout). Accepted: a reroll rolls no extra Hope die (v1 rolls and charges again); the v2 follow-up `id` is the rule ID; the expend line is an ACTION USED report. Hallowed Hope's dismiss needs J (Fourth Circle's shared pool). `allowSourceOwner` waits on G3b. | G3b, J |
| F4, G3d, G3f | Merged (floor 706); F closed. F4: `generatedWeapon` (passive, one per source, modifiers only while it is the only active weapon) and `rollReward` reward rules plus `outgoingDamage.critical`; accepted: no "I Am The Weapon" effects-list entry, v2 reward rules add up, the v2 trait choice commits only on Online Play (cut-over gate for offline sheets, R1). G3f: `tokenLight`/`tokenMovement` markers; an invalid v2 weapon is skipped, never fails publishing; `PairedEquipment`/`compendium.ts` must copy the v2 light rule once the Torch catalog entry is v2 (G3g). G3d: portions, layer roll, `selectedAmount`; a v2 `consumeItem` that empties a row removes it (as v1) and v2 actions of a quantity-0 item fail "None left"; open: `castTokens`/`spentTokenDamage` need a per-roll record primitive (`requestRoll {record}` read as `event.roll.recorded.<name>`). | R1, G3g, G3 follow-up |
| G3e | Merged (floor 740). `endEffect` → `removeEffect` (after the steps on sheet actions/options, before them on host-run actions), `toggleEffect` → `branch hasEffect(key, false)` (new optional `includeProtected` argument: DM-managed effects are ignored, as v1), roll-trigger `giveFear`/`removeFear` → `changeFear` (removal shown unavailable at 0 Fear; roll-action cards repaint on Fear changes), `bloodAutomation` → no-op (client gate only). Open: `ActionDef.target` needs host-resolved target sets (`party`, `allActors`, an ally id) plus K's host-linked actor data. Accepted: generic Fear/effect report wording. | K |
| R1, G3g, G3b2 | Merged (floor 758). R1: live browser loading is mixed (`catalog-loader.ts`): sources that are already v2 run only in the v2 runtime, every other source stays on `engine.ts`; no on-load conversion until R3 (`LIVE_ON_LOAD_CONVERSION = false`); an invalid source fails only itself (`compendiumProblems`). Open: creation and level-up write only v1 `knownStances` (no v2 declaration of the stance list; RD5 or a schema extension). G3g: v2 catalog weapons carry their v2 automation through pairing when nothing is lost; `equipEffect`/`usesOverrides` moved to G3h. G3b2: chat claims (`invite`, `trigger {type: "claim"}`, host-stored claim rules per message, effects keyed per caster); open: `transferStress` (G3c), `featureAction` (Cannonball, I and J1). Accepted: claim refusals return 409, Bloodbath's benefits follow the action report. | G3c, G3h, RD5 |
| G3h, G3c | Merged (floor 763). G3h: watch producer (host-only for literal `applyEffect`/`removeEffect` rules, browser-run otherwise, off the save path; edges computed with current definitions so a v1/v2 switch is no edge), `counterMax`, `effect.expired` consequences (Wild Surge posts its line), `hasPool`/`fallbackEffect`, `removeEffect.fromSource`. Open: `requestRoll {record}` (Unleash Chaos, also L2), `unloadedWeapon` (no catalog user). G3c: claim rules may mark HP/Stress/Armor or gain Hope on `event.claim.source`; the host applies them to the live sheet and reports the applied Hope. Open: `transferHope`/`distributeHope` need host-linked actor data (K). | K |
| K6, K5 | Merged (floor 765). K6: new DM custom effects are built as v2 effects (`DmCustomEffects.create`/`toV2`; `dmManaged` protection, `state.dmUses`, roll-based use as an automatic after-roll rule); mitigation presets (L), penalty dice (needs subtracted dice, e.g. `rollModifier.dice.subtract`) and tag-duplicate damage pairs stay v1; existing saved v1 DM effects stay v1 (`convertV1DmEffect` is ready for Q/M). Accepted: a roll-based use is spent only while the rolling sheet view is open. K5: `armorHalfEffect`, `armorFullHeldEffect`, `armorFullEffect` as host watch rules with `!hasEffect` guards; the watch producer matches an upgraded row without `instanceId` to its current row. Open: `zeroHopeClearArmor` (host watch rules need literal `change` steps; must require the source known before the change), `overflowHope` (an `armor.cleared` event). Accepted: a manually removed half/held effect stays removed; Last Bastion ends on an armor swap. | L, Q, M, K follow-up |
| R3 (tests) | 51 `OnlineSessionServerTest` cases stay on restored v1 catalogs (`V1_ENGINE_TESTS`). A read-only check found two live v2 paths without an end-to-end Java test: (1) a v2 chat claim refused after a hosting-session restart (`claimContext` `sessionRolls.contains`; low risk, mirrors v1); (2) a v1 Copycat borrowing a live v2 card (Flight) through `/api/copycat`, the borrow and the vaulting with v2 state keys (unit-tested only). Add (1) with Q2 and (2) with J3. Accepted by design (user decision: no anti-cheat): the host does not re-check v2 after-roll rule conditions; the browser tests cover them. | Q2, J3 |
| I1 | Merged with no conversions; each field needs an extension. `ActionDef.ancestryChoice` (Shapeshifter): a core `replaceAncestry {ancestry, feature}` step plus an ancestry/feature collection for `choose.optionsFrom`, and RD1 for its downtime timing → I6 (new). `EffectDef.vitality`/`vitalityTotalChanges`: a permanent slot-grant batch operation with a reversal record and an edit-mode-removable effect lifetime, plus J4 card vaulting → I5. `EffectDef.group`/`features`: a named-group replacing stacking mode and effect-granted features in `hasFeature`/host lookup → I3 (Druid). `ResourceDef.sessionHope`: a host `session.started`/`scene.ended` producer → RD3. | I3, I5, I6, RD3 |
| Q1 | Merged: `stored-copies.ts` converts custom sheet rows (no served catalog names them, not linked, custom, generated, paired, Copycat or talisman) whole on load, keeps their state and persists them as v2, so the host reads the same copy through P4; rows that cannot convert or are held back stay v1 with a console warning (`storedCopyReports`). Open: Customize copies, DM effects and equipment overrides of v2 entries (Q2); effect-instance rows (Q3); a row named only in an unserved homebrew `*.json` converges after the first save. | Q2, Q3 |
| I2 | Merged: `patronDice` (heal/ire/vengeance; d6, d8 from level 5) and `spendFavor` convert; no entry newly converts yet (the Warlock entries wait on `hopeReward`, K, I3, I4b and L). The v2 runtime and host now clamp every HP `clear` to the healing floor (`permanentHp` + effect `lockedHp`) like v1, instead of the host refusing. Open: `Automation.hopeReward` needs an alternative roll-reward claim (`rollReward {instead: true}` rule offered beside the claim button, applied in the `rewardClaimed` transaction). | I follow-up |
| I3 | Merged (floor 766): `Effect.group` (replaces the holder's other group effects, DM-managed kept; v1 `addEffect` also replaces a stored v2 member) and `Automation.elementChoice` (optional enum state `element`, choose-once state field; `optional` now allowed on string/enum states). Open, with proposed extensions: `channel`/`channelBenefit`/`aura` need `Effect.tags` + `hasEffectTag()` and a catalog change naming each aura's element; `menacingReach` needs `weaponName(slot)`/`weaponRange(slot)` and `{param}` effect text → I7 (new); `earthAuraGrant` → K2; `channelRawPower` → J4; `EffectDef.features` → J1. Latent: the v2 element choice does not write back to the sheet's `element` (no reader today; M); `CopycatCards.java:61` prefixes effect `group` with "/", which would fail validation for a copied card with a grouped effect (J3). | I7, J1, J3, J4, K2, M |
| F2 (audit) | The v1-path audit found F2 had narrowed the v1 Otherworldly damage-type choice (name check replaced by the flag, and `persist.ts` deleted the field on load). Restored for v1 stance effects until M (6b2b7a37). No other merged subtask removed v1 handling. | M |
| Q2 | User decision 2026-12-02: approved the automatic rewrite of the DM's Customize copies (`variantOf` entries) to v2 in the DM's own catalog files when the DM compendium opens, with a backup, on condition of the review fixes (numeric-value equality per copy, revision recheck right before the swap with the backup taken from the replaced bytes, flush before rename, bounded backups that keep the original v1 copies). | (approved) |
| H1 | Merged (floor 767): Deathrun through the new after-roll `repostRoll` step, `outgoingDamage.minimumProficiency: 0`, option tags on weapon damage, and `RollContribution.maximized` so a maximized die stays removable; Glancing Blow refuses tagged/`minimumProficiency` options like v1. v1 Deathrun paths kept for v1 sources until M. Accepted: Continue is a chat button with a die choice; the run ends with the roll that leaves one die; no uses badge on a v2 run. | M |
| Migration scope | User decision 2026-12-02: converting v1 data to v2 is a one-time job: the maintained catalogs, the DM's catalogs and about 7 saved characters. No long-term v1 compatibility is needed beyond that (no on-load conversion for external v1 catalogs or old saved data after M). Plan consequence: Q3 and M replace ongoing conversion with a one-time, backed-up migration command run against the user's data folder, verified per character; M then removes the v1 engine, the v1 host reads and the on-load conversion paths. Keep v1 paths working until that migration has run. Don't build elaborate per-load migration for rare legacy shapes. | Q3, M |
| Q2, I5 | Merged (floor 769). Q2: saved v1 DM effects convert on host hydration (`DmCustomEffects.migrateStored`, exact `createV1` shape only); the DM compendium converts Customize copies once and the host rewrites them per copy (numeric-value equality, revision recheck before the swap, flush before rename, backups `<category>.json.v1-original.bak` + cumulative `.v1-copies.bak`); equipment overrides of v2 entries stay v1 until M. I5: Mass Disguise and Night Terror convert; `requestChatRoll {host: true}` rolls on the host in the batch (one round trip, as v1); `changeFear` applies to the live Fear (a clear beyond the pool is refused, as v1); `startCountdown`; permanent effects and `grant {lifetime: "permanent", record}`; `convertV1VitalityEffect` keeps v1 markers (not wired live: the one-time migration should run it). Open: the Vitality card action needs J4 vaulting. | J4, migration |
| I7 | User decision 2026-12-02: approved the catalog data change adding `auraElement` (Fire/Earth/Water/Air) to the four Elemental Aura features' `channelBenefit` in `druid-warden-of-the-elements-specialization` (v1 data; v1 ignores it; the converter reads it instead of parsing the feature name). | (approved) |
| I4b | Merged (floor 774): `selectDice` (picker binding die indexes; `die.index`/`die.resource`; `editDice.anyPool`; a picked Hope/Fear die rerolls through `dualityDice`), `rollModifier.diceResource`, `outgoingDamage.rerollBelow`. All seven I4 rows convert; Volatile Magic (J4 `channelRawPower`), Deadly Raptor (J1), the Slayer foundation (I `hopeReward`, L2) and mastery (K4) stay held. | J1, J4, K4, L2 |
| I7 | Merged (floor 775): `Effect.tags`, `hasEffectTag()` (name-derived channel tags for v1 instances only), `weaponName/weaponRange(slot)`, `{param}` effect text; Druid channel/benefits (host watch rules), aura (request replaced in the same host transaction), Menacing Reach; `auraElement` added to the four Elemental Aura features (user-approved). Warden of the Elements still held by K4/L. | K4, L |
| J0 | Merged (floor 779): `entityPool` and `summonEntities` (counted entities in pools, v1 summon parity) plus individual entities (`createEntity` family) with display and reports; multi-source run segments commit per source. The four Summoner subclass entries convert but stay in `rewrite-catalogs.ts` `HELD_BACK` until the Summoner class converts (its `distributeHope`, K). Open: `RollOption.summon`/`RollTrigger.summon` override rows (J, no catalog users). | K, J |
| Rest resets | Fixed and merged (found by the L1 review): v2 use counters reset by their saved `per` on short/long rests (browser `applyRest`), `refreshUses`, scene end and new session (host `resetPeriod`), and v2 resources by v1's `resetOn`/`longRestLoss`; the host now sends `automationState` with feature state. 116 live v2 entries had been affected since R3. Follow-up `av2-rest-resets-2`: v1's loss-before-expiry order, `minimumReset`, `refreshUses` and shared host fixtures. The rest of RD3 (state resets, session resources) stays open. | RD3 |
| K2 | Merged (floor 783): `Effect.linked` (Circle of Power, Moonbeam: linked grants end with their source, host `LinkedGrants`) and `endOnSourceSevere`; four entries live. Accepted: a self-applied source-severe effect ends only via the host. Open K follow-ups: `exclusiveSource`, `requiresSourceEffect`/`hasSourceEffect`, Witch grants/actions, lunar phases, `transferHope`/`distributeHope` and the host-linked actor browser half. | K follow-up |
| J5 | Blocked on RD1 (no commit). Mutagens (`blood-hunter-order-of-the-mutant-foundation`) is a `downtime` action with `downtime.additional`; v2 has no rest-dialog entry point, `HOLD_BACK_RULES` holds every non-`action` timing, and v1's rest order (release the previous brew's HP lock before healing, brew after the refresh, additional move without a slot) needs RD1's rest-move hooks. Plan after RD1: a generic `EffectDef.lockedHp` field (number or expression, only with `duration: rest`, released at the start of the next rest before healing, non-dismissable; validators and conformance), the brew as `choose`/`branch`/`applyEffect`/`spend`, parity and hydrate-then-save tests; +1 entry. | RD1 |
| K1 | Merged (floor 844): Help an Ally as v2 (`helpAlly` step with the core dialog and a `helpAlly` batch op; passive `helpDie`; host-read `helpExperiences`, `helpEvasion`); every host-given help is a v2 effect whose option adds `dualityDice helperDie`, and the ally's roll is sent first with an `advantagePool` (removes v1's pre-roll transactional trip). Stored v1 help effects keep the v1 path. Live v2 tests cover Eloquent, Enchanted Aid (help and swap), Love Guard, Tactician, `spellcastOnly`. Accepted: a failed post-roll commit leaves the help effect for a later roll; Tactician Experiences are an inline choice; Heavenly Aid held with the Summoner subclasses. | K follow-up |
| J2 | Merged (floor 836): Beastbound companion as declarations and primitives (`companion`, `companionTraining`, `companionIntercept` steps; `companionAvailable()`, `companionTraining(id)`; `companionStress` track; host `CompanionDeclarations`); v1 option-id behaviours become declarations (`stat: hope`, `armored`, `rescue`). The v1 `/api/feature` Hope-command test is pinned to v1 catalogs; the live v2 "Build on companion success" batch (advantage persisted once per roll) has its own host test. Open: `RollOption.companion`/`RollTrigger.companion` (no catalog user); the companion record stays in the sheet's `companion` field (entity stats are numbers only). | J follow-up |
| K3 | Merged (floor 837): Stunning Sunlight converts with existing steps (the sheet rolls the dice; a Copycat-borrowed Sunlight works). Eight Splendor entries stay v1 with named blockers: Healing Hands, Second Wind, Salvation Beam, Invigoration (host-linked actor data `ActionDef.target`, K2 section; Invigoration also a cross-actor use restore), Zone of Protection and Conjured Steeds (`hasSourceEffect`; Zone also L2b `protectionZone`), Resurrection (v2 `moveCard` does not set `resurrectionVaulted`, which `SplendorActions.preserveSave` relies on), Reassurance (`otherPlayerOnly`: proposed `audience: "otherPlayer"`). | K follow-up |
| J4 | Merged (floor 823): `vaultSource`, `codexSwap`, `channelRawPower`, `chooseEffects` through a `moveCard {vault|swap}` step; Counterspell, Codex-Touched, Vitality, Transcendence and the `sorcerer` class entry (Channel Raw Power, Volatile Magic) live. Review fix: the converted Vitality no longer writes `state.vitalityBenefits`, so v1's `migrateVitality` adds no second effect on hydrate or `preserveSave` (host hydrate-then-save test). Accepted: choices asked one after another; an edit-mode removal leaves the card vaulted; swap does not check `own` (honest clients). | (done) |
| L2a | Merged (floor 833): `MitigationOption.roll`/`MitigationRoll.*` (`damageDice` step), `requiresEffect`, `excludesEffect`, `effect`, `endEffect`, `storeDamage`, `followUp` as post-damage steps; 8 entries live (Galapa, Harrowbone, Circle-Forged Dreadplate, Primal Origin and Syndicate masteries, Shrug It Off, Lightning Scarab, Werewolf). `endEffect` keeps DM-managed/permanent protection (v1's removal made the whole save fail on `DmEffectProtection`). Live v2 Werewolf claim tested on the host; the host does not re-check v2 after-roll conditions (user decision). Open with named blockers: `storeRoll`, `storeHalvedDamage` (typed effect-instance `params`, `effectParam()`), `preserveEffect`/`preserveAfterIncomingDamage` (L2c container), `endEffectIfNoHp` (would-be-marked HP value). Resonant Harness and Witherroot Charm convert but are held for RD1. | L2b, L2c, RD1 |
| J3 | Merged (floor 818): `ActionDef.copycat` through a `borrowCard` step and batch operation (host `applyBorrowing`, shared `installBorrowedCard` with v1); clearing a borrowed card now also removes its v2 state (`<row id>/borrowed*`) and effects. Copied v2 effect groups become `Copycat_<card>_<group>`; mode groups stay local by design. Carried R3 test (v1 Copycat borrowing live v2 Flight) and the I3 group-prefix fix done. Accepted (user decision, no anti-cheat): the host trusts the batch's `maxLevel`, Hope spend and use. | (done) |
| L1 | Merged (floor 817, 783 before): mitigation options as `damage.before` rules (`damageGate`, `adjustDamage`; the Take damage dialog reads the steps as declarations and resolves the damage itself; host `MitigationRules`); 34 entries live, including `conditionalMitigation` taken early from L2c. Q2's "cannot convert" fixture now carries an L2b `report` so it stays unconvertible. | L2a, L2b, L2c |
| Rest resets (follow-up) | Merged: v2 `loss` applied in v1's order (before surge zeroing and effect expiry), reset floor/clamp like v1 (`minimumReset`/`resetValue` never convert), shared fixture `period-resets.json` checked by TS and by the host (`sceneEndAndNewSessionMatchTheSharedPeriodResetFixture`). Accepted from review: the TS fixture-counter assertion is tautological (the Java test is the real check); the floor test compares v1 and v2 without absolute values. | RD3 |
| Q3 | Merged with review fixes: `npm run automation:migrate-data -- "<data folder>" [--dry-run]` / `--restore` converts the DM's catalogs and saved characters once, with a hashed backup; blockers (nothing written) for no characters, a campaign without `campaign.json`, an unverifiable character, duplicate catalog ids, a changed file. Verification compares stats, uses, pools and effect counter values, not roll-time effects or counter maximums (accepted under the one-time migration scope). Not yet run on the user's data: the user runs it (dry run first) before M. The data-migration test file (~20 s) once failed as a suite under full-run load and passed on rerun. | M |
| Test speed | Merged: `OnlineSessionServer.stop()` released its lock while Jetty stops (it deadlocked with `onDisconnect`, so every stop with open sockets waited out the 5 s pool timeout; also a real hang when stopping a session with players connected). `OnlineSessionServerTest` 763 s → ~80 s (the login reservation is an instance field tests shorten); the full Java suite runs in one piece in about 5 minutes. | (done) |
| R2 | Merged with the user's approval (2026-12-02) of the v1 stat-fold fix (`37df741` and its rebased successor). The host's v1 fold becomes browser-exact (`BrowserStatRules`): hopeMin/requiresArmor/armorFull gates, marked HP/Stress values, min/max, `@hope`/`@armor_*`/`@total_*`/resource keys, companion training, disabled-actor filtering, effects without `conditionalModifiers`, the browser loadout walk and a Proficiency floor of 1 (Deathrun keeps 0). No protocol version bump (additive `weaponDamage.v2Options`). | (done) |
| R2 (other) | Host reads of converted fields go through P4; an unreadable category file fails the request (other `*.json` keep the fallback); hydration prefers the catalog copy when either copy is v2, but rows linked to a catalog entry with their own override stay whole (G3g), so for those totals read the override and actions the catalog copy; `CatalogSheets` replaces automation whole on a v1/v2 switch; Evasion, Armor Score and thresholds are computed on the host (`BrowserStatRules`); the host subset reads `track()`, `resource()`, entities and `event`. Open: Splendor's listing of v2 use counters (K); raw reads of non-converting v1 effect-instance fields (DM/Witch effects, K). | K |
| R3 | User decision 2026-12-02: approved starting R3 (rewriting the maintained catalogs as v2, which makes converted entries live in play). Run on Opus instead of Sonnet because it changes live content. The conversion script must be rerunnable: the orchestrator reruns it after every later conversion merge (G3c, G3h, K, L, J, ...). | (done) |
| R3 (merged) | Merged: `npm run automation:rewrite-catalogs` rewrites 755 entries / 792 sources from archived v1 originals (`catalog-v1-sources.json`, keyed by feature identity); `-- --check` runs in `npm test`. Every later conversion subtask reruns the script and commits the regenerated catalogs. 10 rest/downtime entries are held back (`HOLD_BACK_RULES`) until RD1. Live fixes: instance IDs before derived values (creation, level-up, testing builds keep their IDs), host `assignMissingInstanceIds` (Copycat borrows included), never-linked feature/heritage/card rows take the catalog copy, DM Customize validates v2 copies, Tempest's card renders its own rules. Open: never-linked equipment rows with differing copies stay v1 (G3g rule). | RD1 |
| F3 | Partly merged (009f0f8): `ActionDef.check` and `RollTrigger.advanceEffect` convert (floor 629); unconvertible v1 combinations are rejected (`v1-effect-uses` for an advance trigger that charges uses, `check` beside `advanceEffect` or `damage`, an advanced effect defined twice). Still open under F3: `Automation.unarmedWeapon` (needs a generic generated-weapon capability; overlaps F2's Brawler work) and `Automation.criticalMelee` (needs a reusable bonus on the claimed roll reward plus critical-only `outgoingDamage` proficiency). Host reads of `check`/`advanceEffect` stay on the v1 feature-action path in `OnlineSessionServer`; converted sources reach the host as batches, so porting those reads belongs to R. | F3 follow-up, R |
| N2 | A state-field edit (`stateFieldEdit`, `presentation.noReport`) makes the host post "Workflow completed", because the host journals every accepted batch, while v1 saved the field silently. When F1 rebases onto N2, send `reports: []` for `noReport` runs so the edit stays silent. | F1 |

## Contract changes

A session that hits a gap in the contract stops and reports it. The orchestrator decides whether to:

1. extend the contract (AUTOMATION_V2.md or the schema reference) in its own commit, then re-brief; or
2. reassign the row, naming the concrete blocker and a receiving open subtask, per the ownership rules.

Rows are never reassigned to a merged subtask, and the pinned `automationEntries` count never drops.

## Stop conditions

The orchestrator pauses and asks the user before continuing when:

- a contract change would alter semantics already relied on by merged subtasks;
- `OnlineProtocol.VERSION` or `RemoteCompatibility.VERSION` needs an incompatible bump;
- a subtask fails review twice;
- the full suites fail after a merge and the cause is not obvious;
- a catalog content change is proposed under the `automationEntries` rule.
