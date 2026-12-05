// Effect tags (`Effect.tags`, `hasEffectTag`) for a channel effect and an aura that requires one, and the weapon expressions
// (`weaponName`, `weaponRange`) with `{param}` effect text for a reach effect. The features are those of the test catalog's
// test-class-channel-path-foundation.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncResources, type ActiveEffect } from '../daggerheart/engine';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { ruleBlocker } from '../daggerheart/automation/surfaces';
import { testEntry } from '../test-support/test-catalogs';

const PATH = testEntry<{ features: Array<{ name: string; automation: Automation }> }>('classes', 'test-class-channel-path-foundation');
const FIRE = 'Test Fire Channel', EARTH = 'Test Earth Channel', AURA = 'Test Channel Aura', FAVOR = 'Test Favor Pool', REACH = 'Test Reach';
/** A feature's automation of the test path (fresh copy). */
const feature = (name: string): Automation => structuredClone(PATH.features.find(item => item.name === name)!.automation);
/** A probe feature that only reports what its added steps answer. */
const probeAutomation = (): Automation => ({ rules: [{ id: 'action-probe', label: 'Probe', trigger: { type: 'action' }, steps: [],
  texts: { button: 'Probe', reportTitle: '{source} - Probe' } }] });
/** The `unavailable` text of a rule's require step whose condition mentions `needle`. */
const unavailable = (automation: Automation, ruleId: string, needle: string): string => (rule(automation, ruleId).steps
  .find(step => step.type === 'require' && JSON.stringify(step.when).includes(needle)) as { unavailable: string }).unavailable;
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;

function sheet(features: Array<{ name: string; automation?: unknown }>, effects: ActiveEffect[] = []): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.vault = []; c.inventory = []; c.usage = {}; c.resources = {}; c.name = 'Ash';
  c.stress.on = 0; c.hope.on = 3;
  c.features = features.map(item => ({ source: 'Subclass', name: item.name, text: '', automation: structuredClone(item.automation) as Automation }));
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

/** The instance the batch stores for an applyEffect operation (AutomationBatch.apply). */
function stored(op: { id: string; source: string; effect: unknown; params: unknown }, name: string): Record<string, unknown> {
  const { duration, ...definition } = structuredClone(op.effect) as Effect & Record<string, unknown>;
  // The source key is per sheet; the fixture names it after the feature.
  return { ...definition, id: op.id, until: duration, source: name, sourceActorId: 'a1', sourceKey: `feat:${name}`, params: op.params };
}

/** The channel effect of the element, as the batch stores it from the channel action. */
async function channelEffect(element: 'Fire' | 'Earth'): Promise<ActiveEffect> {
  const name = element === 'Fire' ? FIRE : EARTH;
  const c = sheet([{ name, automation: feature(name) }]);
  const { result, src } = await run(c, name, 'action-channel');
  return stored(result.operations.find(op => op.type === 'applyEffect') as never, src.name) as unknown as ActiveEffect;
}

// ---- channel ----------------------------------------------------------------------------------------------------------------

describe('channel actions', () => {
  it('pays and applies the channel effect, the effect carrying its element tags', async () => {
    // One Stress and the channel effect.
    const channel = { name: 'Test Channel: Fire', kind: 'buff', until: 'rest', group: 'channel' };
    const c2 = sheet([{ name: FIRE, automation: feature(FIRE) }]);
    const { result } = await run(c2, FIRE, 'action-channel');
    expect(result.operations.filter(op => op.type === 'spend' || op.type === 'change').length).toBe(1);
    expect(result.state.actors[sheetContext(c2).actor].tracks.stress.marked).toBe(1);
    const applied = result.operations.filter(op => op.type === 'applyEffect');
    expect(applied.map(op => (op.effect as unknown as Effect).name)).toEqual([channel.name]);
    expect(applied[0].effect).toMatchObject({ kind: channel.kind, duration: channel.until, group: channel.group,
      tags: ['channel', 'channel:Fire'] });
  });

  it('reads tags the same inside a run and on the committed sheet; an untagged instance has none from its name', async () => {
    const probe = probeAutomation();
    // A rule that reports what hasEffectTag answers inside the run.
    probe.rules.find(item => item.id === 'action-probe')!.steps.push({ type: 'report', text: '{a} {b} {c}', values: {
      a: { expr: 'hasEffectTag("channel:Water")' }, b: { expr: 'hasEffectTag("channel:Earth")' }, c: { expr: 'hasEffectTag("aura")' } } });
    const effects = [
      { id: 'v2w', key: 'Test Channel: Water', name: 'Test Channel: Water', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey',
        tags: ['channel', 'channel:Water'], params: {} },
      { id: 'v2', key: 'Test Channel: Earth', name: 'Test Channel: Earth', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey', params: {} },
      { id: 'v2t', key: 'Request', name: 'Request', kind: 'buff', until: 'manual', stacking: 'replaceKey', tags: ['aura'], params: {} },
    ] as unknown as ActiveEffect[];
    const c = sheet([{ name: 'Probe', automation: probe }], effects);
    const { result } = await run(c, 'Probe', 'action-probe');
    const queries = sheetContext(c).queries;
    const committed = ['channel:Water', 'channel:Earth', 'aura'].map(tag => String(queries.hasEffectTag!(tag))).join(' ');
    expect(result.reports).toEqual(['true false true']);
    expect(committed).toBe('true false true');
  });

});

// ---- aura -------------------------------------------------------------------------------------------------------------------

describe('aura action', () => {
  it('blocks without a channel effect', async () => {
    const needed = unavailable(feature(AURA), 'action-use', 'hasEffectTag');
    for (const channeled of [false, true]) {
      const v2 = sheet([{ name: AURA, automation: feature(AURA) }], channeled ? [await channelEffect('Earth')] : []);
      expect(await blocker(v2, AURA, 'action-use') ?? null).toBe(channeled ? null : needed);
    }
  });

  it('uses the once-per-rest use and applies the aura that lasts while a channel effect is held', async () => {
    const c = sheet([{ name: AURA, automation: feature(AURA) }], [await channelEffect('Fire')]);
    const { result } = await run(c, AURA, 'action-use');
    expect(result.operations.map(op => op.type)).toEqual(['use', 'applyEffect']);
    expect(result.operations[1]).toMatchObject({ effect: { key: 'Test Aura', group: 'aura', tags: ['aura'],
      while: { expr: 'hasEffectTag("channel")' } } });
    expect(result.state.actors[sheetContext(c).actor].effects.at(-1)).toMatchObject({ key: 'Test Aura', tags: ['aura'] });
  });
});

// ---- reach ------------------------------------------------------------------------------------------------------------------

/** The reach effect's text for a weapon, filled as its bindings fill it. */
const REACH_TEXT = (() => {
  const step = rule(feature(REACH), 'action-use').steps.find(item => item.type === 'applyEffect') as Extract<Rule['steps'][number], { type: 'applyEffect' }>;
  return step.effect.text!;
})();
const reachText = (weapon: string, range: string, normal: string) => REACH_TEXT.replace('{weapon}', weapon).replace('{range}', range).replace('{normal}', normal);
const reachBlocker = (needle: string) => unavailable(feature(REACH), 'action-use', needle);

type ReachCase = { name: string; weapons: Array<{ name: string; slot: string; range: string }>; active?: boolean;
  text?: string; v2Blocker?: string };
const REACH_CASES: ReachCase[] = [
  { name: 'Melee to Very Close', weapons: [{ name: 'Test Sword', slot: 'Primary', range: 'Melee' }], text: reachText('Test Sword', 'Very Close', 'Melee') },
  { name: 'Close to Far', weapons: [{ name: 'Test Spear', slot: 'Primary', range: 'Close' }, { name: 'Test Knife', slot: 'Secondary', range: 'Melee' }],
    text: reachText('Test Spear', 'Far', 'Close') },
  { name: 'Far to Very Far', weapons: [{ name: 'Test Bow', slot: 'Primary', range: 'Far' }], text: reachText('Test Bow', 'Very Far', 'Far') },
  { name: 'Very Far stays, case-insensitive', weapons: [{ name: 'Test Staff', slot: 'Primary', range: 'very far' }],
    text: reachText('Test Staff', 'Very Far', 'very far') },
  { name: 'no primary weapon', weapons: [{ name: 'Test Knife', slot: 'Secondary', range: 'Melee' }], v2Blocker: reachBlocker('weaponName') },
  { name: 'unknown range', weapons: [{ name: 'Test Whip', slot: 'Primary', range: 'Touch' }], v2Blocker: reachBlocker('weaponRange') },
  { name: 'already active', weapons: [{ name: 'Test Sword', slot: 'Primary', range: 'Melee' }], active: true, v2Blocker: reachBlocker('hasEffect') },
];

describe('reach effect from the primary weapon', () => {
  const reachSheet = (item: ReachCase) => {
    const c = sheet([{ name: FAVOR, automation: feature(FAVOR) }, { name: REACH, automation: feature(REACH) }],
    item.active ? [{ id: 'mr', name: 'Test Reach', kind: 'buff', until: 'manual', source: REACH } as ActiveEffect] : []);
    c.resources = { ...c.resources, 'test-favor': 12 };
    c.activeWeapons = item.weapons.map(weapon => ({ ...weapon, trait: 'Strength', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 })) as CharacterSheet['activeWeapons'];
    return c;
  };

  it.each(REACH_CASES)('$name', async item => {
    const v2 = reachSheet(item);
    const found = await blocker(v2, REACH, 'action-use');
    // The primary-weapon, supported-range and already-active blockers come before any payment.
    expect(found).toBe(item.v2Blocker);
    if (found) return;
    const { result } = await run(v2, REACH, 'action-use');
    const applied = result.operations.find(op => op.type === 'applyEffect')!;
    expect(applied.effect).toEqual({ key: 'Test Reach', name: 'Test Reach', kind: 'buff', duration: 'manual',
      stacking: 'replaceSource', text: item.text });
    expect(applied.params).toMatchObject({ weapon: item.weapons[0].name, normal: item.weapons[0].range });
    expect(result.reports).toEqual([item.text]);
    expect(result.state.pools).toMatchObject({ 'test-favor': 11 });
  });
});
