// Task N2: v1/v2 parity of Banish (Automation.banishDifficulty and RollTrigger.banishDifficulty) from the real catalog
// entry: the card's editable "Banish difficulty" field (a clearable v2 number state edited through presentation.stateFields)
// and the after-roll trigger that rolls Spellcast-total d20s and stores the highest.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { buildBatch, hostCommit, type AutomationBatch } from '../automation-v2/batch';
import { runRule } from '../automation-v2/runtime';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { type FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import type { Automation } from './engine';
import { renderSheetView, SheetBus } from './view';

const entry = (JSON.parse(readFileSync(fileURLToPath(new URL('../../../dmmap-daggerheart/domain-cards.json', import.meta.url)), 'utf8')) as
  { entries: Array<{ id: string; automation: Automation }> }).entries.find(item => item.id === 'banish')!;
const converted = (): Automation => convertV1Catalog({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards',
  entries: [{ id: 'banish', name: 'Banish', automation: structuredClone(entry.automation) }] }).entries[0].automation as unknown as Automation;

function sheet(version: 1 | 2, difficulty?: number): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.mancer = { done: true };
  c.level = 6;
  const knowledge = c.traits.find(trait => trait.name === 'Knowledge')!;
  knowledge.mod = 2;
  knowledge.spellcast = true;
  c.loadout = [{ name: 'Banish', level: 6, domain: 'Codex', type: 'Spell', recall: 0, text: '',
    automation: version === 1 ? structuredClone(entry.automation) : converted(), ...difficulty !== undefined && { banishDifficulty: difficulty } } as DomainCard];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Applies a committed run to the sheet, as the host batch does: the source's saved state. */
function applying(c: CharacterSheet) {
  return vi.fn(async (request: V2CommitRequest) => {
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: structuredClone(request.runs.at(-1)!.result.state.sources) };
    return true;
  });
}

async function card(c: CharacterSheet, commit = applying(c)) {
  installFakeDom();
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onV2Commit: commit, onChange: () => undefined }) as unknown as FakeElement;
  await settle();
  await root.buttons('Domain Cards')[0].click();
  await settle();
  const input = root.querySelectorAll('input').find(item => item.ariaLabel === 'Banish difficulty')!;
  return { root, input, commit };
}

/** The value a player sees in the field and what is saved: v1's card field, v2's saved state. */
const saved = (c: CharacterSheet, version: 1 | 2) => version === 1 ? c.loadout[0].banishDifficulty
  : c.automationState?.sources[c.loadout[0].instanceId!]?.state?.banishDifficulty;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('N2 Banish difficulty field', () => {
  it.each([[undefined], [13]])('shows the saved difficulty (%s) on the card like v1, migrated into v2 state', async difficulty => {
    for (const version of [1, 2] as const) {
      const c = sheet(version, difficulty);
      const { input } = await card(c);
      expect([input.type, input.value, input.step], `v${version}`).toEqual(['number', difficulty === undefined ? '' : String(difficulty), '1']);
      expect(saved(c, version)).toBe(difficulty);
    }
  });

  it('sets, clears and refuses a fractional difficulty like v1', async () => {
    for (const version of [1, 2] as const) {
      const c = sheet(version, 9);
      const { root, input } = await card(c);
      input.value = '14';
      await input.dispatch('change');
      await settle();
      expect(saved(c, version), `set v${version}`).toBe(14);
      const again = root.querySelectorAll('input').find(item => item.ariaLabel === 'Banish difficulty')!;
      again.value = '';
      await again.dispatch('change');
      await settle();
      expect(saved(c, version), `clear v${version}`).toBeUndefined();
      const third = root.querySelectorAll('input').find(item => item.ariaLabel === 'Banish difficulty')!;
      third.value = '1.5';
      await third.dispatch('change');
      await settle();
      expect(saved(c, version), `refuse v${version}`).toBeUndefined();
      // Minor documented difference: v1 names "the difficulty", the generic v2 field names its label.
      expect(root.text()).toContain(version === 1 ? 'Enter a whole number or leave the difficulty blank.'
        : 'Enter a whole number or leave the banish difficulty blank.');
    }
  });

  it('commits a set and a clear as setState operations of the card', async () => {
    const c = sheet(2, 9);
    const { root, input, commit } = await card(c);
    input.value = '11';
    await input.dispatch('change');
    await settle();
    const field = root.querySelectorAll('input').find(item => item.ariaLabel === 'Banish difficulty')!;
    field.value = '';
    await field.dispatch('change');
    await settle();
    const key = c.loadout[0].instanceId!;
    expect(commit.mock.calls.map(call => call[0].runs[0].result.operations)).toEqual([
      [{ type: 'setState', source: key, state: 'banishDifficulty', value: 11 }],
      [{ type: 'setState', source: key, state: 'banishDifficulty', clear: true }],
    ]);
  });

  it('edits silently like v1: the host batch carries no report, so the host posts no message (F1)', async () => {
    const c = sheet(2, 9);
    const transport = vi.fn(async (_url: string, _init?: RequestInit) => new Response(JSON.stringify({ ok: true }), { status: 200 }));
    const commit = vi.fn(hostCommit({ actors: () => ({ self: 'caster' }), notify: vi.fn(), transport }));
    const { input } = await card(c, commit);
    input.value = '12';
    await input.dispatch('change');
    await settle();
    expect(commit.mock.calls[0][0].reports).toEqual([]);
    const batch = JSON.parse(String(transport.mock.calls[0][1]!.body)) as AutomationBatch;
    expect([batch.reports, batch.operations.map(op => op.type)]).toEqual([[], ['setState']]);
  });
});

interface BanishCase { name: string; spellcast: number; faces: number[]; v2: { stored?: number; report?: string; error?: string } }
const banishFixture = JSON.parse(readFileSync(fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/banish-parity.json',
  import.meta.url)), 'utf8')) as { cases: BanishCase[] };

describe('N2 Banish difficulty roll trigger (shared fixture with the v1 host branch, BanishParityTest)', () => {
  it.each(banishFixture.cases.map(item => [item.name, item] as const))('%s', async (_name, item) => {
    const c = sheet(2);
    c.traits.find(trait => trait.name === 'Knowledge')!.mod = item.spellcast;
    const sources = sheetSources(c).sources;
    const banish = sources.find(source => source.name === 'Banish')!;
    const rule = banish.automation.rules.find(candidate => candidate.trigger.type === 'roll')!;
    expect(rule.trigger).toMatchObject({ phase: 'after', on: 'source:card:Banish', audience: 'self' });
    let i = 0;
    const roll = { kind: 'action', tags: ['action', 'spellcast', 'card:Banish'], weapon: false, magic: false, weaponName: '', weaponRange: '',
      ownWeapon: false, damageSource: '', spellCard: 'Banish', spellDomain: 'Codex', total: 14, hasDuality: true, hope: 7, fear: 5,
      critical: false, outcome: 'hope', successKnown: false, success: false, difficulty: 0, dice: [] };
    const ctx = { ...sheetContext(c, { sources }), rollDie: () => item.faces[i++] ?? 1 };
    const result = await runRule(ctx, banish, rule.id, { roll } as never);
    if (item.v2.error !== undefined) {
      expect(result.status === 'failed' ? result.diagnostics[0].message : result.status).toBe(item.v2.error);
      return;
    }
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    // What the host batch receives for the chat button's run: the staged d20s, the stored difficulty and the report.
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'caster' }, source: banish, sources, rule: rule.id });
    const rolled = batch.operations.find(op => op.type === 'roll') as { roll: { roll: { dice: { face: number }[] } } };
    expect(rolled.roll.roll.dice.map(die => die.face)).toEqual(item.faces);
    expect(batch.operations.filter(op => op.type === 'setState')).toEqual([{ type: 'setState', source: banish.key, state: 'banishDifficulty',
      value: item.v2.stored }]);
    expect(batch.operations.filter(op => op.type === 'report').map(op => op.text)).toEqual([item.v2.report]);
  });
});