// Party downtime: two host-applied watch rules and a manual grant effect whose `linked {to: party}` effect carries the source's
// downtime action, which the rest dialog lists for every member. The source is "Test Party Drill" of the test subclass
// `test-class-drill-path-foundation`. The host half is MartialPreparationGrantsTest on the fixture this test writes
// (k4-party-downtime.json, `UPDATE_PARTY_DOWNTIME_FIXTURE=1`): the feature's automation, its grant and the party member's copy.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { sharedText } from '../daggerheart/text-catalog';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { resolveRest, restSlots } from '../daggerheart/rest';
import { testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry } from '../daggerheart/compendium';
import type { Automation, Effect, Rule } from './schema';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k4-party-downtime.json', import.meta.url));

const FEATURE = testEntry<CompendiumEntry>('classes', 'test-class-drill-path-foundation').features![0];
const converted = (): Automation => structuredClone(FEATURE.automation) as Automation;
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const grantOf = (automation: Automation): Effect => (rule(automation, 'party-downtime-grant').steps[0] as { effect: Effect }).effect;
/** The party member's copy (a rest move source named after it), its downtime action and the effect a member without the dice pool gets from it. */
const SHARED = grantOf(converted()).linked!.effect;
const ACTION = SHARED.automation!.rules.find(item => item.trigger.type === 'action')!;
const DIE = ((ACTION.steps[0] as { else: Array<{ effect: Effect }> }).else[0]).effect;
/** The rest move's label: the copy, then the action's button. */
const MOVE = `${SHARED.name}: ${ACTION.label}`;

/** The effect the host's `LinkedGrants` stores on a party sheet for the grant, as the recipient's own copy. */
function linkedCopy(): Record<string, unknown> {
  const { duration, ...linked } = grantOf(converted()).linked!.effect;
  return { ...structuredClone(linked), id: 'linked-holder:grant-1', until: duration, source: FEATURE.name, sourceActorId: 'holder',
    sourceKey: `feat:${FEATURE.name}`, params: {}, linkedFrom: 'holder:grant-1' };
}
function recipient(effect: Record<string, unknown>): CharacterSheet {
  const c = emptyCharacter('Ally');
  c.className = 'Test Class';
  c.mancer = { done: true };
  c.level = 3;
  c.hp.slots = 6; c.stress.slots = 6; c.hope.slots = 6; c.hope.on = 2;
  c.effects.push(effect as never);
  syncAutomationState(c);
  syncDerived(c);
  return c;
}

describe('A party member\'s rest', () => {
  it('lists the shared move and gives the die effect', () => {
    const v2 = recipient(linkedCopy());
    const labels = (c: CharacterSheet) => restSlots(c, 'long').map(slot => [slot.label, slot.moves.map(move => move.label)]);
    const moves = [...['prepare', 'prepareGroup', 'tendAll', 'stressAll', 'repairAll', 'project'].map(move => sharedText(`rest.move.${move}`)), MOVE];
    expect(labels(v2)).toEqual([1, 2].map(number => [sharedText('rest.slot.move', { number }), moves]));
    for (const kind of ['short', 'long'] as const) expect(restSlots(v2, kind)[0].moves.map(move => move.label)).toContain(MOVE);
    const pick = (c: CharacterSheet) => [{ move: restSlots(c, 'long')[0].moves.find(move => move.label === MOVE)!.id }, { move: '' }];
    const r2 = resolveRest(v2, 'long', pick(v2), {}, () => 3);
    // A member without the dice pool gets the die effect (the fallback effect); the copy is the rest's, so it stays until used.
    const effects = (c: CharacterSheet) => c.effects.filter(effect => effect.name === DIE.name)
      .map(effect => [effect.name, effect.kind, effect.until, effect.text]);
    expect(effects(v2)).toEqual([[DIE.name, 'buff', 'manual', DIE.text]]);
    const title = sharedText('rest.ruleTitle', { source: SHARED.name, label: ACTION.label });
    expect(r2.lines).toEqual([sharedText('rest.ruleLine', { title, lines: sharedText('report.effect.gained', { effect: DIE.name }) })]);
  });

  it('lists the move once for its owner, who holds the grant and its own copy', () => {
    const owner = recipient(linkedCopy());
    owner.features.push({ name: FEATURE.name, source: 'Subclass', text: '', automation: converted() as never });
    owner.effects.push({ id: 'grant-1', ...(() => { const { duration, ...grant } = structuredClone(grantOf(converted())); return { ...grant, until: duration }; })(),
      source: FEATURE.name, sourceActorId: 'holder', sourceKey: `feat:${FEATURE.name}`, params: {} } as never);
    syncAutomationState(owner);
    const moves = restSlots(owner, 'long')[0].moves.map(move => move.label).filter(label => label.startsWith(SHARED.name));
    expect(moves).toEqual([MOVE]);
  });
});

describe('The party downtime fixture', () => {
  it('pins the source, grant and copy the host test reads (k4-party-downtime.json)', () => {
    const automation = converted();
    const out = {
      description: 'Written by web/src/automation/party-downtime.test.ts (UPDATE_PARTY_DOWNTIME_FIXTURE=1) from the test catalog feature '
        + '"Test Party Drill" (a feature whose automation holds the watch rules of its party downtime grant), the grant effect the host applies '
        + 'from them, and the copy LinkedGrants stores on a party sheet, as the browser\'s rest reads it. Asserted by MartialPreparationGrantsTest.',
      name: FEATURE.name, automation, grant: grantOf(automation), copy: linkedCopy(),
    };
    if (process.env.UPDATE_PARTY_DOWNTIME_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(out, null, 1)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(out)));
  });
});
