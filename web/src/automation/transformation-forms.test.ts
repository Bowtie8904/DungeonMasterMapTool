// Transformation forms: `form` declarations, `formWaiver` declarations and `transform` steps; the composed effect carries
// `weapon`, `features` and `transformation`. The forms are the test class "Test Shapechange Class"'s family (its "Test Shapechange" and
// "Test Evolution" features, group `test-shape`, label "Test Shape"); the test items "Test Catalog Form Cloak" (a fixed form of the
// class catalog for the scene) and "Test Form Waiver Charm" (a waiver) use the same family. The tests check the effect, the sheet it
// leaves (derived stats, weapon, features, spellcasting, the last-HP drop; a snapshot), costs, waivers, blockers and report lines. The
// batches the runtime builds are pinned in `transformation-forms-batches.json` (the host applies a form batch built from the same test class in
// `AutomationBatchTransformTest`). A reuse fixture ("Elemental Form") shows a differently named family using the same steps with its
// own label, forms, waiver and damage rules.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { sharedText } from '../daggerheart/text-catalog';
import { notEnoughTrackText, trackCountText } from '../daggerheart/texts';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../daggerheart/automation-state';
import type { CompendiumEntry } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet, type Feature, type InventoryItem } from '../daggerheart/data';
import { canCastDomain, catalogFormSteps, domainCastBlocker, type BeastformChoice } from '../daggerheart/druid';
import { activeFeatures, activeWeapons, derivedStats, hasFeature, syncDerived, syncEffectDependencies, traitTotal, transformationLabel, type ActiveEffect } from '../daggerheart/engine';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { CANCELLED, runRule, type Operation, type RuntimeContext } from './runtime';
import type { Automation, Effect, FormStep, Step } from './schema';
import { actionReport, commitRuns, ruleBlocker, ruleCost } from '../daggerheart/automation/surfaces';
import { composeForm, type TransformChoice, type TransformRequest } from './transform';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';
import { testCatalog, testEntry } from '../test-support/test-catalogs';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/transformation-forms-batches.json', import.meta.url));

const CLASS = testEntry<CompendiumEntry>('classes', 'test-shapechange-class');
const [SHAPE, EVOLUTION] = CLASS.features!.map(feature => ({ name: feature.name, automation: feature.automation as unknown as Automation }));
const shapeRule = () => SHAPE.automation.rules.find(rule => rule.id === 'action-use')!;
const transformStep = () => shapeRule().steps.find(step => step.type === 'transform') as Extract<Step, { type: 'transform' }>;
/** The family's label ("Test Shape"), as the `transform` step declares it. */
const LABEL = transformStep().label;
/** The family's forms, as the class feature declares them. */
const forms = SHAPE.automation.rules.find(rule => rule.id === 'forms')!.steps as FormStep[];
const form = (name: string) => forms.find(item => item.name === name)!;
const SWIFT = 'Test Swift Form';
const HUNTER = 'Test Hunter Form';
const WINGED = 'Test Winged Form';

type ItemId = 'test-catalog-form-item' | 'test-form-waiver-item';
const itemEntry = (id: ItemId) => testEntry<CompendiumEntry & { automation: Automation }>('items', id);
const CLOAK = itemEntry('test-catalog-form-item');
const CHARM = itemEntry('test-form-waiver-item');

function item(id: ItemId): InventoryItem {
  const entry = itemEntry(id);
  return { name: entry.name, type: 'gear', qty: 1, automation: entry.automation };
}

/** A character of `level` with the class's two transformation features. */
function shifter(level = 10, inventory: ItemId[] = []): CharacterSheet {
  const c = emptyCharacter('Shifter');
  c.className = CLASS.name;
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 5;
  c.features = [SHAPE, EVOLUTION].map(feature => ({
    source: `Class feature - ${CLASS.name}`, name: feature.name, text: '', automation: structuredClone(feature.automation) } satisfies Feature));
  c.inventory = inventory.map(id => item(id));
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** A character with only the cloak (it transforms any character). */
function wearer(): CharacterSheet {
  const c = emptyCharacter('Wearer');
  c.level = 2;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0;
  c.inventory = [item('test-catalog-form-item')];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** The run's generated cost line ("spent <cost>"). */
const spent = (track: string, amount: number) => sharedText('report.spent', { cost: trackCountText(track, amount) });

function v2(c: CharacterSheet, answer?: TransformChoice | ((request: TransformRequest) => TransformChoice | typeof CANCELLED)) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const requests: TransformRequest[] = [];
  let id = 0;
  const ctx: RuntimeContext = { ...sheetContext(c, { sources, createId: () => `effect-${++id}` }),
    catalogForms: group => catalogFormSteps(testCatalog('classes'), group),
    interactions: { transform: request => {
      requests.push(request);
      return answer === undefined ? CANCELLED : typeof answer === 'function' ? answer(request) : answer;
    } } };
  return { ctx, sources, requests };
}

async function run(c: CharacterSheet, sourceName: string, rule: string, answer?: Parameters<typeof v2>[1]) {
  const { ctx, sources, requests } = v2(c, answer);
  const source = sources.find(item => item.name === sourceName)!;
  const result = await runRule(ctx, source, rule);
  return { ctx, sources, source, result, requests, rule: source.automation.rules.find(item => item.id === rule)! };
}

const applied = (operations: readonly Operation[]) => operations.find(op => op.type === 'applyEffect')!;
/** The track a spend operation spends (its resource names the actor and the track). */
const spentTrack = (op: Operation) => (op.resource as unknown as { resource: { track: string } }).resource.track;
/** The spends of a run: the track, the amount and the values before and after. */
const spends = (operations: readonly Operation[]) => operations.filter(op => op.type === 'spend')
  .map(op => [spentTrack(op), op.amount, op.before, op.after]);

/** The effect instance the host stores for an applyEffect operation (AutomationBatch). */
function stored(op: Operation, source: string, sourceKey: string): ActiveEffect {
  const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
  const instance = { ...definition, id: op.id, until: duration, source, sourceActorId: 'pc-1', sourceKey, params: op.params } as Record<string, unknown>;
  if (instance.weapon) (instance.weapon as Record<string, unknown>).generated = 'effect';
  return instance as unknown as ActiveEffect;
}

/** What the sheet with the stored instance derives. */
function sheetView(c: CharacterSheet) {
  syncDerived(c);
  const stats = derivedStats(c);
  const weapon = activeWeapons(c)[0];
  return { evasion: stats.evasion, major: stats.major, severe: stats.severe, proficiency: stats.proficiency,
    traits: Object.fromEntries(c.traits.map(trait => [trait.name, traitTotal(c, trait.name)])),
    weapon: weapon && { name: weapon.name, trait: weapon.trait, damage: weapon.damage, range: weapon.range, slot: weapon.slot, hands: weapon.hands, damageType: weapon.damageType },
    features: activeFeatures(c).map(feature => feature.name).sort(), canCast: canCastDomain(c), label: transformationLabel(c) };
}

/** The Advantages feature's name and text the form effect grants first. */
const advantagesRow = (advantages: readonly string[]): [string, string] => [`${LABEL} Advantages`, `Gain advantage on: ${advantages.join(', ')}.`];

describe('transformations (a class transformation family)', () => {
  it('offers every form of the family, with the character tier, in the declared order', async () => {
    const { requests, result } = await run(shifter(4), SHAPE.name, 'action-use');
    expect(result.status).toBe('cancelled');
    expect(requests).toHaveLength(1);
    expect(requests[0]).toMatchObject({ prompt: shapeRule().label, label: LABEL, evolution: false, tier: 2 });
    expect(requests[0].forms.map(item => item.name)).toEqual(forms.map(item => item.name));
  });

  it('composes an ordinary form from its declaration', async () => {
    // The transformation pays the step's Stress and adds the form's effect.
    const swift = form(SWIFT);
    const two = shifter();
    const { result, ctx, source, rule } = await run(two, SHAPE.name, 'action-use', { form: SWIFT });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const name = `${LABEL}: ${SWIFT}`;
    expect(effect).toMatchObject({ key: name, name, kind: 'buff', duration: 'manual', stacking: 'replaceKey', group: transformStep().group,
      text: `${SWIFT}. Gain advantage on: ${swift.advantages!.join(', ')}.`,
      ends: swift.features!.flatMap(feature => feature.ends ?? []),
      automation: { rules: [
        { trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: `trait.${swift.trait}`, value: swift.bonus }] },
        { trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'evasion', value: swift.evasion }] }] },
      weapon: { name, trait: swift.trait, damage: swift.damage, damageType: 'phys', range: 'Melee', slot: 'Primary', hands: 2, tier: swift.tier },
      transformation: { label: LABEL } });
    expect(effect.automation!.rules).toHaveLength(2);
    // The form's features follow the Advantages feature, with their names and texts.
    expect(effect.features!.map(feature => [feature.name, feature.text]))
      .toEqual([advantagesRow(swift.advantages!), ...swift.features!.map(feature => [feature.name, feature.text])]);
    expect(spends(result.operations)).toEqual([['stress', transformStep().stress, 0, transformStep().stress]]);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual([spent('stress', transformStep().stress!), `Transformed into ${SWIFT}.`]);
    // The sheet it leaves derives the snapshot's values.
    two.effects.push(stored(op, SHAPE.name, source.key));
    two.stress.on = transformStep().stress!;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
    expect(sheetSources(two).problems).toEqual([]);
  });

  it.each([
    ['evolved', { form: 'Test Greater Evolved Form', base: HUNTER }, `Test Greater Evolved Form (${HUNTER})`, 0],
    ['hybrid', { form: 'Test Hybrid Form', categories: [SWIFT, HUNTER], advantages: ['leap', 'locate', 'attack', 'track'],
      features: ['Test Frail Frame', 'Test Pack Tactics'] }, 'Test Hybrid Form', form('Test Hybrid Form').hybrid!.stress],
  ] as const)('composes the %s form, with its own Stress', async (_kind, parts, shown, own) => {
    const choice = structuredClone(parts) as BeastformChoice;
    const two = shifter();
    const { result, ctx, source, rule } = await run(two, SHAPE.name, 'action-use', choice);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    expect(effect.name).toBe(`${LABEL}: ${shown}`);
    const stress = transformStep().stress! + own;
    expect(spends(result.operations)).toEqual([['stress', stress, 0, stress]]);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual([spent('stress', stress), `Transformed into ${shown}.`]);
    two.effects.push(stored(op, SHAPE.name, source.key));
    two.stress.on = stress;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
  });

  const hybrid = form('Test Hybrid Form').hybrid!;
  it.each([
    [{ form: 'Test Great Form' }, 4, `Choose a ${LABEL} of your tier or lower.`],
    [{ form: 'Test Evolved Form', base: WINGED }, 10, `Choose an ordinary category of tier ${form('Test Evolved Form').evolved!.maxTier} or lower.`],
    [{ form: 'Test Hybrid Form', categories: [SWIFT], advantages: [], features: [] }, 10,
      `Choose ${hybrid.count} different ordinary categories of tier ${hybrid.maxTier} or lower.`],
    [{ form: 'Test Hybrid Form', categories: [SWIFT, HUNTER], advantages: ['sneak'], features: ['Test Swift Step', 'Test Pack Tactics'] }, 10,
      `Choose ${hybrid.advantages} different advantages from the selected categories.`],
    [{ form: 'Test Hybrid Form', categories: [SWIFT, HUNTER], advantages: ['sneak', 'attack', 'leap', 'track'], features: ['Test Swift Step'] }, 10,
      `Choose ${hybrid.features} different features from the selected categories.`],
  ])('refuses %j with its message', async (choice, level, message) => {
    const { result } = await run(shifter(level), SHAPE.name, 'action-use', choice as TransformChoice);
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message }] });
    expect(() => composeForm(forms, choice as TransformChoice, { group: transformStep().group, label: LABEL, tier: Math.ceil(level / 3) }))
      .toThrow(message);
  });

  it('raises the chosen trait with Evolution, paying its Hope and no Stress', async () => {
    const hope = (EVOLUTION.automation.rules[0].steps[0] as { amount: number }).amount;
    const two = shifter();
    const { result, ctx, source, rule, requests } = await run(two, EVOLUTION.name, 'action-use', { form: WINGED, trait: 'Presence' });
    expect(requests[0]).toMatchObject({ prompt: EVOLUTION.automation.rules[0].label, evolution: true });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const effect = applied(result.operations).effect as unknown as Effect;
    expect(effect.automation!.rules.at(-1)).toMatchObject({ trigger: { type: 'passive' }, steps: [{ type: 'modify', stat: 'trait.Presence', value: 1 }] });
    expect(spends(result.operations)).toEqual([['hope', hope, 5, 5 - hope]]);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual([spent('hope', hope), `Transformed into ${WINGED}; Evolution: +1 Presence.`]);
    const missing = await run(shifter(), EVOLUTION.name, 'action-use', { form: WINGED });
    expect(missing.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Choose the trait raised by Evolution.' }] });
  });

  it('waives the transformation Stress for the waiver\'s form, and not for Evolution', async () => {
    const c = shifter(10, ['test-form-waiver-item']);
    const { result, ctx, source, rule } = await run(c, SHAPE.name, 'action-use', { form: SWIFT });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(spends(result.operations)).toEqual([]);
    expect(actionReport(ctx, source, rule, result, { actor: c.name }).lines)
      .toEqual([`${CHARM.name}: no Stress marked for this ${LABEL}.`, `Transformed into ${SWIFT}.`]);
    const other = await run(c, SHAPE.name, 'action-use', { form: HUNTER });
    if (other.result.status !== 'completed') throw new Error('not completed');
    expect(spends(other.result.operations)).toHaveLength(1);
    const evolution = await run(c, EVOLUTION.name, 'action-use', { form: SWIFT, trait: 'Agility' });
    if (evolution.result.status !== 'completed') throw new Error('not completed');
    expect(actionReport(evolution.ctx, evolution.source, evolution.rule, evolution.result, { actor: c.name }).lines)
      .toEqual([spent('hope', 3), `Transformed into ${SWIFT}; Evolution: +1 Agility.`]);
  });

  it('blocks and prices the transformation button (the waiver does not lift the blocker)', async () => {
    // The cost check refuses a Stress past the last slot.
    for (const [stress, blocked] of [[0, null], [5, null], [6, notEnoughTrackText('stress')]] as const) {
      const two = shifter(10, ['test-form-waiver-item']);
      two.stress.on = stress;
      const { ctx, sources } = v2(two);
      const source = sources.find(item => item.name === SHAPE.name)!;
      const rule = source.automation.rules.find(item => item.id === 'action-use')!;
      expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(blocked);
      expect(await ruleCost(ctx, source, rule)).toMatchObject([{ amount: transformStep().stress, pool: { track: 'stress' } }]);
    }
  });

  it('transforms the cloak\'s wearer into the class catalog\'s form for the scene', async () => {
    // The item adds the class catalog's form for the scene.
    const cost = (CLOAK.automation.rules[0].steps[0] as { amount: number }).amount;
    const two = wearer();
    const { result, ctx, source, rule, requests } = await run(two, CLOAK.name, 'action-use');
    expect(requests).toEqual([]);
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const hunter = form(HUNTER);
    expect(effect).toMatchObject({ name: `${LABEL}: ${HUNTER}`, duration: 'scene', group: transformStep().group, transformation: { label: LABEL },
      weapon: { trait: hunter.trait, damage: hunter.damage } });
    expect(effect.features!.map(feature => feature.name)).toEqual([`${LABEL} Advantages`, ...hunter.features!.map(feature => feature.name)]);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual([spent('stress', cost), `Transformed into ${HUNTER} for the scene.`]);
    two.effects.push(stored(op, CLOAK.name, source.key));
    two.stress.on = cost;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
    // Without the class catalog the item cannot transform.
    const { sources } = sheetSources(wearer());
    const cloak = sources.find(item => item.name === CLOAK.name)!;
    const refused = await runRule({ ...sheetContext(wearer(), { sources }), catalogForms: () => [] }, cloak, 'action-use');
    expect(refused).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: `The class catalog has no ${HUNTER} ${LABEL}.` }] });
  });

  it('drops the form at the last Hit Point and blocks domain spells while transformed', async () => {
    const two = shifter();
    const { result, source } = await run(two, SHAPE.name, 'action-use', { form: SWIFT });
    if (result.status !== 'completed') throw new Error('not completed');
    two.effects.push(stored(applied(result.operations), SHAPE.name, source.key));
    expect(canCastDomain(two)).toBe(false);
    expect(domainCastBlocker(two)).toBe(sharedText('sheet.blocked.transformedDomainSpell', { form: LABEL }));
    expect(hasFeature(two, form(SWIFT).features![0].name)).toBe(true);
    two.hp.on = 6;
    syncEffectDependencies(two);
    expect(two.effects).toEqual([]);
    expect(canCastDomain(two)).toBe(true);
  });

  /** The Winged Form's feature with a once-per-rest action, and its counter. */
  const survey = () => form(WINGED).features![0];
  const surveyCounter = () => (survey().automation!.rules[0].steps[0] as { id: string }).id;

  it('keeps a form feature\'s spent uses when the character transforms again, keyed by the feature\'s name', async () => {
    const two = shifter();
    const first = await run(two, SHAPE.name, 'action-use', { form: WINGED });
    if (first.result.status !== 'completed') throw new Error('not completed');
    two.effects.push(stored(applied(first.result.operations), SHAPE.name, first.source.key));
    expect(syncAutomationState(two)).toBeUndefined();
    const view = sheetSources(two);
    const feature = view.sources.find(item => item.name === survey().name)!;
    expect(feature.key).toBe(`effect:${two.effects[0].id}/feature:1`);
    const used = await runRule(sheetContext(two, { sources: view.sources }), feature, feature.automation.rules.find(rule => rule.trigger.type === 'action')!.id);
    if (used.status !== 'completed') throw new Error(JSON.stringify(used));
    two.automationState ??= { version: AUTOMATION_STATE_VERSION, sources: {} };
    two.automationState.sources[feature.key] = used.state.sources[feature.key] as never;
    // Transforming again replaces the form effect: the new effect's feature keeps the spent use.
    two.effects = [];
    const again = await run(two, SHAPE.name, 'action-use', { form: WINGED });
    if (again.result.status !== 'completed') throw new Error('not completed');
    two.effects.push({ ...stored(applied(again.result.operations), SHAPE.name, again.source.key), id: 'effect-again' } as ActiveEffect);
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:effect-again/feature:1'].counters).toEqual(used.state.sources[feature.key].counters);
    expect(two.automationState!.sources[feature.key]).toBeUndefined();
  });

  it('hands a feature\'s saved state only to a form of the family, keeping only the slots the new feature declares', async () => {
    const two = shifter();
    const first = await run(two, SHAPE.name, 'action-use', { form: WINGED });
    if (first.result.status !== 'completed') throw new Error('not completed');
    const effect = stored(applied(first.result.operations), SHAPE.name, first.source.key);
    const surveyFeature = effect.features![1];
    const saved = { source: { kind: 'effectFeature' as const, name: survey().name },
      counters: { [surveyCounter()]: { used: 1, per: 'rest' as const }, stale: { used: 2, per: 'session' as const } } };
    two.automationState = { version: AUTOMATION_STATE_VERSION, sources: { 'effect:gone/feature:1': structuredClone(saved) } };
    // An effect that is not a form, granting a feature of the same name, does not take the record.
    two.effects = [{ id: 'blessing', name: 'Blessing', kind: 'buff', until: 'manual', modifiers: [], features: [structuredClone(surveyFeature)] } as ActiveEffect];
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:blessing/feature:0']).toBeUndefined();
    expect(two.automationState!.sources['effect:gone/feature:1']).toEqual(saved);
    // The form takes it, without the counter the new feature does not declare.
    two.effects = [{ ...effect, id: 'form' } as ActiveEffect];
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:form/feature:1'].counters).toEqual({ [surveyCounter()]: { used: 1, per: 'rest' } });
    expect(two.automationState!.sources['effect:gone/feature:1']).toBeUndefined();
  });

  it('pins the batches of the runtime for the host, with the sheet values the batch leaves', async () => {
    const scenarios = [];
    for (const [name, feature, choice, charm] of [
      [`${SHAPE.name}: ${HUNTER}`, SHAPE.name, { form: HUNTER }, false],
      [`${SHAPE.name}: ${SWIFT} with the waiver marks no Stress`, SHAPE.name, { form: SWIFT }, true],
      [`${EVOLUTION.name}: Test Evolved Form on ${SWIFT}, +1 Finesse`, EVOLUTION.name, { form: 'Test Evolved Form', base: SWIFT, trait: 'Finesse' }, false],
      [`${SHAPE.name}: Test Hybrid Form marks its own Stress`, SHAPE.name, { form: 'Test Hybrid Form', categories: [SWIFT, HUNTER],
        advantages: ['leap', 'locate', 'attack', 'track'], features: ['Test Swift Step', 'Test Pack Tactics'] }, false],
    ] as const) {
      const two = shifter(10, charm ? ['test-form-waiver-item'] : []);
      const { result, ctx, sources, source, rule } = await run(two, feature, 'action-use', structuredClone(choice) as TransformChoice);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const runs = commitRuns(ctx, sources, source, rule, result, { actor: two.name });
      const request = buildRequestBatch({ actor: 'self', sources, label: feature, runs }, { self: 'ACTOR' });
      delete request.requestId;
      // The tracks after the spends and the name of the form effect the batch applies.
      const after = (track: string, before: number) => result.operations.filter(op => op.type === 'spend' && spentTrack(op) === track)
        .reduce((_value, op) => op.after as number, before);
      const effectName = (applied(result.operations).effect as unknown as Effect).name;
      const expected = { stressOn: after('stress', two.stress.on), hopeOn: after('hope', two.hope.on), effectName };
      scenarios.push({ name, start: structuredClone(two), request, expected });
    }
    if (process.env.UPDATE_TRANSFORM_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

/** A differently named family reusing the steps: its own label, forms, tier limits, waiver, Stress and damage rules. */
// With its required texts, as the feature row "Elemental Shift" (source "Class feature") shows them.
const damageRules = (id: string, step: Record<string, unknown>) => ({ rules: [{ id, trigger: { type: 'passive' }, steps: [{ type: 'damageRules', ...step }] }] });
const ELEMENTALIST: Automation = withTexts({ rules: [
  { id: 'forms', trigger: { type: 'passive' }, steps: [
    { type: 'form', group: 'elemental', name: 'Fire Spirit', tier: 1, trait: 'Presence', bonus: 2, evasion: 1, damage: 'd10+1', range: 'Close',
      advantages: ['burn', 'scare'], features: [{ name: 'Flicker', text: 'Unstable.', ends: [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0' } }] }] },
    { type: 'form', group: 'elemental', name: 'Storm Lord', tier: 3, trait: 'Knowledge', bonus: 3, evasion: 0, damage: 'd12', advantages: ['fly'],
      features: [{ name: 'Thunder', text: 'Roll an extra damage die.', automation: damageRules('thunder', { extraDice: 1, label: 'Thunder' }) },
        { name: 'Gale', text: 'Drop the lowest damage die.', automation: damageRules('gale', { dropLowest: 1, label: 'Gale' }) }] },
  ] },
  { id: 'shift', label: 'Elemental Shift', trigger: { type: 'action' }, presentation: { explicitReport: true },
    steps: [{ type: 'transform', group: 'elemental', label: 'Elemental Form', stress: 2 }] },
] } as Automation, 'Elemental Shift', 'Class feature');
const CENSER: Automation = { rules: [{ id: 'free', trigger: { type: 'passive' }, steps: [{ type: 'formWaiver', group: 'elemental', forms: ['Fire Spirit'] }] }] };

describe('reuse: a differently named transformation family', () => {
  function elementalist(level: number, censer: boolean): CharacterSheet {
    const c = emptyCharacter('Elementalist');
    c.level = level;
    c.hp.slots = 6; c.stress.slots = 6;
    c.features = [{ source: 'Class feature', name: 'Elemental Shift', text: '', automation: structuredClone(ELEMENTALIST) }];
    c.inventory = censer ? [{ name: 'Ember Censer', type: 'gear', qty: 1, automation: structuredClone(CENSER) }] : [];
    syncDerived(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('validates as data and offers only its own family\'s forms of the character\'s tier', async () => {
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'x', name: 'Elemental Shift', automation: ELEMENTALIST }] })).not.toThrow();
    const c = elementalist(1, false);
    c.features.push(shifter().features[0]);
    expect(syncAutomationState(c)).toBeUndefined();
    const { requests } = await run(c, 'Elemental Shift', 'shift');
    expect(requests[0].forms.map(item => item.name)).toEqual(['Fire Spirit', 'Storm Lord']);
    const high = await run(elementalist(1, false), 'Elemental Shift', 'shift', { form: 'Storm Lord' });
    expect(high.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Choose a Elemental Form of your tier or lower.' }] });
  });

  it('composes, waives, labels and ends its own form', async () => {
    const c = elementalist(5, true);
    const { result, ctx, source, rule } = await run(c, 'Elemental Shift', 'shift', { form: 'Fire Spirit' });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const effect = applied(result.operations).effect as unknown as Effect;
    expect(effect).toMatchObject({ key: 'Elemental Form: Fire Spirit', group: 'elemental', transformation: { label: 'Elemental Form' },
      weapon: { name: 'Elemental Form: Fire Spirit', trait: 'Presence', damage: 'd10+1', range: 'Close' },
      ends: [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0' } }] });
    expect(effect.features!.map(feature => feature.name)).toEqual(['Elemental Form Advantages', 'Flicker']);
    expect(actionReport(ctx, source, rule, result, { actor: c.name }).lines)
      .toEqual(['Ember Censer: no Stress marked for this Elemental Form.', 'Transformed into Fire Spirit.']);
    c.effects.push(stored(applied(result.operations), 'Elemental Shift', source.key));
    expect(syncAutomationState(c)).toBeUndefined();
    expect(transformationLabel(c)).toBe('Elemental Form');
    expect(domainCastBlocker(c)).toBe(sharedText('sheet.blocked.transformedDomainSpell', { form: 'Elemental Form' }));
    expect(activeWeapons(c)[0]).toMatchObject({ name: 'Elemental Form: Fire Spirit', generated: 'effect' });
    expect(traitTotal(c, 'Presence')).toBe(2);
    const storm = await run(c, 'Elemental Shift', 'shift', { form: 'Storm Lord' });
    if (storm.result.status !== 'completed') throw new Error('not completed');
    // The new form replaces the old one (its group) and pays the family's Stress.
    expect(storm.result.operations.map(op => op.type)).toEqual(['spend', 'removeEffect', 'applyEffect', 'report']);
    expect(storm.result.operations[0]).toMatchObject({ amount: 2 });
  });

  it('keeps the damage rules of the form\'s first feature that has any', async () => {
    const { result } = await run(elementalist(5, false), 'Elemental Shift', 'shift', { form: 'Storm Lord' });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const effect = applied(result.operations).effect as unknown as Effect;
    const ruleSteps = (name: string) => effect.features!.find(feature => feature.name === name)!.automation?.rules.flatMap(rule => rule.steps) ?? [];
    expect(ruleSteps('Thunder')).toEqual([{ type: 'damageRules', extraDice: 1, label: 'Thunder' }]);
    expect(ruleSteps('Gale')).toEqual([]);
  });
});
