/// Party downtime: two host-applied watch rules and a manual grant effect whose `linked {to: party}` effect carries the source's
// downtime actions, which the rest dialog lists for every member. The host half is K4HostTest on the fixture this test checks
// (k4-party-downtime.json). The Slayer mastery's automation is a frozen fixture (test-support/fixtures/automation/k4-party-downtime.json): the host
// fixture carries it verbatim.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText } from '../test-support/catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { resolveRest, restSlots } from '../daggerheart/rest';
import type { Automation, Effect, Rule } from './schema';
import FIXTURES from '../test-support/fixtures/automation/k4-party-downtime.json';

type Entry = { id: string; name: string; features?: Array<{ name: string; automation?: unknown }> };
const ENTRY = 'warrior-call-of-the-slayer-mastery';
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k4-party-downtime.json', import.meta.url));

const converted = (): Automation => structuredClone(FIXTURES['Martial Preparation']) as unknown as Automation;
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const grantOf = (automation: Automation): Effect => (rule(automation, 'party-downtime-grant').steps[0] as { effect: Effect }).effect;

/** The effect the host's `LinkedGrants` stores on a party sheet for the grant, as the recipient's own copy. */
function linkedCopy(): Record<string, unknown> {
  const { duration, ...linked } = grantOf(converted()).linked!.effect;
  return { ...structuredClone(linked), id: 'linked-warrior:grant-1', until: duration, source: 'Martial Preparation', sourceActorId: 'warrior',
    sourceKey: 'feat:Martial Preparation', params: {}, linkedFrom: 'warrior:grant-1' };
}
function recipient(effect: Record<string, unknown>): CharacterSheet {
  const c = emptyCharacter('Ally');
  c.className = 'Wizard';
  c.mancer = { done: true };
  c.level = 3;
  c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.hope.on = 2;
  c.effects.push(effect as never);
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

describe('A party member\'s rest', () => {
  it('lists the shared move and gives the Slayer Die', () => {
    const v2 = recipient(linkedCopy());
    const labels = (c: CharacterSheet) => restSlots(c, 'long').map(slot => [slot.label, slot.moves.map(move => move.label)]);
    const label = 'Martial Preparation: Train together: gain a d6 Slayer Die';
    const moves = ['Prepare (alone): gain 1 Hope', 'Prepare (with others): gain 2 Hope', 'Tend to All Wounds (clear all HP)', 'Clear All Stress',
      'Repair All Armor', 'Work on a Project', label];
    expect(labels(v2)).toEqual([['Move 1', moves], ['Move 2', moves]]);
    for (const kind of ['short', 'long'] as const) expect(restSlots(v2, kind)[0].moves.map(move => move.label)).toContain(label);
    const pick = (c: CharacterSheet) => [{ move: restSlots(c, 'long')[0].moves.find(move => move.label === label)!.id }, { move: '' }];
    const r2 = resolveRest(v2, 'long', pick(v2), {}, () => 3);
    // A member without Slayer Dice gets the Slayer Die effect (the fallback effect); the copy is the rest's, so it stays until used.
    const effects = (c: CharacterSheet) => c.effects.filter(effect => effect.name === 'Martial Preparation: Slayer Die')
      .map(effect => [effect.name, effect.kind, effect.until, effect.text]);
    expect(effects(v2)).toEqual([['Martial Preparation: Slayer Die', 'buff', 'manual', 'Spend this d6 Slayer Die on one attack or damage roll.']]);
    expect(r2.lines.map(line => line.replace(/gained /, ''))).toEqual([`${label}: Martial Preparation: Slayer Die`]);
  });

  it('lists the move once for its owner, who holds the grant and its own copy', () => {
    const owner = recipient(linkedCopy());
    owner.className = 'Warrior';
    owner.features.push({ name: 'Martial Preparation', source: 'Subclass mastery', text: '', automation: converted() as never });
    owner.effects.push({ id: 'grant-1', ...(() => { const { duration, ...grant } = structuredClone(grantOf(converted())); return { ...grant, until: duration }; })(),
      source: 'Martial Preparation', sourceActorId: 'warrior', sourceKey: 'feat:Martial Preparation', params: {} } as never);
    syncAutomationState(owner);
    const moves = restSlots(owner, 'long')[0].moves.map(move => move.label).filter(label => label.startsWith('Martial Preparation'));
    expect(moves).toEqual(['Martial Preparation: Train together: gain a d6 Slayer Die']);
  });
});

describe('The Slayer mastery entry', () => {
  it('is v2 in the maintained catalog, as is the foundation it shares the Slayer Dice pool with', () => {
    const live = (JSON.parse(liveCatalogText('classes')).entries as Entry[]).find(item => item.id === ENTRY)!;
    expect(Object.hasOwn(live.features![0].automation as object, 'rules')).toBe(true);
    // The foundation is v2 too, so the fallback's pool step has a v2 definer on a live sheet.
    const foundation = (JSON.parse(liveCatalogText('classes')).entries as Entry[]).find(item => item.id === 'warrior-call-of-the-slayer-foundation')!;
    expect(Object.hasOwn(foundation.features![0].automation as object, 'rules')).toBe(true);
  });

  it('matches the source, grant and copy the host tests read (k4-party-downtime.json)', () => {
    const automation = converted();
    const pinned = JSON.parse(readFileSync(FIXTURE, 'utf8')) as Record<string, unknown>;
    const out = {
      description: 'Written by web/src/automation-v2/k4-party-downtime.test.ts: the converter output of the Slayer mastery\'s Martial Preparation '
        + '(a feature whose automation holds the watch rules of its party downtime grant), the grant effect the host applies from them, and the '
        + 'copy K2\'s LinkedGrants stores on a party sheet, as the browser\'s rest reads it. Asserted by K4HostTest.',
      automation, grant: grantOf(automation), copy: linkedCopy(),
    };
    // `v1` is the host test's own input for its v1 path; this test does not produce it.
    expect(pinned).toEqual(JSON.parse(JSON.stringify({ ...out, v1: pinned.v1 })));
  });
});
