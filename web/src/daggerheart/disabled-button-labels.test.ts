// A disabled sheet button keeps its label; why it is disabled is its tooltip and its accessible description.
import { afterEach, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { setDisabledReason } from '../core/dom';
import { emptyCharacter } from './data';
import { MAX_LEVEL } from './rules';
import { renderSheetView } from './view';
import { sharedText } from './text-catalog';

afterEach(() => { vi.unstubAllGlobals(); });

it('sets and clears the reason without touching the label', () => {
  installFakeDom();
  const button = document.createElement('button');
  button.textContent = 'Evolution (3 Hope)';
  setDisabledReason(button, 'Not enough Hope', 'Spend 3 Hope');
  const fake = button as unknown as FakeElement;
  expect([fake.text(), button.disabled, button.title, fake.getAttribute('aria-description')]).toEqual(['Evolution (3 Hope)', true, 'Not enough Hope', 'Not enough Hope']);
  setDisabledReason(button, undefined, 'Spend 3 Hope');
  expect([fake.text(), button.disabled, button.title, fake.getAttribute('aria-description')]).toEqual(['Evolution (3 Hope)', false, 'Spend 3 Hope', null]);
});

it('keeps the labels of the death move, Help an Ally and level-up buttons when they are disabled', async () => {
  installFakeDom();
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.level = MAX_LEVEL;
  c.hp.slots = 6;
  c.hp.on = 2;
  const root = renderSheetView({ character: c, onRoll: () => true }) as unknown as FakeElement;
  await settle();
  const state = (label: string) => {
    const button = root.buttons(label)[0];
    return [button.disabled, button.title, button.getAttribute('aria-description')];
  };
  const pending = sharedText('death.blocked.pending');
  expect(state(sharedText('sheet.header.deathMove'))).toEqual([true, pending, pending]);
  const offline = sharedText('sheet.header.helpAllyUnavailable');
  expect(state(sharedText('sheet.header.helpAlly'))).toEqual([true, offline, offline]);
  const noTagTeam = sharedText('sheet.header.tagTeamUnavailable');
  expect(state(sharedText('sheet.header.tagTeam'))).toEqual([true, noTagTeam, noTagTeam]);
  const max = sharedText('sheet.levelUp.max');
  expect(state(sharedText('sheet.levelUp.button'))).toEqual([true, max, max]);
});
