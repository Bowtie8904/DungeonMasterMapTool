// Effect tags (`Effect.tags`, `hasEffectTag`) for the Druid channel and its aura, and the weapon expressions (`weaponName`,
// `weaponRange`) with `{param}` effect text for the Warlock's Menacing Reach. The feature automation is frozen in
// test-support/fixtures/automation/effect-tags-and-weapon-expressions.json.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncResources, type ActiveEffect } from '../daggerheart/engine';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { runRule, type RuntimeSource } from './runtime';
import type { Automation, Effect, Rule } from './schema';
import { ruleBlocker } from '../daggerheart/automation/surfaces';
import FIXTURES from '../test-support/fixtures/automation/effect-tags-and-weapon-expressions.json';

/** A frozen feature automation (Elemental Incarnation, Elemental Aura's action, Favor, Menacing Reach, Probe). */
const frozen = (name: keyof typeof FIXTURES): Automation => structuredClone(FIXTURES[name]) as unknown as Automation;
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

/** The v2 channel effect of the element, as the batch stores it from the channel action. */
async function channelEffect(element: 'Fire' | 'Earth'): Promise<ActiveEffect> {
  const name = `Elemental Incarnation: ${element}` as const;
  const c = sheet([{ name, automation: frozen(name) }]);
  const { result, src } = await run(c, name, 'action-channel');
  return stored(result.operations.find(op => op.type === 'applyEffect') as never, src.name) as unknown as ActiveEffect;
}

// ---- channel ----------------------------------------------------------------------------------------------------------------

describe('channel actions', () => {
  it('pays and applies the channel effect, the effect carrying its element tags', async () => {
    const incarnation = { name: 'Elemental Incarnation: Fire' } as const;
    // One Stress and the channel effect.
    const channel = { name: 'Channeling: Fire', kind: 'buff', until: 'rest', group: 'channel' };
    const c2 = sheet([{ name: incarnation.name, automation: frozen(incarnation.name) }]);
    const { result } = await run(c2, incarnation.name, 'action-channel');
    expect(result.operations.filter(op => op.type === 'spend' || op.type === 'change').length).toBe(1);
    expect(result.state.actors[sheetContext(c2).actor].tracks.stress.marked).toBe(1);
    const applied = result.operations.filter(op => op.type === 'applyEffect');
    expect(applied.map(op => (op.effect as unknown as Effect).name)).toEqual([channel.name]);
    expect(applied[0].effect).toMatchObject({ kind: channel.kind, duration: channel.until, group: channel.group,
      tags: ['channel', 'channel:Fire'] });
  });

  it('reads tags the same inside a run and on the committed sheet; an untagged instance has none from its name', async () => {
    const probe = frozen('Probe');
    // A rule that reports what hasEffectTag answers inside the run.
    probe.rules.find(item => item.id === 'action-probe')!.steps.push({ type: 'report', text: '{a} {b} {c}', values: {
      a: { expr: 'hasEffectTag("channel:Water")' }, b: { expr: 'hasEffectTag("channel:Earth")' }, c: { expr: 'hasEffectTag("aura")' } } });
    const effects = [
      { id: 'v2w', key: 'Channeling: Water', name: 'Channeling: Water', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey',
        tags: ['channel', 'channel:Water'], params: {} },
      { id: 'v2', key: 'Channeling: Earth', name: 'Channeling: Earth', kind: 'buff', until: 'rest', group: 'channel', stacking: 'replaceKey', params: {} },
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
  /** The aura action alone (its use limit and action, without the granted features). */
  const auraAction = (): Automation => frozen('Elemental Aura');

  it('blocks without a channel effect', async () => {
    // 'Channel an element first' without a channel effect.
    for (const channeled of [false, true]) {
      const v2 = sheet([{ name: 'Elemental Aura', automation: auraAction() }], channeled ? [await channelEffect('Earth')] : []);
      expect(await blocker(v2, 'Elemental Aura', 'action-use') ?? null).toBe(channeled ? null : 'Channel an element first');
    }
  });

  it('uses the once-per-rest use and applies the aura request the aura feature\'s watch rule replaces', async () => {
    const c = sheet([{ name: 'Elemental Aura', automation: auraAction() }], [await channelEffect('Fire')]);
    const { result } = await run(c, 'Elemental Aura', 'action-use');
    expect(result.operations.map(op => op.type)).toEqual(['use', 'applyEffect']);
    expect(result.operations[1]).toMatchObject({ effect: { key: 'Elemental Aura', group: 'aura', tags: ['aura'],
      while: { expr: 'hasEffectTag("channel")' } } });
    expect(result.state.actors[sheetContext(c).actor].effects.at(-1)).toMatchObject({ key: 'Elemental Aura', tags: ['aura'] });
  });
});

// ---- Menacing Reach ---------------------------------------------------------------------------------------------------------

type ReachCase = { name: string; weapons: Array<{ name: string; slot: string; range: string }>; active?: boolean;
  text?: string; v2Blocker?: string };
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
    v2Blocker: 'Equip a primary weapon first' },
  { name: 'unknown range', weapons: [{ name: 'Whip', slot: 'Primary', range: 'Touch' }],
    v2Blocker: 'The primary weapon has no supported range.' },
  { name: 'already active', weapons: [{ name: 'Longsword', slot: 'Primary', range: 'Melee' }], active: true,
    v2Blocker: 'Menacing Reach is already active' },
];

describe('Menacing Reach', () => {
  const reachSheet = (item: ReachCase) => {
    const c = sheet([{ name: 'Favor', automation: frozen('Favor') }, { name: 'Menacing Reach', automation: frozen('Menacing Reach') }],
    item.active ? [{ id: 'mr', name: 'Menacing Reach', kind: 'buff', until: 'manual', source: 'Menacing Reach' } as ActiveEffect] : []);
    c.resources = { ...c.resources, favor: 12 };
    c.activeWeapons = item.weapons.map(weapon => ({ ...weapon, trait: 'Strength', damage: 'd8', damageType: 'phys', hands: 1, tier: 1 })) as CharacterSheet['activeWeapons'];
    return c;
  };

  it.each(REACH_CASES)('$name', async item => {
    const v2 = reachSheet(item);
    const found = await blocker(v2, 'Menacing Reach', 'action-use');
    // The primary-weapon, supported-range and already-active blockers come before any payment.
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
