// Task I6: v1 `ancestryChoice` (Shapeshifter's Change Shape and Only Skin Deep) converts to `choose` steps over the ancestry catalog
// collections (`ancestries()`, `ancestryFeatures()`) and the core-owned `replaceAncestry` step, as a sheet action and a downtime move.
// The tests run v1's real code (view.ts's sheet path is rules.ts `replaceAncestry`, which v1's rest also ran) and the v2 runtime and
// rest on the same characters and compare the choices offered, the report lines and the sheet each leaves. v1's rest moves and
// sheet buttons are retired (task M2); what they offered is kept as literals. The host batches are pinned in `i6-ancestry-batches.json` with the sheet v1's `replaceAncestry` leaves, which
// `AncestryReplacementTest` replays on the host. A reuse fixture ("Mask of Many Faces") reuses the primitives with other values.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { buildRequestBatch } from '../automation-v2/batch';
import { loadCatalogSources } from '../automation-v2/catalog';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { CANCELLED, runRule, type ChoiceRequest } from '../automation-v2/runtime';
import type { Automation } from '../automation-v2/schema';
import { commitRuns, type V2CommitRequest } from '../automation-v2/surfaces';
import { ancestryFeatureNames, readsAncestryCatalog } from './ancestry-catalog';
import { syncAutomationState } from './automation-state';
import type { CompendiumEntry, CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { derivedStats, syncResources } from './engine';
import { availableMoves, resolveRest, restChangesAncestry } from './rest';
import { v2RestQuestions, v2RestRule, type RestAnswers } from './rest-v2';
import { creationGrant } from './creation-declarations';
import { ancestryFeatureChoices, replaceAncestry, replacesAncestry, setTransformation, type RulesData } from './rules';
import { withTexts } from '../automation-v2/test-texts';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/i6-ancestry-batches.json', import.meta.url));
const rulesData = (text: (name: string) => string): RulesData => {
  const of = (name: string) => (JSON.parse(text(name)) as CompendiumFile).entries;
  return { classes: of('classes'), ancestries: of('ancestries'), communities: of('communities'), weapons: of('weapons'), armor: of('armor'),
    consumables: of('consumables'), cards: of('domain-cards'), transformations: of('transformations'), items: of('items') };
};
const v1 = rulesData(v1CatalogText);
const live = rulesData(liveCatalogText);

/** A Shapeshifter of `ancestry` keeping `feature`, from the v1 originals or the live (v2) catalogs. */
function shifter(data: RulesData, ancestry: string, feature: string): CharacterSheet {
  const c = emptyCharacter('Shifter');
  c.className = 'Warrior';
  c.ancestry = ancestry;
  c.hp.slots = 6; c.hp.on = 2;
  c.stress.slots = 6; c.stress.on = 1;
  c.evasion = 10;
  setTransformation(data, c, 'Shapeshifter', feature);
  syncResources(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** What the comparisons read of a sheet: the ancestry, the heritage rows, the creation-granted tracks and every derived value. */
const outcome = (c: CharacterSheet) => ({
  ancestry: c.ancestry, ancestryFeature: c.ancestryFeature, heritage: c.heritage.map(row => `${row.source}: ${row.name}`),
  hp: { slots: c.hp.slots, on: c.hp.on }, stress: { slots: c.stress.slots, on: c.stress.on }, evasion: c.evasion,
  effects: c.effects.map(effect => effect.name), testingBuild: c.testingBuild, stats: derivedStats(c),
});

type Answers = Array<string[] | typeof CANCELLED>;

async function runSheet(c: CharacterSheet, feature: string, rule: string, answers: Answers, ancestries: CompendiumEntry[] = live.ancestries) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const requests: ChoiceRequest[] = [];
  const ctx = { ...sheetContext(c, { sources, ancestries }),
    interactions: { choose: (request: ChoiceRequest) => { requests.push(request); return answers.shift() ?? CANCELLED; } } };
  const source = sources.find(item => item.name === feature)!;
  const found = source.automation.rules.find(item => item.id === rule)!;
  const result = await runRule(ctx, source, rule);
  if (result.status !== 'completed') return { result, requests, lines: [] as string[], batch: undefined };
  const runs = commitRuns(ctx, sources, source, found, result, { actor: c.name });
  const request: V2CommitRequest = { actor: 'self', sources, label: found.label ?? feature, runs };
  const batch = buildRequestBatch(request, { self: 'ACTOR' });
  delete batch.requestId;
  return { result, requests, lines: runs[0].report.lines, batch };
}

/** v1's sheet button: the dialog's choice, `replaceAncestry` and the line view.ts logs. */
function v1Sheet(c: CharacterSheet, ancestry: string, feature: string, data: RulesData = v1): string {
  replaceAncestry(data.ancestries, c, ancestry, feature);
  return `Used a downtime move: ${c.ancestry} - ${c.ancestryFeature}`;
}

/** The host's part of a committed batch, as the browser mirror of v1 performs it (AncestryReplacement mirrors this on the host). */
function applyBatch(c: CharacterSheet, batch: { operations: Array<Record<string, unknown>> }): void {
  for (const op of batch.operations.filter(item => item.type === 'replaceAncestry'))
    replaceAncestry(live.ancestries, c, op.ancestry as string, op.feature as string);
  // The host assigns the new rows their instance IDs (assignMissingInstanceIds), as the browser does on load.
  expect(syncAutomationState(c)).toBeUndefined();
}

describe('I6 conversion', () => {
  it('converts the Shapeshifter entry: a sheet action and a downtime move per choice, recognised as keeping one feature', () => {
    const raw = JSON.parse(v1CatalogText('transformations')) as CompendiumFile;
    const entry = raw.entries.find(item => item.id === 'shapeshifter')!;
    expect(loadCatalogSources({ ...raw, entries: [entry] }).legacy).toEqual([]);
    const shapeshifter = live.transformations.find(item => item.name === 'Shapeshifter')!;
    for (const feature of shapeshifter.features!) {
      const rules = (feature.automation as unknown as Automation).rules;
      expect(rules.map(rule => [rule.id, rule.trigger.type === 'action' && (rule.trigger.timing ?? 'action')])).toEqual([
        [rules[0].id, 'action'], [`${rules[0].id}-downtime`, 'downtime']]);
      expect(rules[0].steps).toEqual(rules[1].steps);
      expect(rules.every(rule => readsAncestryCatalog(rule) && rule.presentation?.explicitReport)).toBe(true);
      expect(replacesAncestry(feature.automation)).toBe(true);
    }
    // setTransformation keeps one ancestry feature from the start, as for the v1 original.
    expect(() => shifter(live, 'Giant', '')).toThrow('Choose the ancestry feature to retain.');
  });

  it('lists the features a character may keep as v1 ancestryFeatureChoices', () => {
    const names = live.ancestries.map(entry => entry.name);
    for (const ancestry of [...names, 'Elf / Giant', 'Human / Simiah', 'Unknown', 'Elf / Unknown'])
      expect(ancestryFeatureNames(live.ancestries, ancestry), ancestry).toEqual(ancestryFeatureChoices(v1.ancestries, ancestry).map(f => f.name));
  });

  it('keeps every other action field out: v1\'s sheet ignores it while its rest runs it', async () => {
    const { convertV1Automation } = await import('../automation-v2/convert-v1');
    expect(() => convertV1Automation({ actions: [{ id: 'a', label: 'A', ancestryChoice: 'ancestry', cost: { hope: 1 } }] }, 'transformations', '/a'))
      .toThrow(/ignores cost/);
    expect(() => convertV1Automation({ actions: [{ id: 'a', label: 'A', ancestryChoice: 'other' }] }, 'transformations', '/a')).toThrow();
    // Without downtime timing v1 offers only the sheet button.
    const sheetOnly = convertV1Automation({ actions: [{ id: 'a', label: 'A', ancestryChoice: 'feature' }] }, 'transformations', '/a');
    expect(sheetOnly.rules.map(rule => rule.id)).toEqual(['action-a']);
    // v1's rest ignores the ancestry choice of a rest benefit: rejected as inert.
    expect(() => convertV1Automation({ rest: { passives: [{ id: 'b', label: 'B', ancestryChoice: 'ancestry' }] } }, 'transformations', '/a'))
      .toThrow(/ancestry choice of a rest benefit/);
  });
});

describe('I6 creation grants', () => {
  it('reverses and applies a v2 creation declaration (RD5 creationGrant) as v1 creation', () => {
    const v2 = { rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', hp: 1, evasion: 2 }] }] } as never;
    expect(creationGrant(v2)).toEqual({ hp: 1, evasion: 2 });
    // v1's `creation` field is read by no live path (task M2c).
    expect(creationGrant({ creation: { stress: 1 } })).toBeUndefined();
    const entries = [{ name: 'Stonekin', features: [{ name: 'Bulk', text: '', automation: v2 }, { name: 'Plain', text: '' }] }] as unknown as CompendiumEntry[];
    const c = emptyCharacter('Stone');
    c.ancestry = 'Stonekin'; c.hp.slots = 6; c.evasion = 10;
    replaceAncestry(entries, c, 'Stonekin', 'Bulk');
    expect([c.hp.slots, c.evasion]).toEqual([7, 12]);
    replaceAncestry(entries, c, 'Stonekin', 'Plain');
    expect([c.hp.slots, c.evasion]).toEqual([6, 10]);
  });
});

/** v1's sheet buttons of Change Shape and Only Skin Deep, and v1's short rest moves (v1 retired, task M2). */
const V1_BUTTONS = ['Change ancestry and choose a feature', 'Choose a different ancestry feature'];
const V1_SHORT_REST_MOVES = ['Tend to Wounds (1d4+Tier HP)', 'Clear Stress (1d4+Tier)', 'Repair Armor (1d4+Tier Armor Slots)',
  'Prepare (alone): gain 1 Hope', 'Prepare (with others): gain 2 Hope', 'Change Shape: Change ancestry and choose a feature',
  'Only Skin Deep: Choose a different ancestry feature'];

describe('I6 sheet action parity', () => {
  it.each([
    ['Human', 'High Stamina', 'Giant', 'Endurance'],
    ['Giant', 'Endurance', 'Simiah', 'Nimble'],
    ['Simiah', 'Nimble', 'Elf', 'Celestial Trance'],
    ['Elf / Giant', 'Quick Reactions', 'Human', 'Adaptability'],
  ] as const)('Change Shape from %s (%s) to %s (%s) offers, reports and leaves what v1 does', async (from, kept, ancestry, feature) => {
    // v1's creation readers are retired (task M2c): the reference sheet runs v1's `replaceAncestry` over the live ancestries, whose
    // creation declarations RD5 checks equal to v1's (rd5-creation.test.ts).
    const one = shifter(live, from, kept);
    const two = shifter(live, from, kept);
    const line = v1Sheet(one, ancestry, feature, live);
    const run = await runSheet(two, 'Change Shape', 'action-change-ancestry', [[ancestry], [feature]]);
    expect(run.result.status).toBe('completed');
    // v1's dialog: every served ancestry, then the features of the chosen one.
    expect(run.requests.map(request => request.prompt)).toEqual(['Ancestry', 'Retained ancestry feature']);
    expect(run.requests[0].options.map(option => option.id)).toEqual(v1.ancestries.map(entry => entry.name));
    expect(run.requests[1].options.map(option => option.id)).toEqual(ancestryFeatureChoices(v1.ancestries, ancestry).map(f => f.name));
    expect(run.lines).toEqual([line]);
    expect(run.batch!.operations).toEqual([{ type: 'replaceAncestry', source: run.batch!.source.key, ancestry, feature,
      from: { ancestry: from, feature: kept } }, { type: 'report', source: run.batch!.source.key, text: line }]);
    applyBatch(two, run.batch!);
    expect(outcome(two)).toEqual(outcome(one));
  });

  it('Only Skin Deep offers the other features of the current ancestry and keeps the chosen one', async () => {
    // v1's reference sheet no longer reads Shell's v1 threshold modifier; v1 raised both thresholds by 1, as v2 does.
    for (const [ancestry, kept, feature, thresholds] of [['Galapa', 'Retract', 'Shell', { major: 2, severe: 3 }],
      ['Elf / Giant', 'Quick Reactions', 'Reach', {}]] as const) {
      const one = shifter(v1, ancestry, kept);
      const two = shifter(live, ancestry, kept);
      const run = await runSheet(two, 'Only Skin Deep', 'action-change-feature', [[feature]]);
      expect(run.requests.map(request => request.options.map(option => option.id)))
        .toEqual([ancestryFeatureChoices(v1.ancestries, ancestry).map(f => f.name).filter(name => name !== kept)]);
      expect(run.lines).toEqual([v1Sheet(one, ancestry, feature)]);
      applyBatch(two, run.batch!);
      expect(outcome(two)).toEqual({ ...outcome(one), stats: { ...outcome(one).stats, ...thresholds } });
    }
  });

  it('ends the effects of a feature the character no longer keeps, as v1', async () => {
    const two = shifter(live, 'Galapa', 'Retract');
    two.effects.push({ id: 'retract', key: 'Retracted', name: 'Retracted', kind: 'buff', stacking: 'replaceKey', until: 'rest', source: 'Retract' } as never);
    const run = await runSheet(two, 'Change Shape', 'action-change-ancestry', [['Elf'], ['Quick Reactions']]);
    applyBatch(two, run.batch!);
    expect(two.effects).toEqual([]);
    expect([two.ancestry, two.ancestryFeature]).toEqual(['Elf', 'Quick Reactions']);
  });

  it('refuses a choice the catalog does not offer and needs the catalog', async () => {
    const c = shifter(live, 'Human', 'High Stamina');
    const unknown = await runSheet(c, 'Change Shape', 'action-change-ancestry', [['Nowhere'], ['Wings']]);
    expect(unknown.result.status).toBe('failed');
    const cancelled = await runSheet(c, 'Change Shape', 'action-change-ancestry', [['Elf'], CANCELLED]);
    expect(cancelled.result.status).toBe('cancelled');
    const { sources } = sheetSources(c);
    const source = sources.find(item => item.name === 'Change Shape')!;
    const noCatalog = await runRule({ ...sheetContext(c, { sources }), interactions: { choose: () => ['Elf'] } }, source, 'action-change-ancestry');
    expect(noCatalog.status).toBe('failed');
    expect(JSON.stringify(noCatalog)).toContain('The ancestry catalog is not available here');
  });

  it('offers the sheet button whatever the rest timing, as v1', () => {
    const two = shifter(live, 'Human', 'High Stamina');
    const v2Buttons = sheetSources(two).sources.filter(source => source.name === 'Change Shape' || source.name === 'Only Skin Deep')
      .flatMap(source => source.automation.rules.filter(rule => rule.trigger.type === 'action' && (rule.trigger.timing ?? 'action') === 'action').map(rule => rule.label));
    expect(v2Buttons).toEqual(V1_BUTTONS);
  });
});

describe('I6 rest parity', () => {
  /**
   * The rest dialog's questions for a move (J5's `v2RestQuestions`), answered one after the other from `picks`: each question is read
   * with the answers before it, so the features asked follow the chosen ancestry.
   */
  function choices(c: CharacterSheet, id: string, picks: string[][]): RestAnswers {
    const entry = v2RestRule(c, id.slice(4))!;
    const answers: RestAnswers = {};
    for (const question of v2RestQuestions(c, entry, {}, live.ancestries)) {
      const asked = v2RestQuestions(c, entry, answers, live.ancestries).find(item => item.as === question.as)!;
      const answer = picks.shift()!;
      expect(answer.every(id => asked.options.some(option => option.id === id)), `${asked.prompt}: ${answer}`).toBe(true);
      answers[asked.as] = answer;
    }
    return answers;
  }

  it('Change Shape then Only Skin Deep in one rest leaves what v1\'s rest leaves', () => {
    const one = shifter(v1, 'Human', 'High Stamina');
    const two = shifter(live, 'Human', 'High Stamina');
    const v2Moves = availableMoves(two, 'short');
    expect(v2Moves.map(move => move.label)).toEqual(V1_SHORT_REST_MOVES);
    const change = v2Moves.find(move => move.label.startsWith('Change Shape'))!;
    const skin = v2Moves.find(move => move.label.startsWith('Only Skin Deep'))!;
    // v1's rest ran replaceAncestry for each pick ("Change Shape: Giant - Endurance", then Only Skin Deep's Reach).
    replaceAncestry(v1.ancestries, one, 'Giant', 'Endurance');
    replaceAncestry(v1.ancestries, one, 'Giant', 'Reach');
    // The dialog asks Only Skin Deep's choice on the sheet Change Shape leaves (Giant's features but Endurance).
    const first = choices(two, change.id, [['Giant'], ['Endurance']]);
    const after = structuredClone(two);
    replaceAncestry(live.ancestries, after, 'Giant', 'Endurance');
    const entry = v2RestRule(after, skin.id.slice(4))!;
    expect(v2RestQuestions(after, entry, {}, live.ancestries)[0].options.map(option => option.id)).toEqual(['Reach']);
    // Change Shape asks the features of the ancestry its first answer chose.
    const asked = v2RestQuestions(two, v2RestRule(two, change.id.slice(4))!, { ancestry: ['Galapa'] }, live.ancestries);
    expect(asked.map(question => question.options.map(option => option.id))).toEqual([live.ancestries.map(entry => entry.name), ['Shell', 'Retract']]);
    const second = choices(after, skin.id, [['Reach']]);
    const v2Result = resolveRest(two, 'short', [{ move: change.id, choices: first }, { move: skin.id, choices: second }],
      { ancestries: live.ancestries }, () => 1);
    expect(outcome(two)).toEqual(outcome(one));
    expect(v2Result.lines).toContain('Change Shape: Change ancestry and choose a feature: Used a downtime move: Giant - Endurance');
    expect(v2Result.lines).toContain('Only Skin Deep: Choose a different ancestry feature: Used a downtime move: Giant - Reach');
    // Such a rest is committed through the host's rest request, which refuses it visibly where the host's save check would.
    expect(restChangesAncestry(shifter(live, 'Human', 'High Stamina'), two)).toBe(true);
    expect(restChangesAncestry(two, structuredClone(two))).toBe(false);
  });

  it('refuses a move without its choices and a choice the move does not offer, leaving the sheet as v1 does', () => {
    const two = shifter(live, 'Human', 'High Stamina');
    const before = structuredClone(two);
    const skin = availableMoves(two, 'short').find(move => move.label.startsWith('Only Skin Deep'))!;
    // J5's rest refuses an unanswered or unavailable choice with its own message.
    expect(() => resolveRest(two, 'short', [{ move: skin.id }], { ancestries: live.ancestries }))
      .toThrow('Retained ancestry feature: choose 1 distinct available option');
    expect(() => resolveRest(two, 'short', [{ move: skin.id, choices: { feature: ['High Stamina'] } }], { ancestries: live.ancestries }))
      .toThrow('Retained ancestry feature: choose 1 distinct available option');
    // Without the ancestry catalog the replacement cannot run, visibly.
    expect(() => resolveRest(two, 'short', [{ move: skin.id, choices: { feature: ['Adaptability'] } }])).toThrow('ancestry catalog');
    expect(two).toEqual(before);
  });
});

describe('I6 host batches', () => {
  it('pins the batches and the sheets v1 leaves for the host', async () => {
    const scenarios: unknown[] = [];
    for (const [name, from, kept, rule, answers, testing] of [
      ['Change Shape: Human to Giant (HP and Stress grants)', 'Human', 'High Stamina', 'action-change-ancestry', [['Giant'], ['Endurance']], false],
      ['Change Shape: Giant to Simiah (Evasion grant), testing build', 'Giant', 'Endurance', 'action-change-ancestry', [['Simiah'], ['Nimble']], true],
      ['Change Shape: a mixed ancestry to Galapa', 'Elf / Giant', 'Reach', 'action-change-ancestry', [['Galapa'], ['Retract']], false],
      ['Only Skin Deep: Galapa keeps Shell, Retract ends', 'Galapa', 'Retract', 'action-change-feature', [['Shell']], false],
    ] as const) {
      const c = shifter(live, from, kept);
      if (testing) c.testingBuild = { ancestry: from, ancestryFeature: kept } as CharacterSheet['testingBuild'];
      c.effects.push({ id: 'held', name: 'Held', kind: 'buff', until: 'rest', source: kept, modifiers: [] } as never);
      const start = structuredClone(c);
      const run = await runSheet(c, rule === 'action-change-ancestry' ? 'Change Shape' : 'Only Skin Deep', rule, answers.map(answer => [...answer]));
      // v1's replaceAncestry alone: the host then gives a new v2 row its instance ID (AncestryReplacementTest checks it).
      const expected = structuredClone(start);
      for (const op of run.batch!.operations.filter(item => item.type === 'replaceAncestry'))
        replaceAncestry(live.ancestries, expected, op.ancestry as string, op.feature as string);
      scenarios.push({ name, start, request: run.batch, expected: { ancestry: expected.ancestry, ancestryFeature: expected.ancestryFeature,
        heritage: expected.heritage, hp: expected.hp, stress: expected.stress, evasion: expected.evasion, effects: expected.effects,
        ...expected.testingBuild && { testingBuild: expected.testingBuild } } });
    }
    if (process.env.UPDATE_I6_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

// ---- reuse: a differently named source with other values ----

describe('I6 reuse', () => {
  it('"Mask of Many Faces" (an item) wears the first feature of any other served ancestry', async () => {
    const mask: Automation = { rules: [{ id: 'wear', label: 'Wear another face', trigger: { type: 'action' }, steps: [
      { type: 'choose', prompt: 'Face', as: 'face', min: 1, max: 1, optionsFrom: { collection: { expr: 'ancestries()' }, item: 'name',
        id: { expr: 'locals.name' }, label: { expr: 'locals.name' }, condition: { expr: 'locals.name != character.ancestry' } } },
      { type: 'replaceAncestry', ancestry: { expr: 'coalesce(first(results.face), "")' },
        feature: { expr: 'coalesce(first(ancestryFeatures(coalesce(first(results.face), ""))), "")' } },
    ] }] };
    const c = emptyCharacter('Masked');
    c.ancestry = 'Human';
    c.hp.slots = 6; c.stress.slots = 6;
    replaceAncestry(live.ancestries, c, 'Human');
    c.inventory.push({ name: 'Mask of Many Faces', type: 'gear', qty: 1, automation: withTexts(mask, 'Mask of Many Faces') as never } as CharacterSheet['inventory'][number]);
    expect(syncAutomationState(c)).toBeUndefined();
    const run = await runSheet(c, 'Mask of Many Faces', 'wear', [['Faerie']]);
    expect(run.requests[0].options.map(option => option.id)).not.toContain('Human');
    expect(run.lines).toEqual(['changed ancestry to Faerie - Luckbender']);
    const expected = structuredClone(c);
    replaceAncestry(v1.ancestries, expected, 'Faerie', 'Luckbender');
    applyBatch(c, run.batch!);
    expect(c.heritage.map(row => row.name)).toEqual(expected.heritage.map(row => row.name));
    expect(c.ancestryFeature).toBe('Luckbender');
  });
});
