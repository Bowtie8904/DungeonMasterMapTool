// Task K4 (the party downtime remainder): v1 `Automation.partyDowntime` -> two host-applied watch rules and a manual grant effect whose
// `linked {to: party}` effect carries the source's downtime actions, which the rest dialog lists for every member (RD1). v1 gave the
// other party sheets an effect with a copy of the actions (WarriorAutomation.synchronizeDowntime), so the recipient's rest is
// compared with it. The host half is K4HostTest on the fixture this test pins (k4-party-downtime.json).
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import type { Automation as V1Automation } from '../daggerheart/engine';
import { syncDerived } from '../daggerheart/engine';
import { resolveRest, restSlots } from '../daggerheart/rest';
import { loadCatalogSources } from './catalog';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { holdBackRuleReason } from './hold-back';
import { isHostWatch } from './lifecycle';
import type { Automation, Effect, Rule } from './schema';
import { INVENTORY } from './inventory';

type Entry = { id: string; name: string; features?: Array<{ name: string; automation?: V1Automation }> };
const ENTRY = 'warrior-call-of-the-slayer-mastery';
const v1Entry = (JSON.parse(v1CatalogText('classes')).entries as Entry[]).find(item => item.id === ENTRY)!;
const feature = v1Entry.features![0];
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k4-party-downtime.json', import.meta.url));

const convert = (automation: unknown, category: Parameters<typeof convertV1Automation>[1] = 'classes', name: string | undefined = feature.name) =>
  convertV1Automation(structuredClone(automation), category, '/automation', new Map(), undefined, name) as unknown as Automation;
const converted = (): Automation => convert(feature.automation);
const rule = (automation: Automation, id: string): Rule => automation.rules.find(item => item.id === id)!;
const grantOf = (automation: Automation): Effect => (rule(automation, 'party-downtime-grant').steps[0] as { effect: Effect }).effect;

describe('K4 partyDowntime -> a linked grant of the source\'s downtime actions', () => {
  it('keeps two host-applied watch rules in the source and moves the actions into the linked effect', () => {
    const automation = converted();
    expect(automation.rules.map(item => item.id)).toEqual(['party-downtime-grant', 'party-downtime-revoke']);
    expect(rule(automation, 'party-downtime-grant').trigger).toEqual({ type: 'watch', condition: { expr: 'true' }, edge: 'enter' });
    expect(rule(automation, 'party-downtime-grant').condition).toEqual({ expr: '!hasEffect("Martial Preparation (party)")' });
    expect(rule(automation, 'party-downtime-revoke').trigger).toEqual({ type: 'watch', condition: { expr: 'true' }, edge: 'exit' });
    expect(rule(automation, 'party-downtime-revoke').steps).toEqual([{ type: 'removeEffect', key: 'Martial Preparation (party)', fromSource: true }]);
    expect(automation.rules.every(isHostWatch)).toBe(true);
    const grant = grantOf(automation);
    expect(grant).toMatchObject({ key: 'Martial Preparation (party)', kind: 'buff', duration: 'manual', stacking: 'replaceKey', linked: { to: 'party' } });
    const linked = grant.linked!.effect;
    expect(linked).toMatchObject({ key: 'Martial Preparation', name: 'Martial Preparation', kind: 'buff', duration: 'manual', stacking: 'replaceKey' });
    // The action is a downtime action of the effect (the source keeps none of its own, so its owner's own copy offers the move once).
    const actions = linked.automation!.rules.filter(item => item.trigger.type === 'action');
    expect(actions).toHaveLength(1);
    expect(actions[0].trigger).toEqual({ type: 'action', timing: 'downtime', visibility: 'sheet' });
    expect(actions[0].label).toBe('Train together: gain a d6 Slayer Die');
  });

  it('rejects what v1\'s host would not share', () => {
    const invalid = (automation: unknown, path: string, category?: Parameters<typeof convertV1Automation>[1], name?: string | null) => {
      try {
        convert(automation, category, name === null ? '' : name);
      } catch (error) {
        expect(error).toBeInstanceOf(CatalogValidationError);
        expect((error as CatalogValidationError).diagnostics).toContainEqual(expect.objectContaining({ path, code: 'v1-ambiguous' }));
        return;
      }
      throw new Error(`Expected a rejection at ${path}`);
    };
    const action = { id: 'train', label: 'Train', timing: 'downtime', steps: [{ op: 'gain', resource: 'hope', amount: 1 }] };
    invalid({ partyDowntime: true, actions: [action] }, '/automation/partyDowntime', 'items');
    invalid({ partyDowntime: true, actions: [action] }, '/automation/partyDowntime', 'classes', null);
    invalid({ partyDowntime: false, actions: [action] }, '/automation/partyDowntime');
    invalid({ partyDowntime: true }, '/automation/actions');
    invalid({ partyDowntime: true, actions: [{ ...action, timing: 'action' }] }, '/automation/actions');
    invalid({ partyDowntime: true, actions: [action], conditionalActions: [action] }, '/automation/conditionalActions');
  });

  it('is rejected on a v1 effect as the copy v1\'s host writes, never authored', () => {
    try {
      convert({ actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'Copy', kind: 'buff', partyDowntimeGrant: true } }] }] });
    } catch (error) {
      expect((error as CatalogValidationError).diagnostics).toContainEqual(expect.objectContaining({
        path: '/automation/actions/0/steps/0/effect/partyDowntimeGrant', code: 'v1-unsupported' }));
      return;
    }
    throw new Error('Expected a rejection');
  });
});

/** The effect the host's `LinkedGrants` stores on a party sheet for the grant (K2), as the recipient's own copy. */
function linkedCopy(): Record<string, unknown> {
  const { duration, ...linked } = grantOf(converted()).linked!.effect;
  return { ...structuredClone(linked), id: 'linked-warrior:grant-1', until: duration, source: 'Martial Preparation', sourceActorId: 'warrior',
    sourceKey: 'feat:Martial Preparation', params: {}, linkedFrom: 'warrior:grant-1' };
}
/** The effect v1's host stored on every other sheet (WarriorAutomation.synchronizeDowntime). */
function v1Grant(): Record<string, unknown> {
  return { id: 'party-martial-preparation', name: 'Martial Preparation', kind: 'buff', until: 'manual', partyDowntimeGrant: true, sourceActorId: 'warrior',
    source: 'Martial Preparation', text: 'Martial Preparation', actions: structuredClone(feature.automation!.actions) };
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

describe('K4 a party member\'s rest', () => {
  it('lists the shared move as v1 did and gives the same Slayer Die', () => {
    const v1 = recipient(v1Grant());
    const v2 = recipient(linkedCopy());
    const labels = (c: CharacterSheet) => restSlots(c, 'long').map(slot => [slot.label, slot.moves.map(move => move.label)]);
    expect(labels(v2)).toEqual(labels(v1));
    const label = 'Martial Preparation: Train together: gain a d6 Slayer Die';
    for (const kind of ['short', 'long'] as const) expect(restSlots(v2, kind)[0].moves.map(move => move.label)).toContain(label);
    const pick = (c: CharacterSheet) => [{ move: restSlots(c, 'long')[0].moves.find(move => move.label === label)!.id }, { move: '' }];
    const r1 = resolveRest(v1, 'long', pick(v1), {}, () => 3);
    const r2 = resolveRest(v2, 'long', pick(v2), {}, () => 3);
    // A member without Slayer Dice gets the Slayer Die effect (v1's fallbackEffect); the copy is the rest's, so it stays until used.
    const effects = (c: CharacterSheet) => c.effects.filter(effect => effect.name === 'Martial Preparation: Slayer Die')
      .map(effect => [effect.name, effect.kind, effect.until, effect.text]);
    expect(effects(v2)).toEqual(effects(v1));
    expect(effects(v2)).toHaveLength(1);
    expect(r2.lines.map(line => line.replace(/gained /, ''))).toEqual(r1.lines.map(line => line.replace(/gained /, '')));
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

describe('K4 the Slayer mastery entry', () => {
  it('converts, and stays v1 only until the Slayer foundation\'s session pool converts (RD3)', () => {
    const raw = JSON.parse(v1CatalogText('classes')) as Record<string, unknown>;
    expect(loadCatalogSources({ ...raw, entries: [v1Entry] }).legacy).toEqual([]);
    expect(holdBackRuleReason(v1Entry)).toContain('ResourceDef.session/sessionHope convert (task RD3)');
    // The live catalog keeps the v1 original for the mastery (and so for a stored copy: the same rule holds it).
    const live = (JSON.parse(liveCatalogText('classes')).entries as Entry[]).find(item => item.id === ENTRY)!;
    expect(Object.hasOwn(live.features![0].automation as object, 'rules')).toBe(false);
    expect(holdBackRuleReason({ name: feature.name, automation: feature.automation })).toBeDefined();
    // Only a source that falls back from a pool another source defines is held: the same grant without the fallback is not.
    const plain = structuredClone(v1Entry);
    plain.features![0].automation!.actions![0].steps = [{ op: 'gain', resource: 'hope', amount: 1 }];
    expect(holdBackRuleReason(plain)).toBeUndefined();
  });

  it('marks the two rows converted by task K', () => {
    for (const field of ['Automation.partyDowntime', 'EffectDef.partyDowntimeGrant']) {
      expect(INVENTORY[field].converts, field).toBe(true);
      expect(INVENTORY[field].convertedBy, field).toBe('K');
    }
  });

  it('pins the converted source and the grant\'s copy the host tests read (k4-party-downtime.json)', () => {
    const automation = converted();
    const out = {
      description: 'Written by web/src/automation-v2/k4-party-downtime.test.ts: the converter output of the Slayer mastery\'s Martial Preparation '
        + '(a feature whose automation holds the watch rules of its party downtime grant), the grant effect the host applies from them, and the '
        + 'copy K2\'s LinkedGrants stores on a party sheet, as the browser\'s rest reads it. Asserted by K4HostTest.',
      automation, grant: grantOf(automation), copy: linkedCopy(), v1: feature.automation,
    };
    if (process.env.K4_FIXTURE_OUT) writeFileSync(FIXTURE, `${JSON.stringify(out, null, 1)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(out)));
  });
});
