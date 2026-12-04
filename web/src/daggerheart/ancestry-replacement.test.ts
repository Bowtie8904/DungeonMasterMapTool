// A transformation that swaps the ancestry and keeps one of its features: `choose` steps over the ancestry catalog collections
// (`ancestries()`, `ancestryFeatures()`) and the core-owned `replaceAncestry` step, as a sheet action and a downtime move. The test
// transformation "Test Ancestry Swap" declares both ("Test Swap Ancestry" and "Test Swap Feature"); the test ancestries hold a creation
// HP grant ("Test Ancestry"), a thresholds and an Evasion feature ("Test Guarded Ancestry"). The tests run the automation runtime and
// rest and compare the choices offered, the report lines and the sheet each leaves with the rules' own `replaceAncestry` on the same
// character. The host batches pinned in `i6-ancestry-batches.json` (replayed by `AncestryReplacementTest` against the shipped
// ancestries) are checked for the shape the runtime builds. A reuse fixture (an item) reuses the primitives with other values.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { testEntry, testRulesData } from '../test-support/test-catalogs';
import { buildRequestBatch } from './automation/batch';
import { sheetContext, sheetSources } from './automation/dispatch';
import { CANCELLED, runRule, type ChoiceRequest } from '../automation/runtime';
import type { Automation, Rule } from '../automation/schema';
import { commitRuns, type CommitRequest } from './automation/surfaces';
import { ancestryFeatureNames, readsAncestryCatalog } from './ancestry-catalog';
import { syncAutomationState } from './automation-state';
import type { CompendiumEntry } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { derivedStats, syncResources } from './engine';
import { availableMoves, resolveRest, restChangesAncestry } from './rest';
import { restQuestions, findRestRule, type RestAnswers } from './rest-rules';
import { creationGrant } from './creation-declarations';
import { ancestryFeatureChoices, replaceAncestry, replacesAncestry, setTransformation } from './rules';
import { sharedText } from './text-catalog';
import { withTexts } from '../test-support/automation-texts';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/i6-ancestry-batches.json', import.meta.url));
const data = testRulesData();
const SWAP = testEntry<CompendiumEntry>('transformations', 'test-ancestry-swap-transformation');
const [CHANGE, KEEP] = SWAP.features!.map(feature => feature.name);
const rulesOf = (feature: string) => (SWAP.features!.find(item => item.name === feature)!.automation as unknown as Automation).rules;
const ancestry = (id: string) => testEntry<CompendiumEntry>('ancestries', id);
/** Test Ancestry: its first feature grants a Hit Point at creation. */
const STURDY = ancestry('test-ancestry');
/** Test Other Ancestry: an action feature and a plain one. */
const OTHER = ancestry('test-other-ancestry');
/** Test Guarded Ancestry: a thresholds feature and an Evasion creation grant. */
const GUARDED = ancestry('test-guarded-ancestry');
const names = (entry: CompendiumEntry) => entry.features!.map(feature => feature.name);
const MIXED = `${STURDY.name} / ${GUARDED.name}`;

/** The report line the rule declares, filled with the choice. */
function reportLine(feature: string, ancestryName: string, kept: string): string {
  const step = rulesOf(feature)[0].steps.find(item => item.type === 'report') as { text: string };
  return step.text.replace('{ancestry}', ancestryName).replace('{feature}', kept);
}

/** A character holding the swapping transformation, of `ancestryName` keeping `feature`. */
function shifter(ancestryName: string, feature: string): CharacterSheet {
  const c = emptyCharacter('Shifter');
  c.className = 'Test Class';
  c.ancestry = ancestryName;
  c.hp.slots = 6; c.hp.on = 2;
  c.stress.slots = 6; c.stress.on = 1;
  c.evasion = 10;
  setTransformation(data, c, SWAP.name, feature);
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

async function runSheet(c: CharacterSheet, feature: string, rule: string, answers: Answers, ancestries: CompendiumEntry[] = data.ancestries) {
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
  const request: CommitRequest = { actor: 'self', sources, label: found.label ?? feature, runs };
  const batch = buildRequestBatch(request, { self: 'ACTOR' });
  delete batch.requestId;
  return { result, requests, lines: runs[0].report.lines, batch };
}

/** The expected result of the sheet action: `replaceAncestry` of the choice, and its report line. */
function expectedSheet(c: CharacterSheet, feature: string, ancestryName: string, kept: string): string {
  replaceAncestry(data.ancestries, c, ancestryName, kept);
  return reportLine(feature, c.ancestry, c.ancestryFeature!);
}

/** The host's part of a committed batch, performed with `replaceAncestry` (AncestryReplacement mirrors this on the host). */
function applyBatch(c: CharacterSheet, batch: { operations: Array<Record<string, unknown>> }): void {
  for (const op of batch.operations.filter(item => item.type === 'replaceAncestry'))
    replaceAncestry(data.ancestries, c, op.ancestry as string, op.feature as string);
  // The host assigns the new rows their instance IDs (assignMissingInstanceIds), as the browser does on load.
  expect(syncAutomationState(c)).toBeUndefined();
}

describe('the ancestry swapping entry', () => {
  it('holds a sheet action and a downtime move per choice, recognised as keeping one feature', () => {
    for (const feature of SWAP.features!) {
      const rules = (feature.automation as unknown as Automation).rules;
      expect(rules.map(rule => [rule.id, rule.trigger.type === 'action' && (rule.trigger.timing ?? 'action')])).toEqual([
        [rules[0].id, 'action'], [`${rules[0].id}-downtime`, 'downtime']]);
      expect(rules[0].steps).toEqual(rules[1].steps);
      expect(rules.every(rule => readsAncestryCatalog(rule) && rule.presentation?.explicitReport)).toBe(true);
      expect(replacesAncestry(feature.automation)).toBe(true);
    }
    // setTransformation keeps one ancestry feature from the start.
    expect(() => shifter(STURDY.name, '')).toThrow();
  });

  it('lists the features a character may keep as ancestryFeatureChoices', () => {
    const all = data.ancestries.map(entry => entry.name);
    for (const name of [...all, MIXED, `${OTHER.name} / ${STURDY.name}`, 'Unknown', `${OTHER.name} / Unknown`])
      expect(ancestryFeatureNames(data.ancestries, name), name).toEqual(ancestryFeatureChoices(data.ancestries, name).map(f => f.name));
  });
});

describe('creation grants', () => {
  it('reverses and applies a v2 creation declaration (creationGrant)', () => {
    const v2 = { rules: [{ id: 'creation', trigger: { type: 'passive' }, steps: [{ type: 'creation', hp: 1, evasion: 2 }] }] } as never;
    expect(creationGrant(v2)).toEqual({ hp: 1, evasion: 2 });
    const entries = [{ name: 'Stonekin', features: [{ name: 'Bulk', text: '', automation: v2 }, { name: 'Plain', text: '' }] }] as unknown as CompendiumEntry[];
    const c = emptyCharacter('Stone');
    c.ancestry = 'Stonekin'; c.hp.slots = 6; c.evasion = 10;
    replaceAncestry(entries, c, 'Stonekin', 'Bulk');
    expect([c.hp.slots, c.evasion]).toEqual([7, 12]);
    replaceAncestry(entries, c, 'Stonekin', 'Plain');
    expect([c.hp.slots, c.evasion]).toEqual([6, 10]);
  });
});

/** The sheet actions of the two features: their rules of the default timing. */
const sheetActions = (c: CharacterSheet) => sheetSources(c).sources.filter(source => source.name === CHANGE || source.name === KEEP)
  .flatMap(source => source.automation.rules.filter(rule => rule.trigger.type === 'action' && (rule.trigger.timing ?? 'action') === 'action'));
const changeRule = () => rulesOf(CHANGE)[0];
const keepRule = () => rulesOf(KEEP)[0];
const prompts = (rule: Rule) => rule.steps.filter(step => step.type === 'choose').map(step => (step as { prompt: string }).prompt);

describe('the sheet actions', () => {
  it.each([
    ['an HP grant to an Evasion grant', STURDY.name, names(STURDY)[0], GUARDED.name, names(GUARDED)[1]],
    ['an Evasion grant to an HP grant', GUARDED.name, names(GUARDED)[1], STURDY.name, names(STURDY)[0]],
    ['a plain feature to an action feature', STURDY.name, names(STURDY)[1], OTHER.name, names(OTHER)[0]],
    ['a mixed ancestry to a single one', MIXED, names(GUARDED)[1], OTHER.name, names(OTHER)[1]],
  ] as const)('swapping %s offers, reports and leaves what replaceAncestry does', async (_name, from, kept, target, feature) => {
    const one = shifter(from, kept);
    const two = shifter(from, kept);
    const line = expectedSheet(one, CHANGE, target, feature);
    const run = await runSheet(two, CHANGE, changeRule().id, [[target], [feature]]);
    expect(run.result.status).toBe('completed');
    // Every served ancestry, then the features of the chosen one.
    expect(run.requests.map(request => request.prompt)).toEqual(prompts(changeRule()));
    expect(run.requests[0].options.map(option => option.id)).toEqual(data.ancestries.map(entry => entry.name));
    expect(run.requests[1].options.map(option => option.id)).toEqual(ancestryFeatureChoices(data.ancestries, target).map(f => f.name));
    expect(run.lines).toEqual([line]);
    expect(run.batch!.operations).toEqual([{ type: 'replaceAncestry', source: run.batch!.source.key, ancestry: target, feature,
      from: { ancestry: from, feature: kept } }, { type: 'report', source: run.batch!.source.key, text: line }]);
    applyBatch(two, run.batch!);
    expect(outcome(two)).toEqual(outcome(one));
  });

  it('keeping another feature offers the other features of the current ancestry and keeps the chosen one', async () => {
    // Test Hard Shell raises both thresholds by the value it declares.
    const [shell, guard] = names(GUARDED);
    const shellBonus = (GUARDED.features![0].automation as unknown as Automation).rules[0].steps[0] as unknown as { value: number };
    for (const [from, kept, feature, thresholds] of [[GUARDED.name, guard, shell, { major: shellBonus.value, severe: shellBonus.value }],
      [MIXED, names(STURDY)[0], guard, {}]] as const) {
      const one = shifter(from, kept);
      const two = shifter(from, kept);
      const run = await runSheet(two, KEEP, keepRule().id, [[feature]]);
      expect(run.requests.map(request => request.options.map(option => option.id)))
        .toEqual([ancestryFeatureChoices(data.ancestries, from).map(f => f.name).filter(name => name !== kept)]);
      expect(run.lines).toEqual([expectedSheet(one, KEEP, from, feature)]);
      applyBatch(two, run.batch!);
      // The kept feature's passive applies on the sheet that synced its automation (replaceAncestry alone leaves the rows).
      const stats = outcome(one).stats;
      expect(outcome(two)).toEqual({ ...outcome(one), stats: { ...stats, ...'major' in thresholds && {
        major: stats.major + thresholds.major, severe: stats.severe + thresholds.severe } } });
    }
  });

  it('ends the effects of a feature the character no longer keeps', async () => {
    const [shell] = names(GUARDED);
    const two = shifter(GUARDED.name, shell);
    two.effects.push({ id: 'shell', key: 'Shelled', name: 'Shelled', kind: 'buff', stacking: 'replaceKey', until: 'rest', source: shell } as never);
    const run = await runSheet(two, CHANGE, changeRule().id, [[OTHER.name], [names(OTHER)[0]]]);
    applyBatch(two, run.batch!);
    expect(two.effects).toEqual([]);
    expect([two.ancestry, two.ancestryFeature]).toEqual([OTHER.name, names(OTHER)[0]]);
  });

  it('refuses a choice the catalog does not offer and needs the catalog', async () => {
    const c = shifter(STURDY.name, names(STURDY)[0]);
    const unknown = await runSheet(c, CHANGE, changeRule().id, [['Nowhere'], ['Wings']]);
    expect(unknown.result.status).toBe('failed');
    const cancelled = await runSheet(c, CHANGE, changeRule().id, [[OTHER.name], CANCELLED]);
    expect(cancelled.result.status).toBe('cancelled');
    const { sources } = sheetSources(c);
    const source = sources.find(item => item.name === CHANGE)!;
    const noCatalog = await runRule({ ...sheetContext(c, { sources }), interactions: { choose: () => [OTHER.name] } }, source, changeRule().id);
    expect(noCatalog.status).toBe('failed');
    expect(JSON.stringify(noCatalog)).toContain('ancestry catalog');
  });

  it('offers the sheet button whatever the rest timing', () => {
    const two = shifter(STURDY.name, names(STURDY)[0]);
    expect(sheetActions(two).map(rule => rule.label)).toEqual([changeRule().label, keepRule().label]);
  });
});

describe('the rest moves', () => {
  /**
   * The rest dialog's questions for a move (`restQuestions`), answered one after the other from `picks`: each question is read
   * with the answers before it, so the features asked follow the chosen ancestry.
   */
  function choices(c: CharacterSheet, id: string, picks: string[][]): RestAnswers {
    const entry = findRestRule(c, id.slice(4))!;
    const answers: RestAnswers = {};
    for (const question of restQuestions(c, entry, {}, data.ancestries)) {
      const asked = restQuestions(c, entry, answers, data.ancestries).find(item => item.as === question.as)!;
      const answer = picks.shift()!;
      expect(answer.every(id => asked.options.some(option => option.id === id)), `${asked.prompt}: ${answer}`).toBe(true);
      answers[asked.as] = answer;
    }
    return answers;
  }

  it('swapping the ancestry then keeping another feature in one rest leaves what replaceAncestry leaves', () => {
    const [sturdy] = names(STURDY);
    const [shell, guard] = names(GUARDED);
    const one = shifter(STURDY.name, sturdy);
    const two = shifter(STURDY.name, sturdy);
    const moves = availableMoves(two, 'short');
    // The core moves, then the two downtime moves of the transformation, labelled "<feature>: <button>".
    expect(moves.filter(move => move.id.startsWith('act:')).map(move => move.label))
      .toEqual([`${CHANGE}: ${changeRule().texts!.button}`, `${KEEP}: ${keepRule().texts!.button}`]);
    const change = moves.find(move => move.label.startsWith(CHANGE))!;
    const keep = moves.find(move => move.label.startsWith(KEEP))!;
    // The expected sheet: replaceAncestry for each pick.
    replaceAncestry(data.ancestries, one, GUARDED.name, guard);
    replaceAncestry(data.ancestries, one, GUARDED.name, shell);
    // The dialog asks the second move's choice on the sheet the first leaves (the new ancestry's features but the kept one).
    const first = choices(two, change.id, [[GUARDED.name], [guard]]);
    const after = structuredClone(two);
    replaceAncestry(data.ancestries, after, GUARDED.name, guard);
    const entry = findRestRule(after, keep.id.slice(4))!;
    expect(restQuestions(after, entry, {}, data.ancestries)[0].options.map(option => option.id)).toEqual([shell]);
    // The ancestry move asks the features of the ancestry its first answer chose.
    const asked = restQuestions(two, findRestRule(two, change.id.slice(4))!, { ancestry: [OTHER.name] }, data.ancestries);
    expect(asked.map(question => question.options.map(option => option.id))).toEqual([data.ancestries.map(item => item.name), names(OTHER)]);
    const second = choices(after, keep.id, [[shell]]);
    const result = resolveRest(two, 'short', [{ move: change.id, choices: first }, { move: keep.id, choices: second }],
      { ancestries: data.ancestries }, () => 1);
    expect(outcome(two)).toEqual(outcome(one));
    const restLine = (feature: string, rule: Rule, line: string) =>
      sharedText('rest.ruleLine', { title: sharedText('rest.ruleTitle', { source: feature, label: rule.label }), lines: line });
    expect(result.lines).toContain(restLine(CHANGE, changeRule(), reportLine(CHANGE, GUARDED.name, guard)));
    expect(result.lines).toContain(restLine(KEEP, keepRule(), reportLine(KEEP, GUARDED.name, shell)));
    // Such a rest is committed through the host's rest request, which refuses it visibly where the host's save check would.
    expect(restChangesAncestry(shifter(STURDY.name, sturdy), two)).toBe(true);
    expect(restChangesAncestry(two, structuredClone(two))).toBe(false);
  });

  it('refuses a move without its choices and a choice the move does not offer, leaving the sheet unchanged', () => {
    const [sturdy, plain] = names(STURDY);
    const two = shifter(STURDY.name, sturdy);
    const before = structuredClone(two);
    const keep = availableMoves(two, 'short').find(move => move.label.startsWith(KEEP))!;
    const [prompt] = prompts(keepRule());
    // The rest refuses an unanswered or unavailable choice, naming the question.
    expect(() => resolveRest(two, 'short', [{ move: keep.id }], { ancestries: data.ancestries })).toThrow(prompt);
    expect(() => resolveRest(two, 'short', [{ move: keep.id, choices: { feature: [sturdy] } }], { ancestries: data.ancestries })).toThrow(prompt);
    // Without the ancestry catalog the replacement cannot run, visibly.
    expect(() => resolveRest(two, 'short', [{ move: keep.id, choices: { feature: [plain] } }])).toThrow('ancestry catalog');
    expect(two).toEqual(before);
  });
});

describe('host batches', () => {
  // The pinned batches (`i6-ancestry-batches.json`) are replayed by the host tests against the shipped ancestries, so they keep their
  // values; this checks that they have the shape the runtime builds today: the request fields, the operations and their fields.
  const shape = (request: Record<string, unknown>) => ({
    fields: Object.keys(request).sort(), rule: request.rule, sourceKey: /^heritage-\d+$/.test((request.source as { key: string }).key),
    operations: (request.operations as Array<Record<string, unknown>>).map(op => [op.type, Object.keys(op).sort(),
      op.from && Object.keys(op.from as object).sort()]),
  });

  it('pins batches of the shape the runtime builds', async () => {
    const pinned = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Array<{ request: Record<string, unknown> }>;
    const [sturdy] = names(STURDY);
    const [shell, guard] = names(GUARDED);
    const changed = await runSheet(shifter(STURDY.name, sturdy), CHANGE, changeRule().id, [[GUARDED.name], [guard]]);
    const kept = await runSheet(shifter(GUARDED.name, guard), KEEP, keepRule().id, [[shell]]);
    const built = { [changeRule().id]: shape(changed.batch as never), [keepRule().id]: shape(kept.batch as never) };
    expect(pinned.length).toBeGreaterThan(0);
    for (const scenario of pinned) expect(shape(scenario.request)).toEqual(built[scenario.request.rule as string]);
  });
});

// ---- reuse: a differently named source with other values ----

describe('reuse', () => {
  it('an item wears the first feature of any other served ancestry', async () => {
    const mask: Automation = { rules: [{ id: 'wear', label: 'Wear another face', trigger: { type: 'action' }, steps: [
      { type: 'choose', prompt: 'Face', as: 'face', min: 1, max: 1, optionsFrom: { collection: { expr: 'ancestries()' }, item: 'name',
        id: { expr: 'locals.name' }, label: { expr: 'locals.name' }, condition: { expr: 'locals.name != character.ancestry' } } },
      { type: 'replaceAncestry', ancestry: { expr: 'coalesce(first(results.face), "")' },
        feature: { expr: 'coalesce(first(ancestryFeatures(coalesce(first(results.face), ""))), "")' } },
    ] }] };
    const c = emptyCharacter('Masked');
    c.ancestry = STURDY.name;
    c.hp.slots = 6; c.stress.slots = 6;
    replaceAncestry(data.ancestries, c, STURDY.name);
    c.inventory.push({ name: 'Test Face Mask', type: 'gear', qty: 1, automation: withTexts(mask, 'Test Face Mask') as never } as CharacterSheet['inventory'][number]);
    expect(syncAutomationState(c)).toBeUndefined();
    const run = await runSheet(c, 'Test Face Mask', 'wear', [[OTHER.name]]);
    expect(run.requests[0].options.map(option => option.id)).not.toContain(STURDY.name);
    const [first] = names(OTHER);
    expect(run.lines).toEqual([sharedText('report.ancestry', { ancestry: OTHER.name, feature: first })]);
    const expected = structuredClone(c);
    replaceAncestry(data.ancestries, expected, OTHER.name, first);
    applyBatch(c, run.batch!);
    expect(c.heritage.map(row => row.name)).toEqual(expected.heritage.map(row => row.name));
    expect(c.ancestryFeature).toBe(first);
  });
});
