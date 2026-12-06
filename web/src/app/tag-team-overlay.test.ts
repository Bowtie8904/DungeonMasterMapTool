// The Tag Team Roll panel on the map, per phase and per viewer: a participant's player gets the buttons, everyone else reads it.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TagTeamRequest } from '../api';
import { el } from '../core/dom';
import { emptyCharacter } from '../daggerheart/data';
import type { RollButtonSheet } from '../daggerheart/rollbuttons';
import type { ChatRollAction } from '../daggerheart/sheet/sheet-bus';
import { sharedText } from '../daggerheart/text-catalog';
import { normalizeState, type RollMessage, type TagTeam, type TagTeamParticipant } from '../protocol';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { setLiveTagTeams } from '../daggerheart/tag-team-state';
import { TagTeamOverlay } from './tag-team-overlay';

afterEach(() => { vi.unstubAllGlobals(); });

const roll = (over: Partial<NonNullable<TagTeamParticipant['roll']>> = {}): NonNullable<TagTeamParticipant['roll']> =>
  ({ id: 5, ts: 50, label: 'Greatsword', total: 19, hope: 9, fear: 3, outcome: 'hope', success: true, damaging: true, ...over });
const ari = (over: Partial<TagTeamParticipant> = {}): TagTeamParticipant => ({ actorId: 'ari', name: 'Ari', effectId: 'tagteam-abc12345-0', hopeClaimed: false, ...over });
const bex = (over: Partial<TagTeamParticipant> = {}): TagTeamParticipant => ({ actorId: 'bex', name: 'Bex', effectId: 'tagteam-abc12345-1', hopeClaimed: false, ...over });
const team = (over: Partial<TagTeam> = {}): TagTeam => ({ id: 'abc12345', initiatorId: 'ari', createdTs: 1, way: { id: 'standard' }, hopeSpent: 3,
  countsLimit: true, participants: [ari(), bex()], ...over });
const attack: RollMessage = { id: 5, ts: 50, fromId: 'p-ari', from: 'Ari', kind: 'duality', expression: '2d12+2', rolls: [9, 3], total: 19,
  actorId: 'ari', weapon: 'Test Blade', source: 'attack,action,proficiency:2,option:effect:tagteam-abc12345-0:tag-team' };

function overlay(teams: TagTeam[], playerId: string, rolls: RollMessage[] = [], actions: ChatRollAction[] = []) {
  installFakeDom();
  const send = vi.fn(async (_body: TagTeamRequest) => {});
  const flush = vi.fn(async () => {});
  const damage = vi.fn(() => true);
  const rollActions = vi.fn(async (_m: RollMessage, _viewer?: string) => actions);
  const sheet = { character: emptyCharacter('Ari'), bus: { damage, rollActions }, save: Object.assign(() => {}, { flush }) } as unknown as RollButtonSheet;
  const state = normalizeState({ actors: [{ id: 'ari', name: 'Ari', ownerId: 'p-ari' }, { id: 'bex', name: 'Bex', ownerId: 'p-bex' },
    { id: 'cor', name: 'Cor', ownerId: 'p-cor' }], tagTeams: teams });
  const panel = new TagTeamOverlay({ store: { state }, playerId: () => playerId, toast: vi.fn(),
    roll: (id, ts) => rolls.find(m => m.id === id && m.ts === ts), sheet: async () => sheet, flush }, send);
  panel.render();
  const element = panel.element as unknown as FakeElement;
  return { element, send, flush, damage, rollActions, labels: () => element.buttons().map(button => button.text()).filter(text => text !== '–' && text !== '+') };
}

describe('Tag Team Roll panel', () => {
  it('is hidden without a running Tag Team', () => {
    expect(overlay([], 'p-ari').element.classList.contains('hidden')).toBe(true);
  });

  it('lets a participant cancel with a refund until the first roll, after a flush of the sheet', async () => {
    const { element, labels, send, flush } = overlay([team()], 'p-ari');
    expect(element.classList.contains('hidden')).toBe(false);
    expect(element.text()).toContain(sharedText('tagTeam.panel.waiting'));
    expect(labels()).toEqual([sharedText('tagTeam.panel.cancel', { hope: 3 })]);
    await element.buttons(sharedText('tagTeam.panel.cancel', { hope: 3 }))[0].click();
    expect(flush).toHaveBeenCalledWith('ari');
    expect(send).toHaveBeenCalledWith({ actorId: 'ari', action: 'cancel', teamId: 'abc12345' });
  });

  it('shows the same panel read-only to a player outside the Tag Team', () => {
    const rolling = overlay([team()], 'p-cor');
    expect(rolling.labels()).toEqual([]);
    expect(rolling.element.text()).toContain(sharedText('tagTeam.panel.title', { names: 'Ari [tagTeam.card.namesJoin] Bex' }));
    const picking = overlay([team({ participants: [ari({ roll: roll() }), bex({ roll: roll({ label: 'Longsword', total: 14 }) })] })], 'p-cor');
    expect(picking.labels()).toEqual([]);
    expect(picking.element.text()).toContain(sharedText('tagTeam.panel.picking', { names: 'Ari [tagTeam.card.namesJoin] Bex' }));
  });

  it('offers End after the first roll and the pick of either roll once both are in', async () => {
    const one = overlay([team({ participants: [ari({ roll: roll() }), bex()] })], 'p-bex');
    expect(one.labels()).toEqual([sharedText('tagTeam.panel.end')]);
    expect(one.element.text()).toContain(sharedText('tagTeam.panel.slotRoll', { name: 'Ari', label: 'Greatsword' }));
    const both = overlay([team({ participants: [ari({ roll: roll() }), bex({ roll: roll({ label: 'Longsword', total: 14 }) })] })], 'p-bex');
    expect(both.labels()).toEqual([sharedText('tagTeam.panel.use', { name: 'Ari' }), sharedText('tagTeam.panel.use', { name: 'Bex' }),
      sharedText('tagTeam.panel.end')]);
    await both.element.buttons(sharedText('tagTeam.panel.use', { name: 'Bex' }))[0].click();
    expect(both.send).toHaveBeenCalledWith({ actorId: 'bex', action: 'pick', teamId: 'abc12345', pick: 'bex' });
  });

  it('after a pick with Hope gives each player Gain Hope, their roll\'s damage actions and No damage', async () => {
    const picked = team({ participants: [ari({ roll: roll() }), bex({ roll: roll({ label: 'Longsword', total: 14 }) })],
      chosen: 'bex', chosenBy: 'ari', outcome: 'hope', success: true });
    // The roll card's after-roll actions: one rolls damage, one does not.
    installFakeDom();
    const spell = el('button', { type: 'button' }, 'Test Spell Bolt Damage') as HTMLButtonElement;
    const spellClick = vi.fn();
    spell.addEventListener('click', spellClick);
    const other = el('button', { type: 'button' }, 'Other');
    const actions: ChatRollAction[] = [{ section: 'feature', element: el('span', {}, spell), damage: spell },
      { section: 'feature', element: el('span', {}, other) }];
    const { element, labels, send, damage, rollActions } = overlay([picked], 'p-ari', [attack], actions);
    await settle();
    expect(rollActions).toHaveBeenCalledWith(attack, 'p-ari');
    expect(element.text()).toContain(sharedText('tagTeam.panel.chosen', { name: 'Bex', by: 'Ari' }));
    expect(labels()).toEqual([sharedText('tagTeam.panel.gainHope', { name: 'Ari' }), sharedText('tagTeam.panel.rollDamage'), 'Test Spell Bolt Damage',
      sharedText('tagTeam.panel.noDamage'), sharedText('tagTeam.panel.end')]);
    await element.buttons(sharedText('tagTeam.panel.rollDamage'))[0].click();
    await settle();
    expect(damage).toHaveBeenCalledWith('Test Blade', false, 3, 2, undefined, undefined, 'hope');
    // The panel's button runs the roll card's own button.
    await element.buttons('Test Spell Bolt Damage')[0].click();
    expect(spellClick).toHaveBeenCalledOnce();
    await element.buttons(sharedText('tagTeam.panel.noDamage'))[0].click();
    expect(send).toHaveBeenCalledWith({ actorId: 'ari', action: 'skipDamage', teamId: 'abc12345' });
    await element.buttons(sharedText('tagTeam.panel.gainHope', { name: 'Ari' }))[0].click();
    expect(send).toHaveBeenCalledWith({ actorId: 'ari', action: 'hope', teamId: 'abc12345' });
    // Bex's player waits for Ari's damage.
    expect(overlay([picked], 'p-bex').element.text()).toContain(sharedText('tagTeam.panel.damageWaitingFor', { name: 'Ari' }));
    // Without the roll's card in the chat log the player rolls damage from the card.
    const hint = overlay([picked], 'p-ari');
    expect(hint.element.text()).toContain(sharedText('tagTeam.panel.rollDamageHint'));
    expect(hint.labels()).toContain(sharedText('tagTeam.panel.noDamage'));
  });

  it('rolls the weapon damage with the picked roll\'s critical and Fear die', async () => {
    const picked = team({ participants: [ari({ roll: roll() }), bex({ roll: roll({ id: 6, ts: 60, label: 'Longsword', total: 20, hope: 8, fear: 8, outcome: 'crit' }) })],
      chosen: 'bex', chosenBy: 'ari', outcome: 'crit', success: true });
    const { element, damage } = overlay([picked], 'p-ari', [attack]);
    setLiveTagTeams([picked]);
    try {
      await settle();
      await element.buttons(sharedText('tagTeam.panel.rollDamage'))[0].click();
      await settle();
      expect(damage).toHaveBeenCalledWith('Test Blade', true, 8, 2, undefined, undefined, 'critical');
    } finally {
      setLiveTagTeams([]);
    }
  });

  it('shows a skipped damage and finishes with Done when every damaging roll skipped its damage', async () => {
    const skipped = team({ participants: [ari({ roll: roll(), damageSkipped: true }), bex({ roll: roll({ damaging: false }) })],
      chosen: 'bex', chosenBy: 'ari', outcome: 'hope', success: true });
    const { element, labels, send } = overlay([skipped], 'p-bex');
    expect(element.text()).toContain(sharedText('tagTeam.panel.damageSkipped'));
    expect(labels()).toEqual([sharedText('tagTeam.panel.gainHope', { name: 'Bex' }), sharedText('tagTeam.panel.done')]);
    await element.buttons(sharedText('tagTeam.panel.done'))[0].click();
    expect(send).toHaveBeenCalledWith({ actorId: 'bex', action: 'finish', teamId: 'abc12345' });
  });

  it('combines the damage, lets the participants choose the type when it differs and deals it as one source', async () => {
    const done = team({ participants: [ari({ roll: roll(), hopeClaimed: true, damage: { id: 7, ts: 70, total: 15, type: 'physical' } }),
      bex({ roll: roll({ label: 'Rune Ward', total: 14 }), damage: { id: 8, ts: 80, total: 11, type: 'magic' } })],
      chosen: 'bex', chosenBy: 'ari', outcome: 'hope', success: true, damageType: 'physical' });
    const deal = sharedText('tagTeam.panel.deal', { total: 26, type: sharedText('tagTeam.card.typeName.physical') });
    const own = overlay([done], 'p-ari');
    expect(own.element.text()).toContain(sharedText('tagTeam.panel.combined'));
    expect(own.element.text()).toContain(sharedText('tagTeam.panel.hopeClaimed', { names: 'Ari' }));
    expect(own.labels()).toEqual([sharedText('damageDialog.type.physical'), sharedText('damageDialog.type.magic'), deal]);
    await own.element.buttons(sharedText('damageDialog.type.magic'))[0].click();
    expect(own.send).toHaveBeenCalledWith({ actorId: 'ari', action: 'damageType', teamId: 'abc12345', damageType: 'magic' });
    await own.element.buttons(deal)[0].click();
    expect(own.send).toHaveBeenLastCalledWith({ actorId: 'ari', action: 'finish', teamId: 'abc12345' });
    const other = overlay([done], 'p-cor');
    expect(other.labels()).toEqual([]);
    expect(other.element.text()).toContain(sharedText('tagTeam.panel.damageTypeIs', { type: sharedText('tagTeam.card.typeName.physical') }));
  });

  it('finishes with Done when no damage is needed and shows the Fear the GM gained', async () => {
    const fear = team({ participants: [ari({ roll: roll({ damaging: false, outcome: 'fear' }) }), bex({ roll: roll({ damaging: false }) })],
      chosen: 'ari', chosenBy: 'bex', outcome: 'fear', success: true, fearAdded: 2 });
    const { element, labels, send } = overlay([fear], 'p-bex');
    expect(element.text()).toContain(sharedText('tagTeam.panel.fearAdded', { count: 2 }));
    expect(labels()).toEqual([sharedText('tagTeam.panel.done')]);
    await element.buttons(sharedText('tagTeam.panel.done'))[0].click();
    expect(send).toHaveBeenCalledWith({ actorId: 'bex', action: 'finish', teamId: 'abc12345' });
  });

  it('collapses a Tag Team Roll to its heading line', async () => {
    const { element, labels } = overlay([team()], 'p-ari');
    await element.buttons('–')[0].click();
    expect(labels()).toEqual([]);
    expect(element.text()).not.toContain(sharedText('tagTeam.panel.waiting'));
    await element.buttons('+')[0].click();
    expect(labels()).toEqual([sharedText('tagTeam.panel.cancel', { hope: 3 })]);
  });
});
