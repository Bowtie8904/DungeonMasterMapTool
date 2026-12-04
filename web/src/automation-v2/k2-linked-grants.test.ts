// Linked grants: Circle of Power and Moonbeam apply a grant whose `linked` effect reaches the party, and Patron’s Mantle and
// Blood Maledict end on the applying actor's Severe damage. The host halves (LinkedGrants, the source damage producer) are
// LinkedGrantsTest.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { derivedStats, syncDerived, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { loadCatalogSources } from './catalog';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { endEffects } from '../daggerheart/automation/lifecycle';
import type { Automation, Effect, Step } from './schema';
import { rollOptionViews } from '../daggerheart/automation/surfaces';

/** The automation of the first class feature of that name in the maintained catalog. */
function feature(name: string): Automation {
  let found: Automation | undefined;
  const walk = (node: unknown): void => {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) { node.forEach(walk); return; }
    const record = node as Record<string, unknown>;
    if (!found && record.name === name && record.automation) found = record.automation as Automation;
    Object.values(record).forEach(walk);
  };
  walk(liveCatalog('classes'));
  if (!found) throw new Error(`No feature ${name}`);
  return structuredClone(found);
}

/** The effect the feature's first applyEffect step applies. */
function applied(name: string): { v2: Effect } {
  const automation = feature(name);
  const steps: Step[] = [];
  const walk = (list: readonly Step[]) => list.forEach(step => { steps.push(step); if (step.type === 'branch') { walk(step.then); walk(step.else ?? []); } });
  for (const rule of automation.rules) walk(rule.steps);
  const step = steps.find((item): item is Extract<Step, { type: 'applyEffect' }> => item.type === 'applyEffect')!;
  return { v2: step.effect };
}

/** A recipient's copy of a grant, as LinkedGrants stores it (the instance fields plus linkedFrom). */
function linkedCopy(grant: Effect, holder: string, grantId: string, sourceKey: string, source: string): Record<string, unknown> {
  const { duration, ...definition } = structuredClone(grant.linked!.effect);
  return { ...definition, id: `linked-${holder}:${grantId}`, until: duration, source, sourceActorId: holder, sourceKey, params: {},
    linkedFrom: `${holder}:${grantId}` };
}

/** The linked benefits of each kind: their name, modifiers and the one roll option a recipient sees. */
const LINKED: Record<string, Record<string, unknown>> = {
  circle: { name: 'Circle of Power benefits', kind: 'buff', until: 'rest', witchLinked: 'circle', source: 'Circle of Power',
    text: '+2 damage thresholds, +2 Evasion, and +2 attack rolls while within the Circle of Power. '
      + 'Remove these benefits manually when you leave the circle; a new activation grants them again.',
    modifiers: [{ stat: 'thresholds', value: 2 }, { stat: 'evasion', value: 2 }],
    rollOptions: [{ id: 'circle', label: 'Circle of Power', roll: 'attack', value: 2, defaultOn: true }] },
  moonbeam: { name: 'Moonbeam benefits', kind: 'buff', until: 'scene', witchLinked: 'moonbeam', source: 'Moonbeam',
    text: '+1 Spellcast while within the Close-range moonlight, and you can see through illusions. '
      + 'Remove these benefits manually when you leave the moonlight.',
    rollOptions: [{ id: 'moonbeam', label: 'Moonbeam', roll: 'spellcast', value: 1, defaultOn: true }] },
};
const GRANTS = [{ kind: 'circle', feature: 'Circle of Power' }, { kind: 'moonbeam', feature: 'Moonbeam' }] as const;
const SEVERE = ['Patron’s Mantle', 'Blood Maledict'];

function sheet(): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.loadout = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.activeWeapons = []; c.hp.on = 0; c.stress.on = 0; c.hope.on = 2; c.armorTrack.on = 0;
  return c;
}

function holding(effect: Record<string, unknown>): CharacterSheet {
  const c = sheet();
  c.effects.push(structuredClone(effect) as unknown as ActiveEffect);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('Linked grants (Effect.linked)', () => {
  it('Circle of Power and Moonbeam apply a grant effect that links the benefits to the party', () => {
    const circle = applied('Circle of Power').v2;
    expect(circle).toMatchObject({ key: 'Circle of Power', duration: 'rest', stacking: 'replaceKey',
      while: { expr: 'resources["circle-of-power"] > 0' }, linked: { to: 'party', effect: { key: 'Circle of Power benefits', duration: 'rest' } } });
    const moon = applied('Moonbeam').v2;
    expect(moon).toMatchObject({ key: 'Moonbeam source', duration: 'scene', linked: { to: 'party', effect: { name: 'Moonbeam benefits', duration: 'scene' } } });
    expect(moon.linked!.effect.automation!.rules.map(rule => rule.id)).toEqual(['option-moonbeam']);
    // A catalog with the grant loads (validates).
    const entry = { id: 'example', name: 'Example', automation: { rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' },
      texts: { button: 'Use', reportTitle: 'Example - Use' }, steps: [{ type: 'applyEffect', effect: circle }] }] } };
    expect(loadCatalogSources({ format: 'dmmap-daggerheart', version: 2, category: 'classes', label: 'K2', entries: [entry] }).sources)
      .toEqual([{ path: '/entries/0/automation', entryId: 'example', name: 'Example' }]);
  });

  it.each(GRANTS.map(grant => [grant.kind, grant] as const))('%s: a recipient\'s copy gives the benefits\' totals and roll option', async (kind, { feature }) => {
    const grant = applied(feature).v2;
    const c2 = holding(linkedCopy(grant, 'witch', 'grant', 'feat:' + feature, feature));
    const plain = sheet();
    syncDerived(plain);
    const base = derivedStats(plain);
    expect(derivedStats(c2)).toEqual(kind === 'circle' ? { ...base, evasion: base.evasion + 2, major: base.major + 2, severe: base.severe + 2 } : base);
    const tags = kind === 'circle' ? ['attack', 'action', 'trait:Agility'] : ['spellcast', 'action', 'trait:Presence'];
    const expected = (LINKED[kind].rollOptions as { label: string; value: number; defaultOn: boolean }[]).map(option => [option.label, option.value, option.defaultOn]);
    expect(expected).toHaveLength(1);
    const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
    const event = sheetRollEvent(c2, { tags });
    const views = (await rollOptionViews(ctx, sheetSources(c2).sources, event.roll, event.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === LINKED[kind].name);
    expect(views.map(view => [view.text, view.value, view.checked]))
      .toEqual(expected);
    // Not offered on other rolls.
    const other = kind === 'circle' ? ['spellcast', 'action', 'trait:Presence'] : ['attack', 'action', 'trait:Agility'];
    const otherEvent = sheetRollEvent(c2, { tags: other });
    expect((await rollOptionViews(ctx, sheetSources(c2).sources, otherEvent.roll, otherEvent.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === LINKED[kind].name)).toEqual([]);
  });
});

describe('Ends on the applying actor\'s Severe damage', () => {
  it.each(SEVERE.map(name => [name]))('%s: ends on the applying actor\'s Severe damage', name => {
    const { v2 } = applied(name);
    expect(v2.ends).toEqual([{ event: 'damage.after', actor: 'source', when: { expr: 'event.damage.severity >= 3' } }]);
    expect(v2.stacking).toBe('replaceKey');
  });

  it('the holder\'s own damage.after does not run it (the host runs it from the applying actor\'s damage notification)', () => {
    const { v2 } = applied('Blood Maledict');
    const { duration, ...definition } = v2;
    const c = holding({ ...definition, id: 'maledict', until: duration, source: 'Blood Maledict', sourceActorId: 'me', sourceKey: 'feat:Blood Maledict', params: {} });
    const result = endEffects(c, { event: 'damage.after', data: { damage: { amount: 12, severity: 4, markedHp: 3, type: 'physical' } } });
    expect(result.ended).toEqual([]);
    expect(c.effects.map(effect => effect.name)).toEqual(['Blood Maledict']);
  });
});
