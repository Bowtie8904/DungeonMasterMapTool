// Linked grants: a grant whose `linked` effect reaches the party, and an effect that ends on the applying actor's Severe damage.
// The entries are the features of the test subclass `test-class-linked-path-foundation`. The host halves (LinkedGrants, the
// source damage producer) are LinkedGrantsTest.
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { mockCharacter, type CharacterSheet } from '../daggerheart/data';
import { derivedStats, syncDerived, type ActiveEffect } from '../daggerheart/engine';
import { sheetRollEvent } from '../daggerheart/sheet-roll-event';
import { testEntry } from '../test-support/test-catalogs';
import { loadCatalogSources } from './catalog';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { endEffects } from '../daggerheart/automation/lifecycle';
import type { Automation, Effect, Rule, Step } from './schema';
import { rollOptionViews } from '../daggerheart/automation/surfaces';

const ENTRY = 'test-class-linked-path-foundation';
const GRANT = 'Test Linked Grant';
const SEVERE = 'Test Source Severe Mark';

/** The automation of the test subclass's feature of that name. */
function feature(name: string): Automation {
  const entry = testEntry<{ features: Array<{ name: string; automation: Automation }> }>('classes', ENTRY);
  return entry.features.find(item => item.name === name)!.automation;
}

/** The effect the feature's first applyEffect step applies. */
function applied(name: string): Effect {
  const steps: Step[] = feature(name).rules.flatMap(rule => rule.steps);
  return (steps.find(item => item.type === 'applyEffect') as Extract<Step, { type: 'applyEffect' }>).effect;
}

/** A recipient's copy of a grant, as LinkedGrants stores it (the instance fields plus linkedFrom). */
function linkedCopy(grant: Effect, holder: string, grantId: string, sourceKey: string, source: string): Record<string, unknown> {
  const { duration, ...definition } = structuredClone(grant.linked!.effect);
  return { ...definition, id: `linked-${holder}:${grantId}`, until: duration, source, sourceActorId: holder, sourceKey, params: {},
    linkedFrom: `${holder}:${grantId}` };
}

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

/** The linked benefits' passive modifiers and roll options, read from the test entry. */
function declared(grant: Effect) {
  const rules = grant.linked!.effect.automation!.rules as Rule[];
  const modifiers = rules.flatMap(rule => rule.trigger.type === 'passive' ? rule.steps : [])
    .flatMap(step => step.type === 'modify' && typeof step.value === 'number' ? [{ stat: step.stat, value: step.value }] : []);
  const options = rules.filter(rule => rule.trigger.type === 'roll');
  return { modifiers, options };
}

describe('Linked grants (Effect.linked)', () => {
  it('a grant effect links its benefits to the party, and a catalog with it loads', () => {
    const grant = applied(GRANT);
    expect(grant.linked).toMatchObject({ to: 'party', effect: { duration: grant.duration } });
    const entry = { id: 'example', name: 'Example', automation: { rules: [{ id: 'use', label: 'Use', trigger: { type: 'action' },
      texts: { button: 'Use', reportTitle: 'Example - Use' }, steps: [{ type: 'applyEffect', effect: grant }] }] } };
    expect(loadCatalogSources({ format: 'dmmap-daggerheart', version: 2, category: 'classes', label: 'K2', entries: [entry] }).sources)
      .toEqual([{ path: '/entries/0/automation', entryId: 'example', name: 'Example' }]);
  });

  it('a recipient\'s copy gives the benefits\' totals and roll option, on matching rolls only', async () => {
    const grant = applied(GRANT);
    const benefits = grant.linked!.effect;
    const { modifiers, options } = declared(grant);
    expect(modifiers.map(item => item.stat).sort()).toEqual(['evasion', 'thresholds']);
    expect(options).toHaveLength(1);
    const c2 = holding(linkedCopy(grant, 'witch', 'grant', `feat:${GRANT}`, GRANT));
    const plain = sheet();
    syncDerived(plain);
    const base = derivedStats(plain);
    const by = (stat: string) => modifiers.find(item => item.stat === stat)!.value;
    expect(derivedStats(c2)).toEqual({ ...base, evasion: base.evasion + by('evasion'), major: base.major + by('thresholds'),
      severe: base.severe + by('thresholds') });
    const option = options[0];
    const value = (option.steps.find(step => step.type === 'rollModifier') as { value: number }).value;
    const defaultOn = option.trigger.type === 'roll' && option.trigger.defaultOn === true;
    const ctx = sheetContext(c2, { sources: sheetSources(c2).sources });
    const event = sheetRollEvent(c2, { tags: ['attack', 'action', 'trait:Agility'] });
    const views = (await rollOptionViews(ctx, sheetSources(c2).sources, event.roll, event.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === benefits.name);
    expect(views.map(view => [view.text, view.value, view.checked])).toEqual([[option.texts!.option, value, defaultOn]]);
    // Not offered on other rolls.
    const otherEvent = sheetRollEvent(c2, { tags: ['spellcast', 'action', 'trait:Presence'] });
    expect((await rollOptionViews(ctx, sheetSources(c2).sources, otherEvent.roll, otherEvent.meta, () => ({ actor: c2.name })))
      .filter(view => view.name === benefits.name)).toEqual([]);
  });
});

describe('Ends on the applying actor\'s Severe damage', () => {
  it('declares a damage.after end on the applying actor', () => {
    expect(applied(SEVERE).ends).toEqual([{ event: 'damage.after', actor: 'source', when: { expr: 'event.damage.severity >= 3' } }]);
  });

  it('the holder\'s own damage.after does not run it (the host runs it from the applying actor\'s damage notification)', () => {
    const { duration, ...definition } = applied(SEVERE);
    const c = holding({ ...definition, id: 'mark', until: duration, source: SEVERE, sourceActorId: 'me', sourceKey: `feat:${SEVERE}`, params: {} });
    const result = endEffects(c, { event: 'damage.after', data: { damage: { amount: 12, severity: 4, markedHp: 3, type: 'physical' } } });
    expect(result.ended).toEqual([]);
    expect(c.effects.map(effect => effect.name)).toEqual([definition.name]);
  });
});
