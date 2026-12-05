// Transformation forms: `form` declarations, `formWaiver` declarations and `transform` steps; the composed effect carries
// `weapon`, `features` and `transformation`. The Druid's Beastform and Evolution features, the Yeti Coat and Puddleduck's Fins, and
// the effect and refusal each transformation is expected to produce are frozen in test-support/fixtures/automation/transformation-forms.json. The tests check the
// effect, the sheet it leaves (derived stats, weapon, features, spellcasting, the last-HP drop; a snapshot), costs, waivers, blockers
// and report lines. The batches the runtime builds are pinned in `j1-transform-batches.json` (the host applies a form batch built
// from a test entry in `AutomationBatchTransformTest`). A reuse fixture ("Elemental Form") shows a differently named family using the same steps with its own label, forms
// and waiver.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { sharedText } from '../daggerheart/text-catalog';
import { notEnoughTrackText, trackCountText } from '../daggerheart/texts';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../daggerheart/automation-state';
import type { CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet, type Feature, type InventoryItem } from '../daggerheart/data';
import { canCastDomain, catalogFormSteps, domainCastBlocker, type BeastformChoice } from '../daggerheart/druid';
import { activeFeatures, activeWeapons, derivedStats, hasFeature, syncDerived, syncEffectDependencies, traitTotal, transformationLabel, type ActiveEffect } from '../daggerheart/engine';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { CANCELLED, runRule, type Operation, type RuntimeContext } from './runtime';
import type { Automation, Effect, FormStep } from './schema';
import { actionReport, commitRuns, ruleBlocker, ruleCost } from '../daggerheart/automation/surfaces';
import { composeForm, type TransformChoice, type TransformRequest } from './transform';
import { validateCatalog } from './validate';
import { withTexts } from '../test-support/automation-texts';
import FIXTURES from '../test-support/fixtures/automation/transformation-forms.json';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j1-transform-batches.json', import.meta.url));

/** The expected result of one transformation: the effect, its features' names and texts, its name and the form's own Stress, or the refusal. */
interface Built { effect?: Effect; features?: Array<[string, string]>; name?: string; stress?: number; copiesDamage?: boolean; error?: string }
/** One transformation: by the Druid (`druid(level)`) or the Yeti Coat wearer (with the served class catalog, any tier). */
interface Call { sheet: 'druid' | 'wearer'; level?: number; choice: BeastformChoice; evolution: boolean }
const BUILT = FIXTURES.beastforms as unknown as Record<string, Built>;
/** The frozen expected result of `call`. */
function expectedBuilt(call: Call): Built {
  const built = BUILT[JSON.stringify(call)];
  if (!built) throw new Error(`No expected Beastform for ${JSON.stringify(call)}`);
  return structuredClone(built);
}

const FEATURES = FIXTURES.features as unknown as Record<'Beastform' | 'Evolution', Automation>;
/** The Druid's Beastform categories, as its Beastform feature declares them. */
const forms = FEATURES.Beastform.rules.find(rule => rule.id === 'beastforms')!.steps as FormStep[];
const formNames = (filter: (form: FormStep) => boolean) => forms.filter(filter).map(form => form.name);

function item(id: 'yeti-coat' | 'puddleducks-fins'): InventoryItem {
  const entry = FIXTURES.items[id];
  return { name: entry.name, type: 'gear', qty: 1, automation: structuredClone(entry.automation) as unknown as Automation };
}

/** A Druid of `level` with the Beastform and Evolution features. */
function druid(level = 10, inventory: Array<'yeti-coat' | 'puddleducks-fins'> = []): CharacterSheet {
  const c = emptyCharacter('Druid');
  c.className = 'Druid';
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 5;
  c.features = (['Beastform', 'Evolution'] as const).map(name => ({
    source: 'Class feature - Druid', name, text: '', automation: structuredClone(FEATURES[name]) } satisfies Feature));
  c.inventory = inventory.map(id => item(id));
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** A character with only an item (the Yeti Coat transforms any character). */
function wearer(): CharacterSheet {
  const c = emptyCharacter('Wearer');
  c.level = 2;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0;
  c.inventory = [item('yeti-coat')];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** The served class catalog: one class whose feature declares every Beastform category as a `form` step (the frozen Beastform). */
const served = { format: 'dmmap-daggerheart', version: 2, category: 'classes',
  entries: [{ id: 'test-form-class', name: 'Test Form Class', features: [{ name: 'Beastform', text: '', automation: structuredClone(FEATURES.Beastform) }] }] } as unknown as CompendiumFile;
/** The run's generated cost line ("spent <cost>"). */
const spent = (track: string, amount: number) => sharedText('report.spent', { cost: trackCountText(track, amount) });

function v2(c: CharacterSheet, answer?: TransformChoice | ((request: TransformRequest) => TransformChoice | typeof CANCELLED)) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const requests: TransformRequest[] = [];
  let id = 0;
  const ctx: RuntimeContext = { ...sheetContext(c, { sources, createId: () => `effect-${++id}` }),
    catalogForms: group => catalogFormSteps(served, group),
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

describe('transformations (Druid Beastform)', () => {
  it('offers every form of the family, with the character tier, in the declared order', async () => {
    const { requests, result } = await run(druid(4), 'Beastform', 'action-use');
    expect(result.status).toBe('cancelled');
    expect(requests).toHaveLength(1);
    expect(requests[0]).toMatchObject({ prompt: 'Beastform', label: 'Beastform', evolution: false, tier: 2 });
    expect(requests[0].forms.map(form => form.name)).toEqual(forms.map(form => form.name));
  });

  it.each(formNames(form => !form.evolved && !form.hybrid).map(name => [name]))('composes %s', async name => {
    // The transformation pays the Stress and adds the form's effect.
    const built = expectedBuilt({ sheet: 'druid', choice: { form: name }, evolution: false });
    const lines = [spent('stress', 1 + built.stress!), `Transformed into ${name}.`];
    const two = druid();
    const { result, ctx, sources, source, rule } = await run(two, 'Beastform', 'action-use', { form: name });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const expected = built.effect!;
    // The damage of a form's first feature stays that feature's own damage rule.
    if (built.copiesDamage)
      expect(effect.features!.some(feature => feature.automation?.rules.some(item => item.steps.some(step => step.type === 'damageRules')))).toBe(true);
    expect(effect).toEqual(expected);
    // The form's features (the advantages feature first), with their names and texts.
    expect(effect.features!.map(feature => [feature.name, feature.text])).toEqual(built.features);
    expect(result.operations.filter(item => item.type === 'spend').map(item => [item.resource, item.amount, item.before, item.after]))
      .toEqual([[{ resource: { actor: 'self', track: 'stress' } }, 1, 0, 1]]);
    const report = actionReport(ctx, source, rule, result, { actor: two.name });
    expect(report.lines).toEqual(lines);
    // The sheet it leaves derives the snapshot's values.
    two.effects.push(stored(op, 'Beastform', source.key));
    two.stress.on = 1;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
    expect(sheetSources(two).problems).toEqual([]);
    expect(sources.length).toBeGreaterThan(0);
  });

  it.each([['Legendary Beast', { base: 'Pack Predator' }], ['Mythic Beast', { base: 'Mighty Strider' }],
    ['Legendary Hybrid', { categories: ['Agile Scout', 'Powerful Beast'], advantages: ['deceive', 'locate', 'navigate', 'scare'], features: ['Agile', 'Rampage'] }],
    ['Mythic Hybrid', { categories: ['Nimble Grazer', 'Pack Predator', 'Great Predator'], advantages: ['leap', 'sneak', 'attack', 'track', 'carry'],
      features: ['Elusive Prey', 'Pack Hunting', 'Vicious Maul'] }],
  ] as const)('composes the evolved or hybrid %s, with its Stress', async (form, parts) => {
    const choice = { form, ...structuredClone(parts) } as BeastformChoice;
    const built = expectedBuilt({ sheet: 'druid', choice, evolution: false });
    const two = druid();
    const { result, ctx, source, rule } = await run(two, 'Beastform', 'action-use', choice);
    if (built.error) {
      expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message: built.error }] });
      return;
    }
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const expected = built.effect!;
    expect({ ...effect, features: undefined }).toEqual({ ...expected, features: undefined });
    expect(effect.features!.map(feature => [feature.name, feature.text])).toEqual(built.features);
    const stress = 1 + built.stress!;
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines)
      .toEqual([spent('stress', stress), `Transformed into ${built.name!.slice('Beastform: '.length)}.`]);
    two.effects.push(stored(op, 'Beastform', source.key));
    two.stress.on = stress;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
  });

  it.each([
    [{ form: 'Mythic Beast', base: 'Agile Scout' }, 3], [{ form: 'Legendary Beast', base: 'Pouncing Predator' }, 10],
    [{ form: 'Legendary Hybrid', categories: ['Agile Scout'], advantages: [], features: [] }, 10],
    [{ form: 'Legendary Hybrid', categories: ['Agile Scout', 'Pack Predator'], advantages: ['sneak'], features: ['Agile', 'Pack Hunting'] }, 10],
    [{ form: 'Legendary Hybrid', categories: ['Agile Scout', 'Pack Predator'], advantages: ['sneak', 'attack', 'deceive', 'track'], features: ['Agile'] }, 10],
    [{ form: 'Great Predator' }, 4], [{ form: 'No Such Form' }, 10],
  ])('refuses %j with its message', async (choice, level) => {
    const message = expectedBuilt({ sheet: 'druid', level, choice: choice as BeastformChoice, evolution: false }).error ?? '';
    expect(message).not.toBe('');
    const { result } = await run(druid(level), 'Beastform', 'action-use', choice as TransformChoice);
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message }] });
    expect(() => composeForm(forms, choice as TransformChoice, { group: 'beastform', label: 'Beastform', tier: Math.ceil(level / 3) }))
      .toThrow(message);
  });

  it('raises the chosen trait with Evolution, paying 3 Hope and no Stress', async () => {
    const choice: BeastformChoice = { form: 'Pouncing Predator', trait: 'Presence' };
    const lines = [spent('hope', 3), 'Transformed into Pouncing Predator; Evolution: +1 Presence.'];
    const two = druid();
    const { result, ctx, source, rule, requests } = await run(two, 'Evolution', 'action-use', choice);
    expect(requests[0]).toMatchObject({ prompt: 'Evolution', evolution: true });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(applied(result.operations).effect).toEqual(expectedBuilt({ sheet: 'druid', choice, evolution: true }).effect! as unknown as Operation['effect']);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual(lines);
    const missing = await run(druid(), 'Evolution', 'action-use', { form: 'Pouncing Predator' });
    expect(missing.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Choose the trait raised by Evolution.' }] });
  });

  it('waives the Beastform Stress for the waiver\'s category, and not for Evolution', async () => {
    const c = druid(10, []);
    c.inventory = [item('puddleducks-fins')];
    expect(syncAutomationState(c)).toBeUndefined();
    const { result, ctx, source, rule } = await run(c, 'Beastform', 'action-use', { form: 'Aquatic Scout' });
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.operations.some(op => op.type === 'spend')).toBe(false);
    expect(actionReport(ctx, source, rule, result, { actor: c.name }).lines)
      .toEqual(['Puddleduck’s Fins: no Stress marked for this Beastform.', 'Transformed into Aquatic Scout.']);
    const other = await run(c, 'Beastform', 'action-use', { form: 'Agile Scout' });
    if (other.result.status !== 'completed') throw new Error('not completed');
    expect(other.result.operations.filter(op => op.type === 'spend')).toHaveLength(1);
    const evolution = await run(c, 'Evolution', 'action-use', { form: 'Aquatic Scout', trait: 'Agility' });
    if (evolution.result.status !== 'completed') throw new Error('not completed');
    expect(actionReport(evolution.ctx, evolution.source, evolution.rule, evolution.result, { actor: c.name }).lines)
      .toEqual([spent('hope', 3), 'Transformed into Aquatic Scout; Evolution: +1 Agility.']);
  });

  it('blocks and prices the Beastform button (the waiver does not lift the blocker)', async () => {
    // The cost check refuses a Stress past the last slot.
    for (const [stress, blocked] of [[0, null], [5, null], [6, notEnoughTrackText('stress')]] as const) {
      const two = druid(10, ['puddleducks-fins']);
      two.stress.on = stress;
      const { ctx, sources } = v2(two);
      const source = sources.find(item => item.name === 'Beastform')!;
      const rule = source.automation.rules.find(item => item.id === 'action-use')!;
      expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(blocked);
      expect(await ruleCost(ctx, source, rule)).toMatchObject([{ amount: 1, pool: { track: 'stress' } }]);
    }
  });

  it('transforms the Yeti Coat\'s wearer into the class catalog\'s Powerful Beast for the scene', async () => {
    // The item adds the class catalog's form for the scene.
    const lines = [spent('stress', 3), 'Transformed into Powerful Beast for the scene.'];
    const two = wearer();
    const { result, ctx, source, rule, requests } = await run(two, 'Yeti Coat', 'action-use');
    expect(requests).toEqual([]);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const op = applied(result.operations);
    const expected = expectedBuilt({ sheet: 'wearer', choice: { form: 'Powerful Beast' }, evolution: false }).effect!;
    const effect = op.effect as unknown as Effect;
    expect({ ...effect, features: undefined }).toEqual({ ...expected, features: undefined });
    expect(effect.features!.map(feature => feature.name)).toEqual(['Beastform Advantages', 'Rampage', 'Thick Hide']);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual(lines);
    two.effects.push(stored(op, 'Yeti Coat', source.key));
    two.stress.on = 3;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
    // Without the class catalog the item cannot transform.
    const { sources } = sheetSources(wearer());
    const yeti = sources.find(item => item.name === 'Yeti Coat')!;
    const refused = await runRule({ ...sheetContext(wearer(), { sources }), catalogForms: () => [] }, yeti, 'action-use');
    expect(refused).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: 'The class catalog has no Powerful Beast Beastform.' }] });
  });

  it('drops the form at the last Hit Point and blocks domain spells while transformed', async () => {
    const two = druid();
    const { result, source } = await run(two, 'Beastform', 'action-use', { form: 'Agile Scout' });
    if (result.status !== 'completed') throw new Error('not completed');
    two.effects.push(stored(applied(result.operations), 'Beastform', source.key));
    expect(canCastDomain(two)).toBe(false);
    expect(domainCastBlocker(two)).toBe(sharedText('sheet.blocked.transformedDomainSpell', { form: 'Beastform' }));
    expect(hasFeature(two, 'Agile')).toBe(true);
    two.hp.on = 6;
    syncEffectDependencies(two);
    expect(two.effects).toEqual([]);
    expect(canCastDomain(two)).toBe(true);
  });

  it('keeps a form feature\'s spent uses when the character transforms again, keyed by the feature\'s name', async () => {
    const two = druid();
    const first = await run(two, 'Beastform', 'action-use', { form: 'Winged Beast' });
    if (first.result.status !== 'completed') throw new Error('not completed');
    two.effects.push(stored(applied(first.result.operations), 'Beastform', first.source.key));
    expect(syncAutomationState(two)).toBeUndefined();
    const view = sheetSources(two);
    const eye = view.sources.find(item => item.name === "Bird's-Eye View")!;
    expect(eye.key).toBe(`effect:${two.effects[0].id}/feature:1`);
    const used = await runRule(sheetContext(two, { sources: view.sources }), eye, eye.automation.rules.find(rule => rule.trigger.type === 'action')!.id);
    if (used.status !== 'completed') throw new Error(JSON.stringify(used));
    two.automationState ??= { version: AUTOMATION_STATE_VERSION, sources: {} };
    two.automationState.sources[eye.key] = used.state.sources[eye.key] as never;
    // Transforming again replaces the form effect: the new effect's feature keeps the spent use.
    two.effects = [];
    const again = await run(two, 'Beastform', 'action-use', { form: 'Winged Beast' });
    if (again.result.status !== 'completed') throw new Error('not completed');
    two.effects.push({ ...stored(applied(again.result.operations), 'Beastform', again.source.key), id: 'effect-again' } as ActiveEffect);
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:effect-again/feature:1'].counters).toEqual(used.state.sources[eye.key].counters);
    expect(two.automationState!.sources[eye.key]).toBeUndefined();
  });

  it('hands a feature\'s saved state only to a form of the family, keeping only the slots the new feature declares', async () => {
    const two = druid();
    const first = await run(two, 'Beastform', 'action-use', { form: 'Winged Beast' });
    if (first.result.status !== 'completed') throw new Error('not completed');
    const form = stored(applied(first.result.operations), 'Beastform', first.source.key);
    const eyeFeature = form.features![1];
    const spent = { source: { kind: 'effectFeature' as const, name: "Bird's-Eye View" },
      counters: { 'action-question': { used: 1, per: 'rest' as const }, stale: { used: 2, per: 'session' as const } } };
    two.automationState = { version: AUTOMATION_STATE_VERSION, sources: { 'effect:gone/feature:1': structuredClone(spent) } };
    // An effect that is not a form, granting a feature of the same name, does not take the record.
    two.effects = [{ id: 'blessing', name: 'Blessing', kind: 'buff', until: 'manual', modifiers: [], features: [structuredClone(eyeFeature)] } as ActiveEffect];
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:blessing/feature:0']).toBeUndefined();
    expect(two.automationState!.sources['effect:gone/feature:1']).toEqual(spent);
    // The form takes it, without the counter the new feature does not declare.
    two.effects = [{ ...form, id: 'form' } as ActiveEffect];
    expect(syncAutomationState(two)).toBeUndefined();
    expect(two.automationState!.sources['effect:form/feature:1'].counters).toEqual({ 'action-question': { used: 1, per: 'rest' } });
    expect(two.automationState!.sources['effect:gone/feature:1']).toBeUndefined();
  });

  it('pins the batches of the runtime for the host, with the expected sheet after the same transformation', async () => {
    // The expected sheet after the same transformation is kept as pinned.
    const pinned = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Array<{ name: string; v1: unknown; expected: unknown }>;
    const scenarios = [];
    for (const [name, feature, choice, fins] of [
      ['Beastform: Pack Predator', 'Beastform', { form: 'Pack Predator' }, false],
      ['Beastform: Powerful Beast keeps Rampage as its damage rule', 'Beastform', { form: 'Powerful Beast' }, false],
      ['Beastform: Aquatic Scout with the fins marks no Stress', 'Beastform', { form: 'Aquatic Scout' }, true],
      ['Evolution: Legendary Beast on Mighty Lizard, +1 Finesse', 'Evolution', { form: 'Legendary Beast', base: 'Agile Scout', trait: 'Finesse' }, false],
      ['Beastform: Legendary Hybrid marks its own Stress', 'Beastform', { form: 'Legendary Hybrid', categories: ['Agile Scout', 'Powerful Beast'],
        advantages: ['deceive', 'locate', 'navigate', 'scare'], features: ['Agile', 'Thick Hide'] }, false],
    ] as const) {
      const two = druid(10, fins ? ['puddleducks-fins'] : []);
      const { result, ctx, sources, source, rule } = await run(two, feature, 'action-use', structuredClone(choice) as TransformChoice);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const runs = commitRuns(ctx, sources, source, rule, result, { actor: two.name });
      const request = buildRequestBatch({ actor: 'self', sources, label: feature, runs }, { self: 'ACTOR' });
      delete request.requestId;
      const kept = pinned.find(item => item.name === name)!;
      // `v1` is the pinned fixture's name for its recorded host values.
      scenarios.push({ name, start: structuredClone(two), request, v1: kept.v1, expected: kept.expected });
    }
    if (process.env.UPDATE_TRANSFORM_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

/** A differently named family reusing the steps: its own label, forms, tier limits, waiver and Stress. */
// With its required texts, as the feature row "Elemental Shift" (source "Class feature") shows them.
const ELEMENTALIST: Automation = withTexts({ rules: [
  { id: 'forms', trigger: { type: 'passive' }, steps: [
    { type: 'form', group: 'elemental', name: 'Fire Spirit', tier: 1, trait: 'Presence', bonus: 2, evasion: 1, damage: 'd10+1', range: 'Close',
      advantages: ['burn', 'scare'], features: [{ name: 'Flicker', text: 'Unstable.', ends: [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0' } }] }] },
    { type: 'form', group: 'elemental', name: 'Storm Lord', tier: 3, trait: 'Knowledge', bonus: 3, evasion: 0, damage: 'd12', advantages: ['fly'] },
  ] },
  { id: 'shift', label: 'Elemental Shift', trigger: { type: 'action' }, presentation: { explicitReport: true },
    steps: [{ type: 'transform', group: 'elemental', label: 'Elemental Form', stress: 2 }] },
] }, 'Elemental Shift', 'Class feature');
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
    c.features.push(druid().features[0]);
    expect(syncAutomationState(c)).toBeUndefined();
    const { requests } = await run(c, 'Elemental Shift', 'shift');
    expect(requests[0].forms.map(form => form.name)).toEqual(['Fire Spirit', 'Storm Lord']);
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
});
