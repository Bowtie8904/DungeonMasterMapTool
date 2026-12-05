// Tag Team Rolls on the browser side: the setup dialog's cost and blockers, the roll card marks, the summary card and the
// map state path.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TagTeamOptions, TagTeamPartnerOption, TagTeamWayOption } from '../api';
import { renderLogEntry } from '../chat';
import type { Actor, RollMessage, TagTeam, TagTeamSummary } from '../protocol';
import { Store } from '../store';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { openTagTeam, tagTeamCost, tagTeamStartBlocker, tagTeamWayBlocker } from './tag-team';
import { isTagTeamRoll, tagTeamDamageReady, tagTeamNeedsDamage, tagTeamPicking, tagTeamRolling } from './tag-team-state';
import { sharedPlural, sharedText } from './text-catalog';

afterEach(() => { vi.unstubAllGlobals(); });

const STANDARD: TagTeamWayOption = { id: 'standard', hope: 3, partners: 1, sessionLimit: true };
const RINGS: TagTeamWayOption = { id: 'item:rings:rules[1].steps[0]', name: 'Test Rings', hope: 0, partners: 1, sessionLimit: false, pair: 'rings', usesLeft: 1 };
const BELT: TagTeamWayOption = { id: 'item:belt:rules[1].steps[0]', name: 'Test Belt', hope: 5, partners: 2, sessionLimit: true, usesLeft: 1 };
const bex: TagTeamPartnerOption = { actorId: 'bex', pairs: [], busy: false };
const dun: TagTeamPartnerOption = { actorId: 'dun', partnerHope: 2, pairs: ['rings'], busy: false };
const cor: TagTeamPartnerOption = { actorId: 'cor', pairs: [], busy: true };
const options = (over: Partial<TagTeamOptions> = {}): TagTeamOptions =>
  ({ used: 0, max: 1, hope: 4, ways: [STANDARD, RINGS, BELT], partners: [bex, dun, cor], ...over });
const names: Record<string, string> = { bex: 'Bex', dun: 'Dun', cor: 'Cor' };
const name = (id: string) => names[id];
const actors: Actor[] = Object.entries(names).map(([id, actorName]) => ({ id, name: actorName, ownerId: `p-${id}` }));

describe('Tag Team cost and blockers', () => {
  it('costs the standard way 3 Hope, or the partner\'s reduced cost, and any other way its own', () => {
    expect(tagTeamCost(STANDARD, [bex])).toBe(3);
    expect(tagTeamCost(STANDARD, [dun])).toBe(2);
    expect(tagTeamCost(RINGS, [dun])).toBe(0);
    expect(tagTeamCost(BELT, [bex, dun])).toBe(5);
  });

  it('blocks a way without uses, a missing ring, a busy partner or initiator and too little Hope', () => {
    expect(tagTeamWayBlocker(options(), STANDARD, [bex], name)).toBeUndefined();
    expect(tagTeamWayBlocker(options({ used: 1 }), STANDARD, [bex], name)).toBe(sharedText('tagTeam.blocked.noUses', { used: 1, max: 1 }));
    // A way outside the session limit stays open after the session's Tag Team.
    expect(tagTeamWayBlocker(options({ used: 1 }), RINGS, [dun], name)).toBeUndefined();
    expect(tagTeamWayBlocker(options(), { ...RINGS, usesLeft: 0 }, [dun], name)).toBe(sharedText('tagTeam.blocked.wayUsed', { way: 'Test Rings' }));
    expect(tagTeamWayBlocker(options(), RINGS, [bex], name)).toBe(sharedText('tagTeam.blocked.pair', { name: 'Bex', way: 'Test Rings' }));
    expect(tagTeamWayBlocker(options(), STANDARD, [cor], name)).toBe(sharedText('tagTeam.blocked.partnerBusy', { name: 'Cor' }));
    expect(tagTeamWayBlocker(options(), STANDARD, [bex], name, true)).toBe(sharedText('tagTeam.blocked.busy'));
    expect(tagTeamWayBlocker(options({ hope: 2 }), STANDARD, [bex], name)).toBe(sharedText('tagTeam.blocked.hope', { cost: 3, hope: 2 }));
    expect(tagTeamWayBlocker(options({ hope: 2 }), STANDARD, [dun], name)).toBeUndefined();
  });

  it('needs as many partners as the way leads', () => {
    expect(tagTeamStartBlocker(options({ hope: 6 }), BELT, [bex], name)).toBe(sharedPlural('tagTeam.blocked.choosePartners', 2, { count: 2 }));
    expect(tagTeamStartBlocker(options({ hope: 6 }), BELT, [bex, dun], name)).toBeUndefined();
    expect(tagTeamStartBlocker(options(), undefined, [bex], name)).toBe(sharedText('tagTeam.blocked.chooseWay'));
  });
});

describe('Tag Team dialog', () => {
  const open = async (loaded: TagTeamOptions, start = vi.fn(async () => {}), busy = false) => {
    const { body } = installFakeDom();
    openTagTeam(body as unknown as HTMLElement, { load: async () => loaded, start, actors: () => actors, busy: () => busy });
    await settle();
    return { dialog: openDialog(body, sharedText('tagTeam.dialog.title'))!, start };
  };
  const ways = (dialog: FakeElement) => dialog.querySelectorAll('div').find(e => e.ariaLabel === sharedText('tagTeam.dialog.wayAria'))!;
  const partners = (dialog: FakeElement) => dialog.querySelectorAll('div').find(e => e.ariaLabel === sharedText('tagTeam.dialog.partnerAria'))!;
  const go = (dialog: FakeElement) => dialog.buttons(sharedText('tagTeam.dialog.go'))[0];

  it('shows the partners by portrait and name, the ways with their blockers, the cost and the session uses', async () => {
    const { dialog, start } = await open(options());
    const rows = partners(dialog).querySelectorAll('button');
    expect(rows.map(row => row.text())).toEqual(['B' + 'Bex', 'D' + 'Dun' + sharedText('tagTeam.dialog.partnerHope', { hope: 2 }), 'C' + 'Cor']);
    expect(rows[2].getAttribute('aria-disabled')).toBe('true');
    expect(dialog.text()).toContain(sharedText('tagTeam.dialog.cost', { cost: 3, hope: 4 }));
    expect(dialog.text()).toContain(sharedText('tagTeam.dialog.usage', { used: 0, max: 1 }));
    expect(dialog.text()).toContain(sharedText('tagTeam.dialog.guidance', { partners: 'Bex', fear: 2 }));
    // The rings need a partner with the other ring: Bex, chosen first, has none.
    const cards = ways(dialog).querySelectorAll('button');
    expect(cards[1].getAttribute('aria-disabled')).toBe('true');
    expect(cards[1].title).toBe(sharedText('tagTeam.blocked.pair', { name: 'Bex', way: 'Test Rings' }));
    await go(dialog).click();
    expect(start).toHaveBeenCalledWith('standard', ['bex']);
  });

  it('follows the chosen partner\'s cost and the way\'s partner count, and shows the host\'s refusal', async () => {
    const start = vi.fn(async () => { throw new Error('host says no'); });
    const { dialog } = await open(options({ hope: 6 }), start);
    await partners(dialog).querySelectorAll('button')[1].click();
    expect(dialog.text()).toContain(sharedText('tagTeam.dialog.cost', { cost: 2, hope: 6 }));
    await ways(dialog).querySelectorAll('button')[2].click();
    // Belt of Unity: two partners; Dun stays chosen and a second one is missing.
    expect(dialog.text()).toContain(sharedText('tagTeam.dialog.partnersLabel'));
    expect(go(dialog).disabled).toBe(true);
    expect(dialog.text()).toContain(sharedPlural('tagTeam.blocked.choosePartners', 2, { count: 2 }));
    await partners(dialog).querySelectorAll('button')[0].click();
    expect(go(dialog).disabled).toBe(false);
    await go(dialog).click();
    await settle();
    expect(start).toHaveBeenCalledWith(BELT.id, ['bex', 'dun']);
    expect(dialog.open).toBe(true);
    expect(dialog.text()).toContain('host says no');
  });

  it('cannot start without uses left or while the character is already in a Tag Team', async () => {
    const used = await open(options({ used: 1, ways: [STANDARD] }));
    expect(go(used.dialog).disabled).toBe(true);
    expect(used.dialog.text()).toContain(sharedText('tagTeam.blocked.noUses', { used: 1, max: 1 }));
    const busy = await open(options(), undefined, true);
    expect(go(busy.dialog).disabled).toBe(true);
    expect(busy.dialog.text()).toContain(sharedText('tagTeam.blocked.busy'));
  });
});

const roll = (over: Partial<NonNullable<TagTeam['participants'][number]['roll']>> = {}) =>
  ({ id: 5, ts: 50, label: 'Longsword', total: 14, hope: 9, fear: 3, outcome: 'hope' as const, success: true, attack: true, ...over });

describe('Tag Team phases', () => {
  it('derives rolling, picking, damage and readiness like the host', () => {
    const team: TagTeam = { id: 'abc12345', initiatorId: 'ari', createdTs: 1, way: { id: 'standard' }, hopeSpent: 3, countsLimit: true,
      participants: [{ actorId: 'ari', name: 'Ari', effectId: 'tagteam-abc12345-0', hopeClaimed: false },
        { actorId: 'bex', name: 'Bex', effectId: 'tagteam-abc12345-1', hopeClaimed: false, roll: roll() }] };
    expect([tagTeamRolling(team), tagTeamPicking(team)]).toEqual([true, false]);
    team.participants[0].roll = roll({ attack: false });
    expect([tagTeamRolling(team), tagTeamPicking(team), tagTeamNeedsDamage(team)]).toEqual([false, true, false]);
    Object.assign(team, { chosen: 'bex', outcome: 'hope', success: true });
    expect([tagTeamNeedsDamage(team), tagTeamDamageReady(team)]).toEqual([true, false]);
    team.participants[1].damage = { id: 6, ts: 60, total: 9, type: 'physical' };
    expect(tagTeamDamageReady(team)).toBe(true);
    team.success = false;
    expect(tagTeamNeedsDamage(team)).toBe(false);
  });

  it('recognises a Tag Team roll by its option tag only', () => {
    expect(isTagTeamRoll({ source: 'attack,option:effect:tagteam-abc12345-0:tag-team' })).toBe(true);
    expect(isTagTeamRoll({ source: 'attack,option:effect:help-1:tag-team' })).toBe(false);
    expect(isTagTeamRoll({})).toBe(false);
  });

  it('keeps the tagTeams map state path of a delta', () => {
    const store = new Store();
    store.applySnapshot(1, {});
    const teams: TagTeam[] = [{ id: 'abc12345', initiatorId: 'ari', createdTs: 1, way: { id: 'standard' }, hopeSpent: 3, countsLimit: true, participants: [] }];
    expect(store.applyDelta(2, [{ op: 'set', path: 'tagTeams', value: teams }])).toBe('ok');
    expect(store.state?.tagTeams).toEqual(teams);
    expect(store.changed.has('tagTeams')).toBe(true);
  });
});

describe('Tag Team chat cards', () => {
  const tagged: RollMessage = { id: 5, ts: 50, fromId: 'p-bex', from: 'Bex', kind: 'duality', label: 'Longsword', expression: '2d12+2',
    rolls: [9, 3], total: 14, actorId: 'bex', source: 'attack,action,option:effect:tagteam-abc12345-1:tag-team' };

  it('marks a Tag Team roll card with a badge and a note', () => {
    installFakeDom();
    const card = renderLogEntry({ kind: 'roll', m: tagged }, 'p-bex') as unknown as FakeElement;
    expect(card.querySelector('.roll-outcome.tag-team')?.text()).toBe(sharedText('tagTeam.card.badge'));
    expect(card.text()).toContain(sharedText('tagTeam.card.note'));
    const plain = renderLogEntry({ kind: 'roll', m: { ...tagged, source: 'attack,action' } }, 'p-bex') as unknown as FakeElement;
    expect(plain.querySelector('.roll-outcome.tag-team')).toBeNull();
    expect(plain.text()).not.toContain(sharedText('tagTeam.card.note'));
  });

  const summary = (over: Partial<TagTeamSummary> = {}): TagTeamSummary => ({
    id: 'abc12345', initiatorId: 'ari', createdTs: 1, way: { id: 'standard' }, hopeSpent: 3, countsLimit: true,
    participants: [
      { actorId: 'ari', name: 'Ari', effectId: 'tagteam-abc12345-0', hopeClaimed: true, roll: roll({ label: 'Greatsword', total: 19, outcome: 'fear' }),
        damage: { id: 7, ts: 70, total: 15, type: 'physical' } },
      { actorId: 'bex', name: 'Bex', effectId: 'tagteam-abc12345-1', hopeClaimed: true, roll: roll(), damage: { id: 8, ts: 80, total: 11, type: 'magic' } }],
    chosen: 'bex', chosenBy: 'ari', outcome: 'hope', success: true, damageType: 'physical',
    ended: false, hopeGained: ['ari', 'bex'], damageTotal: 26, ...over });

  it('summarises the result, the unused roll, the combined damage and the Hope gained', () => {
    installFakeDom();
    const card = renderLogEntry({ kind: 'chat', m: { id: 9, ts: 90, fromId: 'p-ari', from: 'Ari', actorId: 'ari', text: 'summary text',
      tagTeam: summary() } }, 'dm') as unknown as FakeElement;
    const text = card.text();
    expect(card.className).toContain('tag-team-report');
    expect(text).not.toContain('summary text');
    expect(text).toContain(sharedText('tagTeam.summaryCard.chosen', { name: 'Bex', label: 'Longsword' }));
    expect(text).toContain(sharedText('tagTeam.summaryCard.unused', { name: 'Ari', label: 'Greatsword', total: 19 }));
    expect(text).toContain(sharedText('tagTeam.summaryCard.damageTotal', { total: 26, type: sharedText('tagTeam.card.typeName.physical') }));
    expect(text).toContain(sharedText('tagTeam.summaryCard.hopeSpent', { name: 'Ari', hope: 3 }));
    expect(text).toContain(sharedText('tagTeam.summaryCard.hopeGained', { names: 'Ari [tagTeam.summaryCard.namesJoin] Bex' }));
    expect(text).not.toContain(sharedText('tagTeam.summaryCard.ended'));
  });

  it('shows the Fear added, or that the Tag Team ended', () => {
    installFakeDom();
    const fear = renderLogEntry({ kind: 'chat', m: { id: 9, ts: 90, fromId: 'p-ari', from: 'Ari', text: '',
      tagTeam: summary({ outcome: 'fear', fearAdded: 2, hopeGained: [] }) } }, 'dm') as unknown as FakeElement;
    expect(fear.text()).toContain(sharedText('tagTeam.summaryCard.fearAdded', { count: 2 }));
    const ended = renderLogEntry({ kind: 'chat', m: { id: 9, ts: 90, fromId: 'p-ari', from: 'Ari', text: '',
      tagTeam: summary({ chosen: undefined, ended: true, hopeGained: [], damageTotal: undefined,
        participants: [{ actorId: 'ari', name: 'Ari', effectId: 'tagteam-abc12345-0', hopeClaimed: false, roll: roll() }] }) } }, 'dm') as unknown as FakeElement;
    expect(ended.text()).toContain(sharedText('tagTeam.summaryCard.ended'));
    expect(ended.querySelector('.tag-team-result')).toBeNull();
  });
});
