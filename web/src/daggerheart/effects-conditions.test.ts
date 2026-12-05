// The Effects tab's condition toggles: one pill per built-in token condition and a Custom pill, acting through the sheet's
// `conditions` option (the token menu's command); without a token on the map they are disabled and say why.
import { afterEach, expect, it, vi } from 'vitest';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { emptyCharacter } from './data';
import { renderSheetView } from './view';
import { sharedText } from './text-catalog';
import type { SheetConditions } from './sheet/options';

afterEach(() => { vi.unstubAllGlobals(); });

async function effectsTab(conditions?: SheetConditions) {
  installFakeDom();
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  const root = renderSheetView({ character: c, onRoll: () => true, ...conditions && { conditions } }) as unknown as FakeElement;
  await settle();
  await root.buttons(sharedText('sheet.tab.effects'))[0].click();
  await settle();
  return root.querySelectorAll('button.condition-pill');
}

const toggles = (hasToken: boolean, active: string[] = []): SheetConditions & { toggle: ReturnType<typeof vi.fn>; addCustom: ReturnType<typeof vi.fn> } =>
  ({ hasToken: () => hasToken, active: type => active.includes(type), toggle: vi.fn(), addCustom: vi.fn() });

it('shows a pressed state per condition and toggles it, and opens the custom dialog from Custom', async () => {
  const conditions = toggles(true, ['restrained']);
  const pills = await effectsTab(conditions);
  expect(pills.map(pill => [pill.text(), pill.getAttribute('aria-pressed'), pill.disabled])).toEqual([
    ['Hidden', 'false', false], ['Restrained', 'true', false], ['Vulnerable', 'false', false], [sharedText('effects.conditions.custom'), null, false]]);
  expect(pills[1].title).toBe(sharedText('effects.conditions.turnOff', { condition: 'Restrained' }));
  await pills[0].click();
  await pills[1].click();
  await pills[3].click();
  expect(conditions.toggle.mock.calls).toEqual([['hidden', true], ['restrained', false]]);
  expect(conditions.addCustom).toHaveBeenCalledOnce();
});

it('disables the pills with the reason when the character has no token on the map', async () => {
  const conditions = toggles(false);
  const pills = await effectsTab(conditions);
  const reason = sharedText('effects.conditions.noToken');
  expect(pills.map(pill => [pill.text(), pill.disabled, pill.title, pill.getAttribute('aria-description')]))
    .toEqual(['Hidden', 'Restrained', 'Vulnerable', sharedText('effects.conditions.custom')].map(label => [label, true, reason, reason]));
  await pills[0].click();
  expect(conditions.toggle).not.toHaveBeenCalled();
});

it('shows no condition toggles without the option', async () => {
  expect(await effectsTab()).toEqual([]);
});
