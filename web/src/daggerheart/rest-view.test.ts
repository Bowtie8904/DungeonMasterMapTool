// The rest dialog's target row of a move that can be aimed at another character: the resting character by default, a menu of
// names and portraits only, and the chosen character's ID in the rest the host commits.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { openRestDialog } from './rest-view';
import { sharedText } from './text-catalog';
import { FakeElement, installFakeDom } from '../test-support/fake-dom';
import { REST_ALLY, restAllyContext } from '../test-support/rest';
import type { FeatureRequest } from '../api';
import { fakeThrownDice, type ThrownDice } from '../test-support/thrown-dice';

let dice: ThrownDice | undefined;
afterEach(() => { vi.unstubAllGlobals(); dice?.restore(); dice = undefined; });

const resting = () => {
  const c = emptyCharacter('Mira');
  c.mancer = { done: true };
  c.level = 1;
  c.hp.slots = 6; c.hp.on = 4;
  c.armorTrack.slots = 4; c.armorTrack.on = 2;
  return c;
};

function open(commit = vi.fn(async (_rest: NonNullable<FeatureRequest['rest']>) => {})) {
  const dom = installFakeDom();
  const c = resting();
  const actors = restAllyContext().actors!;
  openRestDialog(new FakeElement('div') as unknown as HTMLElement, c, 'short', () => {}, commit, {
    actors: () => ({ ...actors }), self: 'mira', identities: id => id === 'mira' ? { color: '#123456', mine: true } : { image: 'ally.png' } });
  const select = () => dom.body.querySelectorAll('select')[0];
  const pick = async (move: string) => { select().value = move; await select().dispatch('change'); };
  const go = () => dom.body.buttons(sharedText('restDialog.go.short'))[0];
  const pill = () => dom.body.querySelector('.dh-rest-target-pill');
  return { dom, c, commit, pick, go, pill };
}

describe('the rest dialog\'s target of a move aimed at another character', () => {
  it('shows no target row for a move that cannot be aimed at another character', async () => {
    const { dom, pick } = open();
    await pick('stress');
    expect(dom.body.querySelector('.dh-rest-target')).toBeNull();
  });

  it('defaults to the resting character, and the rest then clears its own HP without the host', async () => {
    const { pick, go, pill, commit, c } = open();
    await pick('tend');
    expect(pill()!.querySelector('.dh-rest-target-name')!.text()).toBe('Mira');
    expect(pill()!.getAttribute('aria-haspopup')).toBe('menu');
    await go().click();
    expect(commit).not.toHaveBeenCalled();
    expect(c.hp.on).toBeLessThan(4);
  });

  it('lists the resting character first, marked as yours, then the others by name only, and sends the chosen one to the host', async () => {
    const { dom, pick, go, pill, commit, c } = open();
    await pick('tend');
    await pill()!.click();
    const menu = dom.body.querySelector('.dh-rest-target-menu')!;
    const items = menu.buttons();
    expect(items.map(item => item.querySelector('.popup-menu-label')!.text())).toEqual(['Mira', 'Ally']);
    expect(items.map(item => item.querySelector('.popup-menu-marker')?.text())).toEqual([sharedText('choice.you'), undefined]);
    expect(items.map(item => item.getAttribute('aria-checked'))).toEqual(['true', 'false']);
    // Names, portraits and the marker only: no track, stat or number of another character.
    expect(menu.text()).toBe(`MMira${sharedText('choice.you')}Ally`);
    expect(menu.text()).not.toMatch(/\d/);
    await items[1].click();
    expect(pill()!.querySelector('.dh-rest-target-name')!.text()).toBe('Ally');
    await go().click();
    expect(commit).toHaveBeenCalledOnce();
    const rest = commit.mock.calls[0][0];
    expect(rest.picks[0]).toEqual({ move: 'tend', ally: REST_ALLY });
    expect(rest.result.allyMoves!.map(move => [move.move, move.target])).toEqual([['tend', REST_ALLY]]);
    // The resting character's own HP is untouched; the host clears the ally's.
    expect(rest.sheet.hp.on).toBe(4);
    expect(c.hp.on).toBe(4);
  });
});

describe('the dice of the rest dialog', () => {
  const choose = async (dom: ReturnType<typeof installFakeDom>, slot: number, move: string) => {
    const select = dom.body.querySelectorAll('select')[slot];
    select.value = move;
    await select.dispatch('change');
  };

  it('throws the dice of every rolled move together, once, only on the rest button, and applies exactly their faces', async () => {
    dice = fakeThrownDice(() => [2, 3]);
    const { dom, c, go, commit } = open();
    c.stress.slots = 6; c.stress.on = 5;
    await choose(dom, 0, 'tend');
    await choose(dom, 1, 'stress');
    // Choosing moves (each redraw of the dialog) throws nothing.
    expect(dice.throws).toEqual([]);
    await go().click();
    expect(dice.throws).toEqual([[4, 4]]);
    expect(commit).not.toHaveBeenCalled();
    // Tend: 2 + tier 1 = 3 HP; Clear Stress: 3 + 1 = 4 Stress.
    expect(c.hp.on).toBe(1);
    expect(c.stress.on).toBe(1);
  });

  it('retries a rest whose commit failed with the dice already thrown', async () => {
    dice = fakeThrownDice(() => [4]);
    const commit = vi.fn(async (_rest: NonNullable<FeatureRequest['rest']>) => {});
    commit.mockRejectedValueOnce(new Error('offline'));
    const { dom, pick, pill, go } = open(commit);
    await pick('tend');
    await pill()!.click();
    await dom.body.querySelector('.dh-rest-target-menu')!.buttons()[1].click();
    await go().click();
    await go().click();
    expect(dice.throws).toEqual([[4]]);
    expect(commit).toHaveBeenCalledTimes(2);
    expect(commit.mock.calls.map(call => call[0].result.allyMoves![0].amount)).toEqual([5, 5]);
  });
});
