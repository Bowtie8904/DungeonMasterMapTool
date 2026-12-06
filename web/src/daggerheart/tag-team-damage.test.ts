// A Tag Team roll's after-roll damage on the rendered sheet: once the team picked a roll, the roll card's actions read the
// picked roll's result (`event.roll`), and an action whose rule rolls damage names its button for the Tag Team Roll panel.
// The test card test-tag-team-spell-damage-card offers "spend a Hope, roll d8+2 magic damage" after a successful cast.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Automation } from '../automation/schema';
import type { RollMessage, TagTeam, TagTeamRoll } from '../protocol';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { testEntry } from '../test-support/test-catalogs';
import type { CommitRequest } from './automation/surfaces';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from './data';
import { setLiveTagTeams } from './tag-team-state';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus, type RollRequest } from './view';

type Entry = { id: string; name: string; domain: string; level: number; cardType: string; recall: number; text: string; automation: Automation };
const CARD = 'test-tag-team-spell-damage-card';

function caster(): CharacterSheet {
  const entry = testEntry<Entry>('domain-cards', CARD);
  const c = emptyCharacter('Ari');
  c.mancer = { done: true };
  c.hope.on = 3; c.hope.slots = 6;
  c.traits.find(trait => trait.name === 'Instinct')!.spellcast = true;
  c.loadout = [{ name: entry.name, domain: entry.domain, level: entry.level, type: entry.cardType as DomainCard['type'], recall: entry.recall,
    text: entry.text, automation: entry.automation as never }];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

let nextId = 1;
/** Ari's cast as a Tag Team roll: Hope 2, Fear 7, total 10 against Difficulty 13 (a failure on its own). */
function cast(over: Partial<RollMessage> = {}): RollMessage {
  const id = 8000 + nextId++;
  return { id, ts: id * 10, fromId: 'p-ari', from: 'Ari', kind: 'duality', label: 'Test Spell Bolt', expression: '1d12+1d12+1',
    rolls: [2, 7], total: 10, difficulty: 13, actorId: 'ari',
    source: 'action,trait:Instinct,spellcast,card:Test Tag Team Spell Damage,option:effect:tagteam-abc12345-0:tag-team',
    breakdown: [{ label: 'Hope die', expression: '1d12', rolls: [2], total: 2 }, { label: 'Fear die', expression: '1d12', rolls: [7], total: 7 },
      { label: 'Instinct', expression: '1', rolls: [], total: 1 }], ...over } as RollMessage;
}

const linked = (m: RollMessage): TagTeamRoll => ({ id: Number(m.id), ts: m.ts, label: m.label ?? '', total: m.total, hope: (m.rolls as number[])[0],
  fear: (m.rolls as number[])[1], outcome: 'fear', difficulty: m.difficulty, success: m.total >= (m.difficulty ?? 0), damaging: true });
/** Ari's roll linked and Bex's roll picked. */
function picked(m: RollMessage, bex: Partial<TagTeamRoll>): TagTeam {
  return { id: 'abc12345', initiatorId: 'ari', createdTs: 1, way: { id: 'standard' }, hopeSpent: 3, countsLimit: true, chosen: 'bex', chosenBy: 'ari',
    participants: [{ actorId: 'ari', name: 'Ari', effectId: 'tagteam-abc12345-0', hopeClaimed: false, roll: linked(m) },
      { actorId: 'bex', name: 'Bex', effectId: 'tagteam-abc12345-1', hopeClaimed: false,
        roll: { id: 1, ts: 1, label: 'Longsword', total: 16, hope: 9, fear: 4, outcome: 'hope', difficulty: 13, success: true, damaging: true, ...bex } }],
    outcome: bex.outcome ?? 'hope', success: bex.success ?? true };
}

function render() {
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const commit = vi.fn(async (_request: CommitRequest) => true);
  renderSheetView({ character: caster(), bus, onRoll: request => { rolls.push(request); return true; }, onCommit: commit, actorId: 'ari' });
  return { bus, rolls, commit };
}

afterEach(() => { setLiveTagTeams([]); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Tag Team roll damage actions', () => {
  it('offer the spell\'s damage once the team picked a successful roll, marked as a damage action', async () => {
    const { body } = installFakeDom();
    const ui = render();
    await settle();
    const m = cast();
    // On its own the cast failed: no damage action.
    expect(await ui.bus.rollActions!(m, 'p-ari')).toEqual([]);
    setLiveTagTeams([picked(m, {})]);
    const actions = await ui.bus.rollActions!(m, 'p-ari');
    expect(actions).toHaveLength(1);
    const button = (actions[0].element as unknown as FakeElement).buttons()[0];
    expect(actions[0].damage).toBe(button as unknown as HTMLButtonElement);
    expect(button.text()).toContain('Test Spell Bolt Damage');
    // The panel clicks this button: it opens the damage roll of the spell.
    const clicked = button.click();
    await settle();
    const dialog = body.querySelector('dialog.dh-roll-dialog')!;
    expect(dialog).toBeTruthy();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    await clicked;
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].expression).toMatch(/^1d8/);
    expect(ui.rolls[0].source?.split(',')).toContain('damage');
  });

  it('follow a pick that fails, and rebuild the action built for the roll\'s own result', async () => {
    installFakeDom();
    const ui = render();
    await settle();
    // Ari's own cast succeeded (Hope 9, Fear 4, total 14).
    const m = cast({ rolls: [9, 4], total: 14, breakdown: undefined });
    const [own] = await ui.bus.rollActions!(m, 'p-ari');
    expect(own?.damage).toBeTruthy();
    setLiveTagTeams([picked(m, { total: 11, hope: 3, fear: 8, outcome: 'fear', success: false })]);
    expect(await ui.bus.rollActions!(m, 'p-ari')).toEqual([]);
    setLiveTagTeams([picked(m, { total: 18, hope: 6, fear: 6, outcome: 'crit', success: true })]);
    const [team] = await ui.bus.rollActions!(m, 'p-ari');
    expect(team?.damage).toBeTruthy();
    expect(team.element).not.toBe(own.element);
  });
});
