// The Group Action Roll panel on the map and its shared buttons: the leader and the support rolls with their totals and results,
// Support rolling the requested trait at once, Lead and Step down going to the host, and the leader's Roll lead opening the action
// roll of the requested trait with the supporters' entries; and the marks on lead and support roll cards.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { GroupActionRequest } from '../api';
import { groupRollMarks, isGroupLeadRoll, isGroupSupportRoll, leadContributions, setLiveGroupActions, type GroupActionSheet } from '../daggerheart/group-action';
import { sharedText } from '../daggerheart/text-catalog';
import { el } from '../core/dom';
import { normalizeState, type GroupAction, type GroupActionSupporter } from '../protocol';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { GroupActionOverlay } from './group-action-overlay';

afterEach(() => { vi.unstubAllGlobals(); setLiveGroupActions([]); });

const support = (over: Partial<GroupActionSupporter> = {}): GroupActionSupporter =>
  ({ actorId: 'bex', name: 'Bex', roll: { id: 7, ts: 70, label: 'Agility', total: 13, crit: false }, success: true, ...over });
const group = (over: Partial<GroupAction> = {}): GroupAction => ({ id: 'grp123', createdTs: 1, trait: 'Agility', judged: true, supporters: [], ...over });

function overlay(groups: GroupAction[], playerId: string) {
  installFakeDom();
  const send = vi.fn(async (_body: GroupActionRequest) => {});
  const reactionRoll = vi.fn(() => true);
  const actionRoll = vi.fn(() => true);
  const sheet = { bus: { reactionRoll, actionRoll } } as unknown as GroupActionSheet;
  const state = normalizeState({ actors: [{ id: 'ari', name: 'Ari', ownerId: 'p-ari' }, { id: 'bex', name: 'Bex', ownerId: 'p-bex' },
    { id: 'cor', name: 'Cor', ownerId: 'p-cor' }], groupActions: groups });
  const panel = new GroupActionOverlay({ store: { state }, ownActors: () => state.actors.filter(actor => actor.ownerId === playerId),
    toast: vi.fn(), sheet: async () => sheet }, send);
  panel.render();
  const element = panel.element as unknown as FakeElement;
  return { element, send, reactionRoll, actionRoll, labels: () => element.buttons().map(button => button.text()) };
}

const supported = (over: Partial<GroupAction> = {}) => group({ supporters: [support(),
  support({ actorId: 'cor', name: 'Cor', success: false, roll: { id: 8, ts: 80, label: 'Agility', total: 9, crit: false } }),
  support({ actorId: 'dax', name: 'Dax', success: undefined }), support({ actorId: 'eve', name: 'Eve' })], ...over });

describe('Group Action Roll panel', () => {
  it('is hidden without a running group action', () => {
    expect(overlay([], 'p-ari').element.classList.contains('hidden')).toBe(true);
  });

  it('shows the leader and each support roll with its label, total and result, and the lead roll\'s bonus', () => {
    const { element, labels } = overlay([supported({ leader: { actorId: 'ari', name: 'Ari' } })], 'p-bex');
    const text = element.text();
    expect(text).toContain(sharedText('groupAction.panel.trait', { trait: 'Agility' }));
    expect(text).toContain(sharedText('groupAction.panel.leading'));
    expect(text).toContain(sharedText('groupAction.panel.supportRoll', { name: 'Bex', label: 'Agility' }));
    expect(text).toContain('13');
    expect(text).toContain('9');
    expect(text).toContain(sharedText('groupAction.panel.success'));
    expect(text).toContain(sharedText('groupAction.panel.failure'));
    expect(text).toContain(sharedText('groupAction.panel.waitingGm'));
    expect(text).toContain(sharedText('groupAction.panel.bonus', { modifier: '+1' }));
    // Bex supported already: no buttons for them.
    expect(labels()).toEqual([]);
  });

  it('offers Support and Lead while nobody leads; Support rolls the requested trait at once and Lead asks the host', async () => {
    const { element, reactionRoll, send, labels } = overlay([group()], 'p-ari');
    expect(element.text()).toContain(sharedText('groupAction.panel.noLeader'));
    expect(labels()).toEqual([sharedText('groupAction.panel.support'), sharedText('groupAction.panel.lead')]);
    await element.buttons(sharedText('groupAction.panel.support'))[0].click();
    await settle();
    expect(reactionRoll).toHaveBeenCalledWith('Agility', 'Agility', ['groupSupport:grp123']);
    await element.buttons(sharedText('groupAction.panel.lead'))[0].click();
    await settle();
    expect(send).toHaveBeenCalledWith({ actorId: 'ari', groupId: 'grp123', action: 'lead' });
    const others = overlay([group({ leader: { actorId: 'ari', name: 'Ari' } })], 'p-cor');
    expect(others.labels()).toEqual([sharedText('groupAction.panel.support')]);
  });

  it('gives the leader Roll lead with the requested trait and the supporters\' entries, and Step down', async () => {
    const running = supported({ leader: { actorId: 'ari', name: 'Ari' } });
    const { element, actionRoll, send, labels } = overlay([running], 'p-ari');
    setLiveGroupActions([running]);
    const roll = sharedText('groupAction.panel.rollLead', { trait: 'Agility', modifier: '+1' });
    expect(labels()).toEqual([roll, sharedText('groupAction.panel.stepDown')]);
    await element.buttons(roll)[0].click();
    await settle();
    expect(actionRoll).toHaveBeenCalledWith('Agility', 'Agility', ['groupLead:grp123'], [
      { label: sharedText('groupAction.lead.contribution', { name: 'Bex' }), expression: '1' },
      { label: sharedText('groupAction.lead.contribution', { name: 'Cor' }), expression: '-1' },
      { label: sharedText('groupAction.lead.contribution', { name: 'Eve' }), expression: '1' }]);
    await element.buttons(sharedText('groupAction.panel.stepDown'))[0].click();
    await settle();
    expect(send).toHaveBeenCalledWith({ actorId: 'ari', groupId: 'grp123', action: 'stepDown' });
    expect(leadContributions(group())).toEqual([]);
  });
});

describe('Group Action Roll cards', () => {
  it('recognises lead and support rolls by their tags and badges them', () => {
    installFakeDom();
    const lead = { source: 'trait:Agility,action,groupLead:grp123' };
    expect(isGroupLeadRoll(lead)).toBe(true);
    expect(isGroupSupportRoll({ source: 'reaction,groupSupport:grp123' })).toBe(true);
    expect(isGroupSupportRoll({ source: 'action,groupSupport:grp123' })).toBe(false);
    expect(isGroupLeadRoll({ source: 'reaction,groupLead:grp123' })).toBe(false);
    const badges = el('div', {});
    groupRollMarks(lead, badges);
    expect((badges as unknown as FakeElement).text()).toBe(sharedText('groupAction.card.leadBadge'));
    const plain = el('div', {});
    groupRollMarks({ source: 'action' }, plain);
    expect((plain as unknown as FakeElement).text()).toBe('');
  });
});
