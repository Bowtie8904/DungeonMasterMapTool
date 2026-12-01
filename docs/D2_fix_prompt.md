Fix the reviewed D2 implementation for Daggerheart automation v2. This is implementation work, not another review or a planning-only task.

Context
D1 and G1 are committed. D2 has uncommitted changes claiming 9 newly converted fields, coverage of 539/994, and no remaining D-owned fields. Review found reproducible conversion defects, unapproved UX changes, and unjustified ownership transfers. Do not consider D2 complete merely because inventory ownership says so.

Inspect git status first. Preserve existing changes and generated assets, including the pre-existing untracked index-Mcwxi-nE.js. Do not stage or commit.

Read:
- docs\AUTOMATION_V2.md, especially parity requirements and D1/D2/F/G2/J/K/L/M
- docs\AUTOMATION_V2_SCHEMA.md and docs\AUTOMATION_V2_INVENTORY.md
- web\src\automation-v2\convert-v1.ts, inventory.ts, d2-parity.test.ts and related tests
- D1 surfaces.ts, widgets.ts, interactions.ts, roll-event.ts
- web\src\daggerheart\v2-sheet.ts, view.ts and the relevant v1 engine.ts behavior

1. Fix three reproduced conversion defects

A. Conditional dice without base dice
optionDice() returns early when scaledDice() returns undefined. Consequently, these valid v1 options convert successfully but silently lose their bonus:
- diceByFeature: { Gift: "1d8" }, with the Gift feature present
- diceConditions: [{ markedHp: 1, dice: "1d8" }], with HP marked
  Neither requires a base `dice` field in v1.
  Preserve positive and negative cases, replacement order and die-size behavior. Never silently discard accepted fields.

B. Quantity and bonus precedence
The converter multiplies traitValue, derivedProficiency and resourceMultiplier bonuses by results.quantity. V1 configuredRollOption() scales ordinary option.value, dice counts and costs; selectedRollBonus() still resolves those alternative bonus sources without quantity scaling.
Reproduced with quantity 2:
- Strength 3: v1 +3, v2 +6
- Proficiency 1: v1 +1, v2 +2
- resource 3 × multiplier 2: v1 +6, v2 +12
  Preserve v1 semantics, including mixed-field precedence. Do not change v1 behavior to make tests agree.

C. Requested-roll identity
The real v2 sheet path sends only generic action/trait/spellcast tags. It drops the originating card/feature and feature-action tags.
For a card Ward, action cast, preserve the applicable identities:
- card:Ward
- featureAction:card:Ward:cast
  These drive mechanical roll matching, not just display.
  Carry source/rule identity through generic runtime/UI interfaces without feature-name branches. Cover feature sources and nested card spells where applicable, plus posted-roll reconstruction and trigger matching.

2. Restore UI/interaction parity

The schema documentation currently admits differences that were not approved:
- Confirmation precedes amount selection, while v1 selects the amount first.
- Roll-option quantity is requested later instead of using v1's inline control.
- Missing pre-click availability checks become runtime failures.
- Requested-roll button wording, including the highest-trait label, differs.
- Blocker wording and extra generic “rolled N” report lines differ.

Compare actual v1 and v2 sheet/dialog paths, not only generated JSON or mocked runtime requests. Preserve labels, placement, cost/bonus previews, confirmation order, availability, cancellation and reporting. Do not add confirmations where v1 has none.

The existing test asserting confirmation-before-amount encodes the regression; replace it with a genuine parity test. Keep defensive runtime checks as well as UI availability checks.

Do not mark unsupported combinations as lossless conversions. If a necessary contract extension cannot be completed within scope, retain an actionable rejection and report the blocker explicitly.

3. Correct blocker ownership

Re-triage the D2 reassignments against the actual code and destination backlog scope:

- Keep genuine posted-roll edits, host claims and after-roll transactions with G/G2.
- Keep genuine Sorcerer/Mutagen effect-choice work with J.
- F grew from 8 to 38 unconverted mappings without a corresponding approved scope change. Generic die-size/trait selectors, mutual exclusion and other roll-panel UI are not automatically Brawler work. Restore and finish D2-owned UI work rather than silently making F a catch-all.
- spellcastDifficulty is supplied before sending the roll, not a posted-roll mutation. Correct its G assignment and implement the appropriate generic conversion/UI support.
- costConditions uses existing sheet predicates to replace costs; it is not blocked by progression or a new lifecycle. Implement it using generic conditions/cost evaluation.
- multiplier and maximizeDie configure outgoing damage rolls. Re-triage their actual missing support; do not describe them as edits to an already-posted attack.
- followUpAction is a host-generated chat follow-up action (Thought Delver), not a companion/transformation workflow. Assign its host/chat contract to G2 and document any UI integration dependency.
- doomsday performs local repeated rolls, scar changes, healing and effect application. Identify the actual missing core-state support; L is the likely owner for scar/core-rule integration, not K merely because an effect is involved.
- Check the remaining reassignment notes too. Every deferred field must name a concrete missing capability and an unfinished task whose scope covers it.

Update destination backlog scope/acceptance criteria for justified deferrals. Do not create a new backlog split or broadly enlarge F without approval. Never assign unconverted fields to finished A2, or relabel fields solely to satisfy the “no D remains” assertion. Leave D2 explicitly incomplete if real D2 work remains.

4. Validation and documentation

Add permanent regression tests for all defects above and meaningful v1/v2 parity tests for newly supported fields. Use real catalog examples plus synthetic composition/boundary cases.

Keep inventory claims consistent with converter acceptance. Regenerate the inventory docs using the existing command and measure coverage again. Do not inflate coverage by accepting lossy conversions or blindly lower the monotonic baseline.

Run focused automation-v2 and affected sheet/roll/UI tests, then npm run build in web and mvn process-resources at the root. Capture the verbose coverage report. The Java project requires JDK 25.

Update directly related docs to describe actual behavior, removing inaccurate completion/parity claims.

Non-goals:
- No maintained-catalog migration or live-loader activation.
- No Brawler/Deathrun migration or implementation of G2’s host transaction work.
- No fixes to B’s state-map overflow or the expression-API cleanup assigned to M.
- No unrelated refactoring.

Report:
- Defects fixed and parity demonstrated
- Final ownership changes with concrete blockers
- Measured conversion coverage and checks run
- Any unfinished D2 work, plainly stated