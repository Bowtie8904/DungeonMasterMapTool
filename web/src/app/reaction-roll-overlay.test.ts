// The Reaction Roll panel on the map and the reaction prompt's buttons: the recorded rolls with their totals and results, the roll
// button for the player's characters that have not rolled yet (tagged for the open reaction roll), and the plain roll once the
// prompt's reaction roll ended.
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { GroupActionSheet } from '../daggerheart/group-action';
import { reactionRollButtons, setLiveReactionRolls } from '../daggerheart/reaction-roll';
import { sharedText } from '../daggerheart/text-catalog';
import { normalizeState, type ReactionRoll, type ReactionRollEntry } from '../protocol';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { ReactionRollOverlay } from './reaction-roll-overlay';

afterEach(() => { vi.unstubAllGlobals(); setLiveReactionRolls([]); });

const entry = (over: Partial<ReactionRollEntry> = {}): ReactionRollEntry =>
  ({ actorId: 'bex', name: 'Bex', roll: { id: 7, ts: 70, label: 'Agility', total: 13, crit: false }, success: true, ...over });
const reaction = (over: Partial<ReactionRoll> = {}): ReactionRoll => ({ id: 'rct123', createdTs: 1, trait: 'Agility', judged: true, rolls: [], ...over });

function overlay(reactions: ReactionRoll[], playerId: string) {
  installFakeDom();
  const reactionRoll = vi.fn((..._args: unknown[]) => true);
  const sheet = { bus: { reactionRoll } } as unknown as GroupActionSheet;
  const state = normalizeState({ actors: [{ id: 'ari', name: 'Ari', ownerId: 'p-ari' }, { id: 'bex', name: 'Bex', ownerId: 'p-bex' },
    { id: 'cor', name: 'Cor', ownerId: 'p-ari' }], reactionRolls: reactions });
  const panel = new ReactionRollOverlay({ store: { state }, ownActors: () => state.actors.filter(actor => actor.ownerId === playerId),
    toast: vi.fn(), sheet: async () => sheet });
  panel.render();
  const element = panel.element as unknown as FakeElement;
  return { element, reactionRoll, labels: () => element.buttons().map(button => button.text()) };
}

describe('Reaction Roll panel', () => {
  it('is hidden without an open reaction roll', () => {
    expect(overlay([], 'p-ari').element.classList.contains('hidden')).toBe(true);
  });

  it('shows each recorded roll with its label, total and judged result', () => {
    const { element, labels } = overlay([reaction({ rolls: [entry(),
      entry({ actorId: 'ari', name: 'Ari', success: false, roll: { id: 8, ts: 80, label: 'Agility', total: 9, crit: false } }),
      entry({ actorId: 'cor', name: 'Cor', success: undefined, roll: { id: 9, ts: 90, label: 'Agility', total: 11, crit: false } })] })], 'p-bex');
    const text = element.text();
    expect(text).toContain(sharedText('reactionRoll.panel.trait', { trait: 'Agility' }));
    expect(text).toContain(sharedText('reactionRoll.panel.roll', { name: 'Bex', label: 'Agility' }));
    expect(text).toContain('13');
    expect(text).toContain('11');
    expect(text).toContain(sharedText('reactionRoll.panel.success'));
    expect(text).toContain(sharedText('reactionRoll.panel.failure'));
    // Bex rolled already: no button for them.
    expect(labels()).toEqual([]);
  });

  it('offers the roll to each own character that has not rolled, tagged for the reaction roll', async () => {
    const { element, reactionRoll, labels } = overlay([reaction({ rolls: [entry({ actorId: 'cor', name: 'Cor' })] })], 'p-ari');
    expect(element.text()).not.toContain(sharedText('reactionRoll.panel.noRolls'));
    const label = sharedText('rollButtons.reaction.label', { actor: 'Ari', trait: 'Agility' });
    expect(labels()).toEqual([label]);
    await element.buttons(label)[0].click();
    await settle();
    expect(reactionRoll).toHaveBeenCalledWith('Agility', 'Agility', ['reactionPrompt:rct123']);
  });
});

describe('Reaction prompt buttons', () => {
  it('open a plain reaction roll once the reaction roll ended', async () => {
    installFakeDom();
    const reactionRoll = vi.fn((..._args: unknown[]) => true);
    const buttons = reactionRollButtons('Strength', undefined, { ownActors: () => [{ id: 'ari', name: 'Ari', ownerId: 'p-ari' }],
      sheet: async () => ({ bus: { reactionRoll } }) as unknown as GroupActionSheet, toast: vi.fn() });
    expect(buttons.map(button => (button as unknown as FakeElement).text())).toEqual([sharedText('rollButtons.reaction.button', { trait: 'Strength' })]);
    await (buttons[0] as unknown as FakeElement).click();
    await settle();
    expect(reactionRoll).toHaveBeenCalledWith('Strength', 'Strength');
  });
});
