// Task N2: v1/v2 parity of Banish (Automation.banishDifficulty and RollTrigger.banishDifficulty) from the real catalog
// entry: the card's editable "Banish difficulty" field (a clearable v2 number state edited through presentation.stateFields)
// and the after-roll trigger that rolls Spellcast-total d20s and stores the highest.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { convertV1Catalog } from '../automation-v2/convert-v1';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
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
});

describe('N2 Banish difficulty roll trigger', () => {
  /** v1's host feature action: Spellcast-total d20s, the highest stored and reported (OnlineSessionServer). */
  const v1Host = (spellcast: number, faces: number[]) => spellcast < 1
    ? { error: 'Banish requires a positive Spellcast trait to roll d20s.' }
    : { stored: Math.max(...faces.slice(0, spellcast)), report: `Banish difficulty: ${Math.max(...faces.slice(0, spellcast))}.` };

  it.each([[2, [7, 18]], [3, [4, 4, 12]], [0, []]])('rolls %i d20s and stores the highest like v1 (%j)', async (spellcast, faces) => {
    const c = sheet(2);
    c.traits.find(trait => trait.name === 'Knowledge')!.mod = spellcast;
    const sources = sheetSources(c).sources;
    const banish = sources.find(item => item.name === 'Banish')!;
    const rule = banish.automation.rules.find(item => item.trigger.type === 'roll')!;
    expect(rule.trigger).toMatchObject({ phase: 'after', on: 'source:card:Banish', audience: 'self' });
    let i = 0;
    const roll = { kind: 'action', tags: ['spellcast', 'action', 'card:Banish'], weapon: false, magic: false, weaponName: '', weaponRange: '',
      ownWeapon: false, damageSource: '', spellCard: 'Banish', spellDomain: 'Codex', total: 14, hasDuality: true, hope: 7, fear: 5,
      critical: false, outcome: 'hope', successKnown: false, success: false, difficulty: 0, dice: [] };
    const result = await runRule({ ...sheetContext(c, { sources }), rollDie: () => faces[i++] ?? 1 }, banish, rule.id, { roll } as never);
    const expected = v1Host(spellcast, faces);
    if ('error' in expected) {
      expect(result.status === 'failed' ? result.diagnostics[0].message : undefined).toBe(expected.error);
      return;
    }
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.state.sources[banish.key].state?.banishDifficulty).toBe(expected.stored);
    expect(result.reports).toEqual([expected.report]);
  });
});
