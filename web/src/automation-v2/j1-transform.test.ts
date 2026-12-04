// Task J1: transformation forms. v1's Wildshape (druid.ts `buildBeastform`, `transformBeastform`, `assumeBeastform`,
// `freeBeastformItem`, `canCastDomain`; engine.ts `activeWeapons`, `activeFeatures`, `syncEffectDependencies`) converts to `form`
// declarations, `formWaiver` declarations and `transform` steps, and the composed effect carries `weapon`, `features` and
// `transformation`. The tests ran v1's real code and the v2 runtime on the same Druid sheets and compared the effect, the sheet it
// leaves (derived stats, weapon, features, spellcasting, the last-HP drop), costs, waivers, blockers and report lines. v1's
// transformBeastform/assumeBeastform/actionBlocker are retired (task M2) and so is `buildBeastform` (task M2c): the effects and
// refusals it built are recorded in `j1-v1-beastforms.json` (from v1's code), its lines, blockers and pinned batches are literals,
// and the derived sheet is a snapshot of what both derived. The batches
// the runtime builds are pinned in `j1-transform-batches.json`, which `AutomationBatchJ1Test` applies on the host. A reuse fixture
// ("Elemental Form") shows a differently named family using the same steps with its own label, forms and waiver.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1Catalog } from '../catalog-fixtures';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../daggerheart/automation-state';
import type { CompendiumFile } from '../daggerheart/compendium';
import { emptyCharacter, type CharacterSheet, type InventoryItem } from '../daggerheart/data';
import { canCastDomain, catalogFormSteps, domainCastBlocker, type BeastformChoice } from '../daggerheart/druid';
import { activeFeatures, activeWeapons, derivedStats, hasFeature, syncDerived, syncEffectDependencies, traitTotal, transformationLabel, type ActiveEffect } from '../daggerheart/engine';
import { buildRequestBatch } from './batch';
import { convertV1Automation, convertV1Effect } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { CANCELLED, runRule, type Operation, type RuntimeContext } from './runtime';
import type { Automation, Effect, FormStep } from './schema';
import { actionReport, commitRuns, ruleBlocker, ruleCost } from './surfaces';
import { composeForm, linkFormFeatures, type TransformChoice, type TransformRequest } from './transform';
import { validateCatalog } from './validate';
import { withTexts } from './test-texts';
import type { Automation as V1Automation, BeastformDef } from './v1-types';

type Feature = { name: string; text?: string; automation?: V1Automation };
type Entry = { id: string; name: string; features?: Feature[]; automation?: V1Automation };
const classes = v1Catalog<{ entries: Entry[] }>('classes');
const items = v1Catalog<{ entries: Entry[] }>('items').entries;
const druidEntry = classes.entries.find(entry => entry.id === 'druid')!;
const v1Beastform = druidEntry.features!.find(feature => feature.name === 'Beastform')!;
const v1Evolution = druidEntry.features!.find(feature => feature.name === 'Evolution')!;
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j1-transform-batches.json', import.meta.url));
const V1_FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j1-v1-beastforms.json', import.meta.url));

/** What v1's `buildBeastform` built for one call: its effect and the form's own Stress, or its refusal. */
interface V1Built { effect?: ActiveEffect; stress?: number; error?: string }
/** One recorded `buildBeastform` call: v1's Druid (`druid(1, level)`) or Yeti Coat wearer (with the served class catalog, any tier). */
interface V1Call { sheet: 'druid' | 'wearer'; level?: number; choice: BeastformChoice; evolution: boolean }
const RECORDED = JSON.parse(readFileSync(V1_FIXTURE, 'utf8')) as Record<string, V1Built>;
/** v1's `buildBeastform` result for `call` (retired, task M2c: recorded from v1's code in `j1-v1-beastforms.json`). */
function v1Built(call: V1Call): V1Built {
  const built = RECORDED[JSON.stringify(call)];
  if (!built) throw new Error(`No recorded v1 Beastform for ${JSON.stringify(call)}`);
  return structuredClone(built);
}

const converts = (form: BeastformDef): boolean => {
  try { convertV1Automation({ beastforms: [form] }, 'classes', '/automation'); return true; }
  catch (error) { if (error instanceof CatalogValidationError) return false; throw error; }
};
/** The Druid's Beastform categories whose features convert today (all of them since G3x converted Cannonball's featureAction). */
const forms = v1Beastform.automation!.beastforms!.filter(converts);
const formNames = (filter: (form: BeastformDef) => boolean) => forms.filter(filter).map(form => form.name);

function item(id: string, version: 1 | 2): InventoryItem {
  const entry = items.find(candidate => candidate.id === id)!;
  return { name: entry.name, type: 'gear', qty: 1,
    automation: (version === 2 ? convertV1Automation(structuredClone(entry.automation), 'items', '/automation') : structuredClone(entry.automation)) as V1Automation };
}

/** A Druid of `level` with the Beastform (only the converting categories) and Evolution features, v1 or converted. */
function druid(version: 1 | 2, level = 10, inventory: string[] = []): CharacterSheet {
  const c = emptyCharacter('Druid');
  c.className = 'Druid';
  c.level = level;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 5;
  const beastform = { ...structuredClone(v1Beastform.automation!), beastforms: structuredClone(forms) };
  c.features = [['Beastform', beastform], ['Evolution', structuredClone(v1Evolution.automation!)]].map(([name, automation]) => ({
    source: 'Class feature - Druid', name: name as string, text: '',
    automation: (version === 2 ? convertV1Automation(automation, 'classes', '/automation') : automation) as V1Automation }));
  c.inventory = inventory.map(id => item(id, version));
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** A character with only an item (the Yeti Coat transforms any character). */
function wearer(version: 1 | 2): CharacterSheet {
  const c = emptyCharacter('Wearer');
  c.level = 2;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0;
  c.inventory = [item('yeti-coat', version)];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** The served class catalog: the maintained (v2) class catalog, whose Druid declares every category as a `form` step. */
const served = JSON.parse(liveCatalogText('classes')) as CompendiumFile;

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

/**
 * The v2 effect v1's `buildBeastform` effect becomes: its name, text, modifiers and end conditions as `convertV1Effect` converts them,
 * its weapon (the host stamps `generated`), its features as nested sources (the damage v1 copies onto the effect stays the
 * feature's own rule) and the transformation marker.
 */
function expectedEffect(v1: ActiveEffect, duration: Effect['duration'] = 'manual'): Effect {
  // The instance fields v1's addEffect writes (id, source) are not part of the definition.
  const { beastform: _beastform, weapon, features, damage: _damage, id: _id, source: _source, ...rest }
    = structuredClone(v1) as typeof v1 & { damage?: unknown; id?: string; source?: string };
  const converted = convertV1Effect(rest, false);
  const { generated: _generated, ...ownWeapon } = weapon!;
  // v1 links what a feature's sheet action applies (Retracted Shell) to the form (`requiresEffect`), which `linkFormFeatures` does.
  return { ...converted, duration, weapon: ownWeapon as Effect['weapon'],
    features: linkFormFeatures(features!.map(feature => ({ name: feature.name, text: feature.text,
      ...feature.automation && { automation: convertV1Automation(feature.automation, 'classes', '/automation', new Map(), undefined,
        feature.name, { source: feature.name }) } })), converted.key),
    transformation: { label: 'Beastform' } };
}

/** The effect instance the host stores for an applyEffect operation (AutomationBatch). */
function stored(op: Operation, source: string, sourceKey: string): ActiveEffect {
  const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
  const instance = { ...definition, id: op.id, until: duration, source, sourceActorId: 'pc-1', sourceKey, params: op.params } as Record<string, unknown>;
  if (instance.weapon) (instance.weapon as Record<string, unknown>).generated = 'effect';
  return instance as unknown as ActiveEffect;
}

/** v1's sheet after its transformation and the v2 sheet with the stored instance, for comparing what each derives. */
function sheetView(c: CharacterSheet) {
  syncDerived(c);
  const stats = derivedStats(c);
  const weapon = activeWeapons(c)[0];
  return { evasion: stats.evasion, major: stats.major, severe: stats.severe, proficiency: stats.proficiency,
    traits: Object.fromEntries(c.traits.map(trait => [trait.name, traitTotal(c, trait.name)])),
    weapon: weapon && { name: weapon.name, trait: weapon.trait, damage: weapon.damage, range: weapon.range, slot: weapon.slot, hands: weapon.hands, damageType: weapon.damageType },
    features: activeFeatures(c).map(feature => feature.name).sort(), canCast: canCastDomain(c), label: transformationLabel(c) };
}

describe('J1 conversion', () => {
  it('converts the Beastform categories, actions and waiver to form, transform and formWaiver steps', () => {
    const two = druid(2);
    const auto = (name: string) => two.features.find(f => f.name === name)!.automation as unknown as Automation;
    const declared = auto('Beastform').rules.find(rule => rule.id === 'beastforms')!;
    expect(declared.steps.map(step => (step as FormStep).name)).toEqual(forms.map(form => form.name));
    expect(declared.steps.every(step => step.type === 'form' && step.group === 'beastform')).toBe(true);
    const agile = declared.steps[0] as FormStep;
    expect(agile).toMatchObject({ type: 'form', group: 'beastform', name: 'Agile Scout', tier: 1, trait: 'Agility', bonus: 1, evasion: 2, damage: 'd4',
      advantages: ['deceive', 'locate', 'sneak'] });
    // v1 ends a form holding "Fragile" on Major or greater damage.
    expect(agile.features![1]).toEqual({ name: 'Fragile', text: expect.any(String),
      ends: [{ event: 'damage.after', when: { expr: 'event.damage.amount > 0 && event.damage.severity >= 2' } }] });
    expect(auto('Beastform').rules.find(rule => rule.id === 'action-use')).toMatchObject({ label: 'Beastform', presentation: { explicitReport: true },
      steps: [{ type: 'transform', group: 'beastform', label: 'Beastform', stress: 1 }] });
    expect(auto('Evolution').rules.find(rule => rule.id === 'action-use')!.steps)
      .toEqual([{ type: 'spend', resource: { track: 'hope' }, amount: 3 }, { type: 'transform', group: 'beastform', label: 'Beastform', evolution: true }]);
    const yeti = item('yeti-coat', 2).automation as unknown as Automation;
    expect(yeti.rules.find(rule => rule.id === 'action-use')!.steps).toEqual([{ type: 'spend', resource: { track: 'stress' }, amount: 3 },
      { type: 'transform', group: 'beastform', label: 'Beastform', form: 'Powerful Beast', catalog: true, duration: 'scene' }]);
    expect((item('puddleducks-fins', 2).automation as unknown as Automation).rules[0])
      .toEqual({ id: 'beastform-free', trigger: { type: 'passive' }, steps: [{ type: 'formWaiver', group: 'beastform', forms: ['Aquatic Scout'] }] });
    for (const [name, automation, category] of [['Beastform', auto('Beastform'), 'classes'], ['Evolution', auto('Evolution'), 'classes'],
      ['Yeti Coat', yeti, 'items']] as const)
      expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category, entries: [{ id: 'x', name, automation }] })).not.toThrow();
  });

  it('converts every Druid Beastform category (G3x: Cannonball\'s featureAction was the last blocker)', () => {
    expect(v1Beastform.automation!.beastforms!.filter(form => !converts(form)).map(form => form.name)).toEqual([]);
  });

  it('rejects what v1 never reaches beside a transformation, and inert or ambiguous Beastform data', () => {
    const reason = (automation: unknown, category: 'classes' | 'items' = 'classes') => {
      try { convertV1Automation(automation, category, '/automation'); } catch (error) {
        if (error instanceof CatalogValidationError) return `${error.diagnostics[0].code} ${error.diagnostics[0].path}`;
        throw error;
      }
      return '';
    };
    expect(reason({ actions: [{ id: 'b', label: 'B', beastform: true, actionRoll: { trait: 'Agility' } }] })).toBe('v1-ambiguous /automation/actions/0/actionRoll');
    expect(reason({ actions: [{ id: 'b', label: 'B', beastform: true, assumeBeastform: { form: 'X' } }] })).toBe('v1-ambiguous /automation/actions/0/assumeBeastform');
    expect(reason({ actions: [{ id: 'b', label: 'B', beastform: false }] })).toBe('v1-ambiguous /automation/actions/0/beastform');
    expect(reason({ actions: [{ id: 'b', label: 'B', beastform: true, cost: { stress: '@tier' } }] })).toBe('v1-cost /automation/actions/0/cost/stress');
    expect(reason({ beastformFree: ['Aquatic Scout'] })).toBe('v1-ambiguous /automation/beastformFree');
    expect(reason({ beastforms: [{ name: 'A', tier: 1 }, { name: 'A', tier: 2 }] })).toBe('v1-ambiguous /automation/beastforms/1/name');
    expect(reason({ beastforms: [{ name: 'A', tier: 1, bonus: 1.5 }] })).toBe('v1-bounds /automation/beastforms/0/bonus');
    // A Beastform copies its first feature's damage onto the form effect; other effects ignore a feature's damage rules.
    expect(reason({ beastforms: [{ name: 'A', tier: 1, features: [{ name: 'F', text: '', automation: { damage: { extraDice: 1, dropLowest: 1 } } }] }] })).toBe('');
    expect(reason({ actions: [{ id: 'e', label: 'E', steps: [{ op: 'effect', effect: { name: 'E', kind: 'buff',
      features: [{ name: 'F', text: '', automation: { damage: { extraDice: 1, dropLowest: 1 } } }] } }] }] }, 'items'))
      .toBe('v1-ambiguous /automation/actions/0/steps/0/effect/features/0/automation/damage');
  });

  it('converts an authored Beastform effect with its weapon and features, linking what a feature applies to the form', () => {
    const effect = convertV1Effect({ name: 'Wolf Shape', kind: 'buff', beastform: true,
      weapon: { name: 'Bite', generated: 'beastform', trait: 'Instinct', damage: 'd8', damageType: 'phys', range: 'Melee', slot: 'Primary', hands: 2, tier: 1 },
      features: [{ source: 'Wolf Shape', name: 'Howl', text: 'Howl.', automation: { actions: [{ id: 'howl', label: 'Howl', steps: [{ op: 'effect', effect: { name: 'Howling', kind: 'buff' } }] }] } }] }, false);
    expect(effect.transformation).toEqual({ label: 'Beastform' });
    expect(effect.weapon).toEqual({ name: 'Bite', trait: 'Instinct', damage: 'd8', damageType: 'phys', range: 'Melee', slot: 'Primary', hands: 2, tier: 1 });
    const howl = effect.features![0].automation!.rules[0].steps.find(step => step.type === 'applyEffect') as Extract<Automation['rules'][number]['steps'][number], { type: 'applyEffect' }>;
    expect(howl.effect.while).toEqual({ expr: 'hasEffect("Wolf Shape")' });
    // Without the transformation marker, a granted feature's effect is plain (v1 links only Beastform features).
    const plain = convertV1Effect({ name: 'Blessing', kind: 'buff', features: [{ name: 'Howl', text: '', automation: { actions: [{ id: 'howl', label: 'Howl',
      steps: [{ op: 'effect', effect: { name: 'Howling', kind: 'buff' } }] }] } }] }, false);
    expect((plain.features![0].automation!.rules[0].steps.find(step => step.type === 'applyEffect') as { effect: Effect }).effect.while).toBeUndefined();
  });
});

describe('J1 browser parity with v1 (druid.ts)', () => {
  it('offers every form of the family, with the character tier, in v1\'s dialog order', async () => {
    const { requests, result } = await run(druid(2, 4), 'Beastform', 'action-use');
    expect(result.status).toBe('cancelled');
    expect(requests).toHaveLength(1);
    expect(requests[0]).toMatchObject({ prompt: 'Beastform', label: 'Beastform', evolution: false, tier: 2 });
    expect(requests[0].forms.map(form => form.name)).toEqual(forms.map(form => form.name));
  });

  it.each(formNames(form => !form.evolved && !form.hybrid).map(name => [name]))('composes %s as v1 builds it', async name => {
    // v1's transformBeastform (retired, task M2) paid the Stress and added buildBeastform's effect.
    const built = v1Built({ sheet: 'druid', choice: { form: name }, evolution: false });
    const v1Effect = built.effect!;
    const lines = [`spent ${1 + built.stress!} Stress`, `Transformed into ${name}.`];
    const two = druid(2);
    const { result, ctx, sources, source, rule } = await run(two, 'Beastform', 'action-use', { form: name });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const expected = expectedEffect(v1Effect);
    // The damage v1 copies from the first feature onto the effect is that feature's own damage rule in v2.
    if ((v1Effect as { damage?: unknown }).damage)
      expect(effect.features!.some(feature => feature.automation?.rules.some(item => item.steps.some(step => step.type === 'damageRules')))).toBe(true);
    // Each form feature is v1's feature converted on its own; the advantages feature is v1's converted advantages option.
    expect(effect).toEqual(expected);
    // Every feature but the advantages one is the converted form feature, with v1's names and texts.
    expect(effect.features!.map(feature => [feature.name, feature.text])).toEqual(v1Effect.features!.map(feature => [feature.name, feature.text]));
    expect(result.operations.filter(item => item.type === 'spend').map(item => [item.resource, item.amount, item.before, item.after]))
      .toEqual([[{ resource: { actor: 'self', track: 'stress' } }, 1, 0, 1]]);
    const report = actionReport(ctx, source, rule, result, { actor: two.name });
    expect(report.lines).toEqual(lines);
    // The sheet it leaves derives the values v1's sheet derived (recorded while v1 ran beside it).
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
  ] as const)('composes the evolved or hybrid %s as v1, with its Stress', async (form, parts) => {
    const choice = { form, ...structuredClone(parts) } as BeastformChoice;
    const built = v1Built({ sheet: 'druid', choice, evolution: false });
    const v1Error = built.error;
    const two = druid(2);
    const { result, ctx, source, rule } = await run(two, 'Beastform', 'action-use', choice);
    if (v1Error) {
      expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message: v1Error }] });
      return;
    }
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const v1Effect = built.effect!;
    const op = applied(result.operations);
    const effect = op.effect as unknown as Effect;
    const expected = expectedEffect(v1Effect);
    expect({ ...effect, features: undefined }).toEqual({ ...expected, features: undefined });
    expect(effect.features!.map(feature => [feature.name, feature.text])).toEqual(v1Effect.features!.map(feature => [feature.name, feature.text]));
    const stress = 1 + built.stress!;
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines)
      .toEqual([`spent ${stress} Stress`, `Transformed into ${v1Effect.name.slice('Beastform: '.length)}.`]);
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
  ])('refuses %j with v1\'s message', async (choice, level) => {
    const message = v1Built({ sheet: 'druid', level, choice: choice as BeastformChoice, evolution: false }).error ?? '';
    expect(message).not.toBe('');
    const { result } = await run(druid(2, level), 'Beastform', 'action-use', choice as TransformChoice);
    expect(result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction', message }] });
    expect(() => composeForm(forms as unknown as FormStep[], choice as TransformChoice, { group: 'beastform', label: 'Beastform', tier: Math.ceil(level / 3) }))
      .toThrow(message);
  });

  it('raises the chosen trait with Evolution, paying 3 Hope and no Stress, as v1', async () => {
    const choice: BeastformChoice = { form: 'Pouncing Predator', trait: 'Presence' };
    const lines = ['spent 3 Hope', 'Transformed into Pouncing Predator; Evolution: +1 Presence.'];
    const two = druid(2);
    const { result, ctx, source, rule, requests } = await run(two, 'Evolution', 'action-use', choice);
    expect(requests[0]).toMatchObject({ prompt: 'Evolution', evolution: true });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(applied(result.operations).effect).toEqual(expectedEffect(v1Built({ sheet: 'druid', choice, evolution: true }).effect!) as unknown as Operation['effect']);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual(lines);
    const missing = await run(druid(2), 'Evolution', 'action-use', { form: 'Pouncing Predator' });
    expect(missing.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Choose the trait raised by Evolution.' }] });
  });

  it.each([[2]] as const)('waives the Beastform Stress for the waiver\'s category (v%i fins), as v1, and not for Evolution', async finsVersion => {
    for (const druidVersion of [1, 2] as const) {
      const c = druid(druidVersion, 10, []);
      c.inventory = [item('puddleducks-fins', finsVersion)];
      expect(syncAutomationState(c)).toBeUndefined();
      if (druidVersion === 1) continue;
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
        .toEqual(['spent 3 Hope', 'Transformed into Aquatic Scout; Evolution: +1 Agility.']);
    }
  });

  it('blocks and prices the Beastform button as v1 (the waiver does not lift the blocker)', async () => {
    // v1's actionBlocker (retired, task M2): its cost check refused a Stress past the last slot.
    for (const [stress, v1Blocker] of [[0, null], [5, null], [6, 'Not enough free Stress']] as const) {
      const two = druid(2, 10, ['puddleducks-fins']);
      two.stress.on = stress;
      const { ctx, sources } = v2(two);
      const source = sources.find(item => item.name === 'Beastform')!;
      const rule = source.automation.rules.find(item => item.id === 'action-use')!;
      expect(await ruleBlocker(ctx, source, rule) ?? null).toBe(v1Blocker);
      expect((await ruleCost(ctx, source, rule)).map(part => `${part.amount} ${part.label}`)).toEqual(['1 Stress']);
    }
  });

  it('transforms the Yeti Coat\'s wearer into the class catalog\'s Powerful Beast for the scene, as v1', async () => {
    // v1's assumeBeastform (retired, task M2) added the class catalog's form for the scene.
    const lines = ['spent 3 Stress', 'Transformed into Powerful Beast for the scene.'];
    const two = wearer(2);
    const { result, ctx, source, rule, requests } = await run(two, 'Yeti Coat', 'action-use');
    expect(requests).toEqual([]);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const op = applied(result.operations);
    const v1Effect = { ...v1Built({ sheet: 'wearer', choice: { form: 'Powerful Beast' }, evolution: false }).effect!, until: 'scene' as const };
    const expected = expectedEffect(v1Effect, 'scene');
    const effect = op.effect as unknown as Effect;
    expect({ ...effect, features: undefined }).toEqual({ ...expected, features: undefined });
    expect(effect.features!.map(feature => feature.name)).toEqual(['Beastform Advantages', 'Rampage', 'Thick Hide']);
    expect(actionReport(ctx, source, rule, result, { actor: two.name }).lines).toEqual(lines);
    two.effects.push(stored(op, 'Yeti Coat', source.key));
    two.stress.on = 3;
    expect(syncAutomationState(two)).toBeUndefined();
    expect(sheetView(two)).toMatchSnapshot();
    // Without the class catalog the item cannot transform, as v1 refuses a catalog without the form.
    const { sources } = sheetSources(wearer(2));
    const yeti = sources.find(item => item.name === 'Yeti Coat')!;
    const refused = await runRule({ ...sheetContext(wearer(2), { sources }), catalogForms: () => [] }, yeti, 'action-use');
    expect(refused).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: 'The class catalog has no Powerful Beast Beastform.' }] });
  });

  it('drops the form at the last Hit Point and blocks domain spells while transformed, for v1 and v2 forms alike', async () => {
    const two = druid(2);
    const { result, source } = await run(two, 'Beastform', 'action-use', { form: 'Agile Scout' });
    if (result.status !== 'completed') throw new Error('not completed');
    two.effects.push(stored(applied(result.operations), 'Beastform', source.key));
    expect(canCastDomain(two)).toBe(false);
    expect(domainCastBlocker(two)).toBe('Cannot cast domain spells in Beastform');
    expect(hasFeature(two, 'Agile')).toBe(true);
    two.hp.on = 6;
    syncEffectDependencies(two);
    expect(two.effects).toEqual([]);
    expect(canCastDomain(two)).toBe(true);
  });

  it('keeps a form feature\'s spent uses when the character transforms again, as v1 keys them by the feature\'s name', async () => {
    const two = druid(2);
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
    const two = druid(2);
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

  it('pins the batches of the runtime for the host, with v1\'s sheet after the same transformation', async () => {
    // v1's sheet after the same transformation (transformBeastform, retired in task M2) is kept as pinned.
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
      const two = druid(2, 10, fins ? ['puddleducks-fins'] : []);
      const { result, ctx, sources, source, rule } = await run(two, feature, 'action-use', structuredClone(choice) as TransformChoice);
      if (result.status !== 'completed') throw new Error(JSON.stringify(result));
      const runs = commitRuns(ctx, sources, source, rule, result, { actor: two.name });
      const request = buildRequestBatch({ actor: 'self', sources, label: feature, runs }, { self: 'ACTOR' });
      delete request.requestId;
      const v1 = pinned.find(item => item.name === name)!;
      scenarios.push({ name, start: structuredClone(two), request, v1: v1.v1, expected: v1.expected });
    }
    if (process.env.UPDATE_J1_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

/** A differently named family reusing the steps: its own label, forms, tier limits, waiver and Stress. */
// Task TX2b: with its required texts, as the feature row "Elemental Shift" (source "Class feature") shows them.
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

describe('J1 reuse: a differently named transformation family', () => {
  function elementalist(level: number, censer: boolean): CharacterSheet {
    const c = emptyCharacter('Elementalist');
    c.level = level;
    c.hp.slots = 6; c.stress.slots = 6;
    c.features = [{ source: 'Class feature', name: 'Elemental Shift', text: '', automation: structuredClone(ELEMENTALIST) as unknown as V1Automation }];
    c.inventory = censer ? [{ name: 'Ember Censer', type: 'gear', qty: 1, automation: structuredClone(CENSER) as unknown as V1Automation }] : [];
    syncDerived(c);
    expect(syncAutomationState(c)).toBeUndefined();
    return c;
  }

  it('validates as data and offers only its own family\'s forms of the character\'s tier', async () => {
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'classes', entries: [{ id: 'x', name: 'Elemental Shift', automation: ELEMENTALIST }] })).not.toThrow();
    const c = elementalist(1, false);
    c.features.push(druid(2).features[0]);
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
    expect(domainCastBlocker(c)).toBe('Cannot cast domain spells in Elemental Form');
    expect(activeWeapons(c)[0]).toMatchObject({ name: 'Elemental Form: Fire Spirit', generated: 'effect' });
    expect(traitTotal(c, 'Presence')).toBe(2);
    const storm = await run(c, 'Elemental Shift', 'shift', { form: 'Storm Lord' });
    if (storm.result.status !== 'completed') throw new Error('not completed');
    // The new form replaces the old one (its group) and pays the family's Stress.
    expect(storm.result.operations.map(op => op.type)).toEqual(['spend', 'removeEffect', 'applyEffect', 'report']);
    expect(storm.result.operations[0]).toMatchObject({ amount: 2 });
  });
});
