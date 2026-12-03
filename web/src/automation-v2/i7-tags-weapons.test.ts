// Task I7: effect tags (`Effect.tags`, `hasEffectTag`) for the Druid channel (`ActionDef.channel`), its benefits
// (`Automation.channelBenefit`) and auras (`ActionDef.aura`), and the weapon expressions (`weaponName`, `weaponRange`) with `{param}`
// effect text for the Warlock's Menacing Reach (`ActionDef.menacingReach`). The browser side compared the v2 runtime with v1's real
// druid.ts (`channelElement`, `activateAura`) and engine.ts (`actionBlocker`), retired in task M2; v1's results are now read from
// the shared fixture i7-parity.json, which this file pins from the converter (its v1 parts were written from v1's real code): `I7HostTest` runs the host watch rules, the
// v1 benefit linking (DruidEffects) and the lifecycle on it, and `OnlineSessionServerTest.menacingReachV1HostMatchesTheI7Fixture`
// runs v1's real host (`resolveWarlockAction`) on its Menacing Reach cases. Its v1 parts can no longer be regenerated.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncResources, type ActiveEffect } from '../daggerheart/engine';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { ruleBlocker } from './surfaces';
import type { Automation as V1Automation } from './v1-types';

type Feature = { name: string; automation?: V1Automation };
type Entry = { id: string; features?: Feature[] };
const classes = (JSON.parse(v1CatalogText('classes.json')) as { entries: Entry[] }).entries;
const INCARNATION = 'druid-warden-of-the-elements-foundation';
const AURA = 'druid-warden-of-the-elements-specialization';
const DOMINION = 'druid-warden-of-the-elements-mastery';
const WRATHFUL = 'warlock-pact-of-the-wrathful-specialization';
const ELEMENTS = ['Fire', 'Earth', 'Water', 'Air'] as const;
const v1Feature = (entry: string, name: string): Feature =>
  structuredClone(classes.find(item => item.id === entry)!.features!.find(item => item.name === name)!);
const convert = (automation: unknown): Automation => convertV1Automation(structuredClone(automation), 'classes', '/automation');
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
/** v1's aura feature; the catalog names its element in `channelBenefit.auraElement` (the approved data change). */
const auraFeature = (element: string): Feature => v1Feature(AURA, `Elemental Aura: ${element}`);
/** The same feature without `auraElement`, as the catalog held it before the data change. */
const unnamedAura = (element: string): Feature => {
  const found = auraFeature(element);
  delete (found.automation!.channelBenefit as Record<string, unknown>).auraElement;
  return found;
};

function failure(fn: () => unknown): { path: string; code: string } {
  try { fn(); } catch (error) {
    expect(error).toBeInstanceOf(CatalogValidationError);
    const { path, code } = (error as CatalogValidationError).diagnostics[0];
    return { path, code };
  }
  throw new Error('converted');
}

const FAVOR: V1Automation = { classResourceOnly: true, resources: [{ id: 'favor', label: 'Favor', initial: 3 }] };

function sheet(features: Array<{ name: string; automation?: unknown }>, effects: ActiveEffect[] = []): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.vault = []; c.inventory = []; c.usage = {}; c.resources = {}; c.name = 'Ash';
  c.stress.on = 0; c.hope.on = 3;
  c.features = features.map(item => ({ source: 'Subclass', name: item.name, text: '', automation: structuredClone(item.automation) as V1Automation }));
  c.effects = structuredClone(effects);
  syncResources(c);
  syncAutomationState(c);
  return c;
}

function source(c: CharacterSheet, name: string): RuntimeSource {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  return sources.find(item => item.name === name)!;
}

async function run(c: CharacterSheet, name: string, ruleId: string) {
  const sources = sheetSources(c).sources;
  const ctx = { ...sheetContext(c, { sources }), createId: () => 'new' };
  const src = source(c, name);
  const result = await runRule(ctx, src, ruleId);
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  return { result, src };
}

async function blocker(c: CharacterSheet, name: string, ruleId: string): Promise<string | undefined> {
  const sources = sheetSources(c).sources;
  const src = source(c, name);
  return ruleBlocker(sheetContext(c, { sources }), src, rule(src.automation, ruleId));
}

/** The instance the G1 batch stores for an applyEffect operation (AutomationBatch.apply). */
function stored(op: { id: string; source: string; effect: unknown; params: unknown }, name: string): Record<string, unknown> {
  const { duration, ...definition } = structuredClone(op.effect) as Effect & Record<string, unknown>;
  // The source key is per sheet; the fixture names it after the feature.
  return { ...definition, id: op.id, until: duration, source: name, sourceActorId: 'a1', sourceKey: `feat:${name}`, params: op.params };
}

/** The v2 channel effect of the element, as the batch stores it from the converted channel action. */
async function channelEffect(element: string): Promise<ActiveEffect> {
  const incarnation = v1Feature(INCARNATION, `Elemental Incarnation: ${element}`);
  const c = sheet([{ name: incarnation.name, automation: convert(incarnation.automation) }]);
  const { result, src } = await run(c, incarnation.name, 'action-channel');
  return stored(result.operations.find(op => op.type === 'applyEffect') as never, src.name) as unknown as ActiveEffect;
}

const fixturePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/i7-parity.json', import.meta.url));
const pinned = () => JSON.parse(readFileSync(fixturePath, 'utf8'));

// ---- channel ----------------------------------------------------------------------------------------------------------------

describe('I7 channel actions', () => {
  it.each(ELEMENTS)('tags the %s channel effect with its element', element => {
    const converted = convert(v1Feature(INCARNATION, `Elemental Incarnation: ${element}`).automation);
    const step = rule(converted, 'action-channel').steps.find(item => item.type === 'applyEffect') as Extract<Rule['steps'][number], { type: 'applyEffect' }>;
    expect(step.effect).toMatchObject({ name: `Channeling: ${element}`, group: 'channel', tags: ['channel', `channel:${element}`] });
  });

  it('rejects a channel action that applies no channel effect, which v1 refuses after paying', () => {
    expect(failure(() => convert({ actions: [{ id: 'c', label: 'Channel', channel: 'Fire', cost: { stress: 1 } }] })))
      .toEqual({ path: '/automation/actions/0/channel', code: 'v1-ambiguous' });
    expect(failure(() => convert({ actions: [{ id: 'c', label: 'Channel', channel: 'Fire', aura: true }] })).path)
      .toBe('/automation/actions/0/aura');
    expect(failure(() => convert({ actions: [{ id: 'c', label: 'Channel', channel: 'Fire', target: 'ally' }] })).path)
      .toBe('/automation/actions/0/target');
  });

  it('pays and applies the channel effect as v1\'s channelElement, the v2 effect carrying its element tags', async () => {
    const incarnation = v1Feature(INCARNATION, 'Elemental Incarnation: Fire');
    // v1's channelElement (pinned in the fixture): one Stress and the channel effect.
    const v1Channel = pinned().dominion.v1Channel;
    const c2 = sheet([{ name: incarnation.name, automation: convert(incarnation.automation) }]);
    const { result } = await run(c2, incarnation.name, 'action-channel');
    expect(result.operations.filter(op => op.type === 'spend' || op.type === 'change').length).toBe(1);
    expect(result.state.actors[sheetContext(c2).actor].tracks.stress.marked).toBe(1);
    const applied = result.operations.filter(op => op.type === 'applyEffect');
    expect(applied.map(op => (op.effect as unknown as Effect).name)).toEqual([v1Channel.name]);
    expect(applied[0].effect).toMatchObject({ kind: v1Channel.kind, duration: v1Channel.until, group: v1Channel.group,
      tags: ['channel', 'channel:Fire'] });
  });

  it('reads tags the same inside a run and on the committed sheet; an untagged instance has none from its name', async () => {
    const probe: V1Automation = { actions: [{ id: 'probe', label: 'Probe', steps: [] }] };
    const converted = convert(probe);
    // A rule that reports what hasEffectTag answers inside the run.
    converted.rules.find(item => item.id === 'action-probe')!.steps.push({ type: 'report', text: '{a} {b} {c}', values: {
      a: { expr: 'hasEffectTag("channel:Water")' }, b: { expr: 'hasEffectTag("channel:Earth")' }, c: { expr: 'hasEffectTag("aura")' } } });
    const effects = [
      { id: 'v2w', key: 'Channeling: Water', name: 'Channeling: Water', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey',
        tags: ['channel', 'channel:Water'], params: {} },
      { id: 'v2', key: 'Channeling: Earth', name: 'Channeling: Earth', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey', params: {} },
      { id: 'v2t', key: 'Request', name: 'Request', kind: 'buff', until: 'manual', stacking: 'replaceKey', tags: ['aura'], params: {} },
    ] as unknown as ActiveEffect[];
    const c = sheet([{ name: 'Probe', automation: converted }], effects);
    const { result } = await run(c, 'Probe', 'action-probe');
    const queries = sheetContext(c).queries;
    const committed = ['channel:Water', 'channel:Earth', 'aura'].map(tag => String(queries.hasEffectTag!(tag))).join(' ');
    expect(result.reports).toEqual(['true false true']);
    expect(committed).toBe('true false true');
  });

});

// ---- channel benefits -------------------------------------------------------------------------------------------------------

describe('I7 channel benefits', () => {
  it.each(['Fire', 'Water', 'Air'])('converts the %s Dominion benefit to a host watch rule on its channel tag', element => {
    const v1 = v1Feature(DOMINION, `Elemental Dominion: ${element}`).automation!;
    const converted = convert(v1);
    const watch = rule(converted, 'channel-benefit');
    const tag = `hasEffectTag("channel:${element}")`;
    expect(watch.trigger).toEqual({ type: 'watch', condition: { expr: tag }, edge: 'enter' });
    expect(watch.steps).toHaveLength(1);
    const effect = (watch.steps[0] as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect;
    // v1's requiresEffect is always overridden by the live channel's name: the tag replaces it.
    expect(effect).toMatchObject({ name: v1.channelBenefit!.effect.name, stacking: 'replaceKey', while: { expr: tag } });
  });

  it('converts the Earth Dominion benefit with its mitigation as the benefit effect\'s damage.before rule (task L2c)', () => {
    const watch = rule(convert(v1Feature(DOMINION, 'Elemental Dominion: Earth').automation), 'channel-benefit');
    const effect = (watch.steps[0] as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect;
    expect(effect.automation!.rules.map(item => [item.id, item.trigger])).toEqual([
      ['mitigation-earth', { type: 'event', event: 'damage.before', activation: 'optional' }]]);
  });

  it.each(ELEMENTS)('converts the catalog\'s %s aura feature, which names its element', element => {
    expect(auraFeature(element).automation!.channelBenefit).toMatchObject({ element: 'aura', auraElement: element });
    const watch = rule(convert(auraFeature(element).automation), 'aura-benefit');
    expect(watch.trigger).toEqual({ type: 'watch', edge: 'enter',
      condition: { expr: `hasEffectTag("aura") && hasEffectTag("channel:${element}")` } });
    expect((watch.steps[0] as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect)
      .toMatchObject({ name: `Elemental Aura: ${element}`, group: 'aura', while: { expr: `hasEffectTag("channel:${element}")` } });
  });

  it('rejects a benefit whose effect has bindings (a v1 die), which would not be a host watch rule', () => {
    for (const element of ['aura', 'Fire']) {
      const benefit = { element, ...element === 'aura' && { auraElement: 'Fire' },
        effect: { name: 'X', kind: 'buff', die: { dice: '1d6' } } };
      expect(failure(() => convert({ channelBenefit: benefit })))
        .toEqual({ path: '/automation/channelBenefit/effect/die', code: 'v1-benefit-bindings' });
    }
  });

  it('needs auraElement for an aura benefit and converts it once named', () => {
    expect(failure(() => convert(unnamedAura('Fire').automation)))
      .toEqual({ path: '/automation/channelBenefit/element', code: 'v1-aura-element' });
    const converted = convert(auraFeature('Fire').automation);
    const watch = rule(converted, 'aura-benefit');
    expect(watch.trigger).toEqual({ type: 'watch', condition: { expr: 'hasEffectTag("aura") && hasEffectTag("channel:Fire")' }, edge: 'enter' });
    expect((watch.steps[0] as Extract<Rule['steps'][number], { type: 'applyEffect' }>).effect)
      .toMatchObject({ name: 'Elemental Aura: Fire', group: 'aura', duration: 'rest', while: { expr: 'hasEffectTag("channel:Fire")' } });
    expect(failure(() => convert({ channelBenefit: { element: 'Fire', auraElement: 'Fire', effect: { name: 'X', kind: 'buff' } } })).path)
      .toBe('/automation/channelBenefit/auraElement');
    expect(failure(() => convertV1Automation({ channelBenefit: { element: 'Fire', effect: { name: 'X', kind: 'buff' } } }, 'domain-cards', '/automation')).code)
      .toBe('v1-ambiguous');
  });
});

// ---- aura -------------------------------------------------------------------------------------------------------------------

describe('I7 aura action', () => {
  const aura = () => v1Feature(AURA, 'Elemental Aura');
  /** The aura action alone (grantsFeatures belongs to K4). */
  const auraAction = (): V1Automation => ({ uses: aura().automation!.uses, actions: aura().automation!.actions });

  it('blocks without a channel effect as v1\'s actionBlocker does, v2 channel', async () => {
    // v1's actionBlocker (retired, task M2): 'Channel an element first' without a channel effect.
    for (const channeled of [false, true]) {
      const v2 = sheet([{ name: 'Elemental Aura', automation: convert(auraAction()) }], channeled ? [await channelEffect('Earth')] : []);
      expect(await blocker(v2, 'Elemental Aura', 'action-use') ?? null).toBe(channeled ? null : 'Channel an element first');
    }
  });

  it('uses the once-per-rest use and applies the aura request the aura feature\'s watch rule replaces', async () => {
    const c = sheet([{ name: 'Elemental Aura', automation: convert(auraAction()) }], [await channelEffect('Fire')]);
    const { result } = await run(c, 'Elemental Aura', 'action-use');
    expect(result.operations.map(op => op.type)).toEqual(['use', 'applyEffect']);
    expect(result.operations[1]).toMatchObject({ effect: { key: 'Elemental Aura', group: 'aura', tags: ['aura'],
      while: { expr: 'hasEffectTag("channel")' } } });
    expect(result.state.actors[sheetContext(c).actor].effects.at(-1)).toMatchObject({ key: 'Elemental Aura', tags: ['aura'] });
  });
});

// ---- Menacing Reach ---------------------------------------------------------------------------------------------------------

type ReachCase = { name: string; weapons: Array<{ name: string; slot: string; range: string }>; active?: boolean;
  text?: string; v2Blocker?: string; v1HostError?: string };
const REACH_CASES: ReachCase[] = [
  { name: 'Melee to Very Close', weapons: [{ name: 'Longsword', slot: 'Primary', range: 'Melee' }],
    text: 'Longsword reach: Very Close (normally Melee). Ends after a successful attack with this weapon.' },
  { name: 'Close to Far', weapons: [{ name: 'Spear', slot: 'Primary', range: 'Close' }, { name: 'Dagger', slot: 'Secondary', range: 'Melee' }],
    text: 'Spear reach: Far (normally Close). Ends after a successful attack with this weapon.' },
  { name: 'Far to Very Far', weapons: [{ name: 'Longbow', slot: 'Primary', range: 'Far' }],
    text: 'Longbow reach: Very Far (normally Far). Ends after a successful attack with this weapon.' },
  { name: 'Very Far stays, case-insensitive', weapons: [{ name: 'Arcane Staff', slot: 'Primary', range: 'very far' }],
    text: 'Arcane Staff reach: Very Far (normally very far). Ends after a successful attack with this weapon.' },
  { name: 'no primary weapon', weapons: [{ name: 'Dagger', slot: 'Secondary', range: 'Melee' }],
    v2Blocker: 'Equip a primary weapon first', v1HostError: 'Equip a primary weapon first.' },
  { name: 'unknown range', weapons: [{ name: 'Whip', slot: 'Primary', range: 'Touch' }],
    v2Blocker: 'The primary weapon has no supported range.', v1HostError: 'The primary weapon has no supported range.' },
  { name: 'already active', weapons: [{ name: 'Longsword', slot: 'Primary', range: 'Melee' }], active: true,
    v2Blocker: 'Menacing Reach is already active', v1HostError: 'Menacing Reach is already active.' },
];

describe('I7 Menacing Reach', () => {
  const reach = () => v1Feature(WRATHFUL, 'Menacing Reach');
  const reachSheet = (item: ReachCase) => {
    const c = sheet([{ name: 'Favor', automation: convert(FAVOR) }, { name: 'Menacing Reach', automation: convert(reach().automation) }],
    item.active ? [{ id: 'mr', name: 'Menacing Reach', kind: 'buff', until: 'manual', source: 'Menacing Reach' } as ActiveEffect] : []);
    c.resources = { ...c.resources, favor: 12 };
    c.activeWeapons = item.weapons.map(weapon => ({ ...weapon, trait: 'Strength', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 })) as CharacterSheet['activeWeapons'];
    return c;
  };

  it('rejects what v1\'s host would resolve differently', () => {
    const base = { id: 'r', label: 'Reach', menacingReach: true, cost: { favor: 1 } };
    expect(failure(() => convert({ actions: [{ ...base, cost: { favor: 2 } }] })).path).toBe('/automation/actions/0/cost');
    expect(failure(() => convert({ actions: [{ ...base, steps: [] }] })).path).toBe('/automation/actions/0/steps');
    expect(failure(() => convert({ actions: [{ ...base, spendFavor: true }] })).code).toBe('v1-ambiguous');
  });

  it.each(REACH_CASES)('$name', async item => {
    const v2 = reachSheet(item);
    const found = await blocker(v2, 'Menacing Reach', 'action-use');
    // v1's sheet showed the primary-weapon and already-active blockers before sending; its host refused an unknown range.
    expect(found).toBe(item.v2Blocker);
    if (found) return;
    const { result } = await run(v2, 'Menacing Reach', 'action-use');
    const applied = result.operations.find(op => op.type === 'applyEffect')!;
    expect(applied.effect).toEqual({ key: 'Menacing Reach', name: 'Menacing Reach', kind: 'buff', duration: 'manual',
      stacking: 'replaceSource', text: item.text });
    expect(applied.params).toMatchObject({ weapon: item.weapons[0].name, normal: item.weapons[0].range });
    expect(result.reports).toEqual([item.text]);
    expect(result.state.pools).toMatchObject({ favor: 11 });
  });
});

// ---- the shared host fixture ------------------------------------------------------------------------------------------------

describe('I7 host fixture (read by I7HostTest and OnlineSessionServerTest)', () => {
  // The fixture's v1 parts were written from v1's real browser code, retired in task M2; they stay as pinned. The converter output
  // and the v2 batches are checked against it.
  it('pins the converter output beside v1\'s real results', async () => {
    const fixture = pinned();
    const dominion = ELEMENTS.map(element => v1Feature(DOMINION, `Elemental Dominion: ${element}`));
    expect(fixture.dominion.v1Features).toEqual(JSON.parse(JSON.stringify(dominion)));
    expect(fixture.dominion.v2Fire).toEqual(JSON.parse(JSON.stringify(convert(dominion[0].automation))));
    // v2: the Water channel action's effect as the batch stores it.
    expect(fixture.dominion.v2Channel).toEqual(JSON.parse(JSON.stringify(await channelEffect('Water'))));
    // v2: the aura request as the batch stores it.
    const aura = v1Feature(AURA, 'Elemental Aura');
    const auraRun = sheet([{ name: 'Elemental Aura', automation: convert({ uses: aura.automation!.uses, actions: aura.automation!.actions }) }],
      [await channelEffect('Fire')]);
    const { result: requestRun, src: auraSource } = await run(auraRun, 'Elemental Aura', 'action-use');
    const request = stored(requestRun.operations.find(op => op.type === 'applyEffect') as never, auraSource.name);
    expect(fixture.aura.request).toEqual(JSON.parse(JSON.stringify(request)));
    expect(fixture.aura.v2Fire).toEqual(JSON.parse(JSON.stringify(convert(auraFeature('Fire').automation))));
    expect(fixture.menacingReach).toEqual(JSON.parse(JSON.stringify(REACH_CASES)));
  });
});
