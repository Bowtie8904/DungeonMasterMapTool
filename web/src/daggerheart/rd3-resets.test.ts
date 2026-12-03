// RD3: resets and rest-coupled state. v1's automaticRestUse spells (Disintegration Wave, Sensory Projection, the Book of Homet's
// Pass Through, Teleport and Runic Lock of the Book of Vagras) spend their rest use by themselves on the card's own Spellcast roll;
// the converted entries run the same rule and block the prose Spellcast button while no use is left. The reset fields
// (session, sessionReset, resetValue, minimumReset, sessionHope) are compared with v1 in rest-resets.test.ts and, at the host's new
// session, in OnlineSessionServerTest (the shared period-reset fixture).
import { describe, expect, it } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources, spellcastCounterSpent } from '../automation-v2/dispatch';
import { runRule, type Interactions } from '../automation-v2/runtime';
import type { Automation as V2Automation, Category, Rule } from '../automation-v2/schema';
import type { RollMessage } from '../protocol';
import { applyPeriodResourceResets } from '../automation-v2/dispatch';
import { applyRest, syncDerived } from './engine';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { postedRoll } from './v2-sheet';
import { CANCELLED } from '../automation-v2/runtime';
import type { Automation as V1Automation } from '../automation-v2/v1-types';

type Entry = { id: string; name: string; domain?: string; text?: string; automation?: unknown; spells?: Array<{ name: string; automation?: unknown }> };
function entry(id: string): Entry {
  const found = (JSON.parse(v1CatalogText('domain-cards.json')).entries as Entry[]).find(item => item.id === id);
  if (!found) throw new Error(`Missing ${id}`);
  return found;
}
const convert = (id: string): Entry => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards' as Category, entries: [entry(id)] }).entries[0] as unknown as Entry;
const rule = (automation: unknown, id: string): Rule => (automation as V2Automation).rules.find(item => item.id === id)!;

let nextId = 1;
function message(rolls: [number, number], total: number, source: string): RollMessage {
  const id = 9000 + nextId++;
  return { id, ts: id * 10, fromId: 'me', from: 'Hero', kind: 'duality', label: 'Spellcast', expression: '1d12+1d12+2', rolls, total, source, actorId: 'hero',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [rolls[0]], total: rolls[0] }, { label: 'Fear die', expression: '1d12', rolls: [rolls[1]], total: rolls[1] },
      { label: 'Instinct', expression: '2', rolls: [], total: 2 }] };
}

function sheetWith(card: Entry): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.traits = c.traits.map(trait => trait.name === 'Instinct' ? { ...trait, mod: 3, spellcast: true } : trait);
  c.loadout = [{ name: card.name, domain: card.domain ?? 'Arcana', level: 1, type: 'Spell', recall: 0, text: card.text ?? '', automation: card.automation,
    ...card.spells && { spells: card.spells } } as CharacterSheet['loadout'][number]];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** v1's host (useFeatureLimit under automaticRestUse): a Spellcast roll of the card, not a reaction, spends the use on a success
 * (Hope and Fear dice match or the total reaches the difficulty), or on every attempt with automaticRestUseOnAttempt. */
const v1Spends = (m: RollMessage, difficulty: number, onAttempt: boolean) => {
  const tags = m.source!.split(',');
  const [hope, fear] = m.rolls as number[];
  return m.kind === 'duality' && tags.includes('spellcast') && !tags.includes('reaction') && (onAttempt || hope === fear || m.total >= difficulty);
};

/** Runs the card's `rest-use` rule on a posted roll and, when it spent the use, writes the counter into the sheet's saved state. */
async function runRestUse(automation: unknown, name: string, m: RollMessage): Promise<{ c: CharacterSheet; spent: boolean }> {
  const c = sheetWith({ id: 'x', name, automation });
  const source = sheetSources(c).sources[0];
  const interactions: Interactions = { requestDamage: () => true, requestChatRoll: () => true, requestRoll: () => CANCELLED };
  const result = await runRule({ ...sheetContext(c, { sources: [source] }), interactions }, source, 'rest-use', { roll: postedRoll(c, m)!.roll });
  const used = result.status === 'completed' ? result.operations.find(operation => operation.type === 'use') : undefined;
  if (used?.type === 'use') {
    const id = String(used.counter);
    const counter = (automation as V2Automation).rules.flatMap(item => item.steps).find(step => step.type === 'counter' && step.id === id) as { per: 'rest' };
    const state = c.automationState ??= { version: AUTOMATION_STATE_VERSION, sources: {} };
    const record = state.sources[source.key] ??= { source: { kind: source.kind, name: source.name } };
    (record.counters ??= {})[id] = { used: Number(used.used), per: counter.per };
  }
  return { c, spent: used !== undefined };
}

describe('RD3 automaticRestUse (v1 Spellcast rest limits)', () => {
  for (const [id, name, difficulty, onAttempt] of [['disintegration-wave', 'Disintegration Wave', 18, false], ['sensory-projection', 'Sensory Projection', 15, true]] as const)
    it(`${name}: the converted rule spends the use on exactly the rolls v1's host spent it for`, async () => {
      const card = convert(id);
      const automation = card.automation as V2Automation;
      expect(rule(automation, 'rest-use').trigger).toEqual({ type: 'roll', phase: 'after', on: `source:card:${name}`, activation: 'automatic', audience: 'self', scope: 'any' });
      expect(automation.presentation).toMatchObject({ spellcastDifficulty: difficulty, spellcastCounter: 'source' });
      const tag = `card:${name},spellcast,action,trait:Instinct`;
      const rolls = [message([9, 4], difficulty + 3, tag), message([5, 4], difficulty - 2, tag), message([2, 2], 6, tag), message([9, 4], difficulty + 3, `card:${name},spellcast,reaction,trait:Instinct`),
        message([8, 5], difficulty, tag)];
      for (const m of rolls) {
        const { spent } = await runRestUse(automation, name, m);
        expect(spent, JSON.stringify(m.rolls) + m.source).toBe(v1Spends(m, difficulty, onAttempt));
      }
    });

  it('blocks the prose Spellcast button while the counter has no use left, and a rest refreshes it', async () => {
    const card = convert('disintegration-wave');
    const c = sheetWith(card);
    expect(spellcastCounterSpent(c, card.automation as object)).toBe(false);
    const { c: spent } = await runRestUse(card.automation, 'Disintegration Wave', message([9, 4], 25, 'card:Disintegration Wave,spellcast,action,trait:Instinct'));
    expect(spellcastCounterSpent(spent, spent.loadout[0].automation as object)).toBe(true);
    // Once per long rest: a short rest leaves it spent, a long rest refreshes it (the counter's own period).
    applyRest(spent, 'short');
    expect(spellcastCounterSpent(spent, spent.loadout[0].automation as object)).toBe(true);
    applyRest(spent, 'long');
    expect(spellcastCounterSpent(spent, spent.loadout[0].automation as object)).toBe(false);
  });

  it('converts a grimoire spell by the spell\'s own roll tag, and rejects what v1 refuses at the host', () => {
    const book = convert('book-of-homet');
    const spell = book.spells!.find(item => item.name === 'Pass Through')!;
    expect(rule(spell.automation, 'rest-use').trigger).toMatchObject({ on: 'source:card:Pass Through' });
    const convertAutomation = (automation: unknown) => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [{ id: 'x', name: 'X', domain: 'Arcana', automation }] });
    expect(() => convertAutomation({ automaticRestUse: true, uses: { max: 1, per: 'rest' } })).toThrow(/spellcastDifficulty/);
    expect(() => convertAutomation({ automaticRestUse: true, spellcastDifficulty: 12 })).toThrow(/use limit/);
    expect(() => convertAutomation({ automaticRestUseOnAttempt: true, spellcastDifficulty: 12, uses: { max: 1, per: 'rest' } })).toThrow(/automaticRestUseOnAttempt/);
  });
});

describe('RD3 group room at a period reset', () => {
  it('leaves A and B of one group at 2 each when both reset to 2 from A = 5, B = 0 (the host test has the same input)', () => {
    const resource = (id: string) => ({ type: 'resource', id, label: id.toUpperCase(), initial: 0, max: 5, pool: `g${id}`, group: 'G', groupMax: 5,
      reset: { per: 'session', to: 2 } });
    const c = emptyCharacter('Grouper');
    c.features.push({ source: 'Test', name: 'Pair', text: '', automation: { rules: [{ id: 'resources', trigger: { type: 'passive' },
      steps: [resource('a'), resource('b')] }] } as unknown as V1Automation });
    c.resources = { ga: 5, gb: 0 };
    expect(syncAutomationState(c)).toBeUndefined();
    applyPeriodResourceResets(c, new Set(['session']), false);
    syncDerived(c);
    expect([c.resources.ga, c.resources.gb]).toEqual([2, 2]);
  });
});

describe('RD3 the blocked Spellcast button of a grimoire spell', () => {
  it('finds the spell\'s own counter in a card of the loadout, and only the spell that spent its use is blocked', () => {
    const book = convert('book-of-homet');
    const c = sheetWith(book);
    const spells = c.loadout[0].spells!;
    const pass = spells.find(item => item.name === 'Pass Through')!;
    const gate = spells.find(item => item.name === 'Plane Gate')!;
    expect(spellcastCounterSpent(c, pass.automation as object)).toBe(false);
    const source = sheetSources(c).sources.find(item => item.name === 'Pass Through')!;
    expect(source).toBeDefined();
    const state = c.automationState ??= { version: AUTOMATION_STATE_VERSION, sources: {} };
    const record = state.sources[source.key] ??= { source: { kind: source.kind, name: source.name } };
    (record.counters ??= {}).source = { used: 1, per: 'rest' };
    expect(spellcastCounterSpent(c, pass.automation as object)).toBe(true);
    expect(spellcastCounterSpent(c, gate.automation as object)).toBe(false);
    // A source without the field never pays for the lookup and is never blocked.
    expect(spellcastCounterSpent(c, book.automation as object | undefined)).toBe(false);
  });
});
