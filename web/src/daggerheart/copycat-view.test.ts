import { afterEach, expect, it, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { chooseCopycatCard } from './copycat-view';
import { emptyCharacter, type DomainCard } from './data';
import { sharedText } from './text-catalog';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { choiceButtons, findChoice, pickChoice } from '../test-support/choice';

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });
const card = (name: string, level: number): DomainCard => ({ name, level, domain: 'Grace', type: 'Ability', recall: 1, text: '' });

it('filters cards case-insensitively and restores all cards when search is cleared', async () => {
  const css = readFileSync(new URL('./sheet.css', import.meta.url), 'utf8');
  expect(css).toMatch(/\.dh-copycat-dialog\s+\.dh-copycat-list\s+\[hidden\]\s*\{\s*display:\s*none\s*!important;\s*\}/);
  const { body } = installFakeDom();
  const c = emptyCharacter('Caster');
  const closed = chooseCopycatCard(c, [
    { actorId: 'one', actorName: 'Mage', card: { ...card('Fire spell', 2), domain: 'Codex' } },
    { actorId: 'two', actorName: 'Bard', card: card('Song', 3) },
  ], vi.fn(async () => {}));
  const dialog = openDialog(body)!;
  const input = dialog.querySelector('input')!;
  expect(input.placeholder).toBe(sharedText('copycat.searchPlaceholder'));
  const cards = choiceButtons(findChoice(dialog, sharedText('copycat.title'))!);
  input.value = 'CODEX fire';
  await input.dispatch('input');
  expect(cards.map(row => row.hidden)).toEqual([false, true]);
  input.value = 'bard';
  await input.dispatch('input');
  expect(cards.map(row => row.hidden)).toEqual([true, false]);
  input.value = 'missing';
  await input.dispatch('input');
  expect(cards.every(row => row.hidden)).toBe(true);
  expect(dialog.querySelectorAll('p').find(node => node.text() === sharedText('copycat.noMatch'))!.hidden).toBe(false);
  input.value = '';
  await input.dispatch('input');
  expect(cards.every(row => !row.hidden)).toBe(true);
  await dialog.buttons(sharedText('dialog.cancel'))[0].click();
  await closed;
});

it('disables unaffordable copies and leaves Hope untouched when submission fails or is canceled', async () => {
  const { body } = installFakeDom();
  const c = emptyCharacter('Caster');
  c.hope.on = 2;
  const submit = vi.fn(async () => { throw new Error('Source card was vaulted.'); });
  const closed = chooseCopycatCard(c, [card('One', 1), card('Five', 5)].map(card => ({ actorId: 'other', actorName: 'Other', card })), submit);
  const dialog = openDialog(body)!;
  expect(dialog.className).toContain('dh-copycat-dialog');
  expect(dialog.classList.contains('wide')).toBe(true);
  const picker = findChoice(dialog, sharedText('copycat.title'))!;
  expect(picker.classList.contains('dh-copycat-list')).toBe(true);
  // Each card's description: the character it comes from as the subtitle, then the card text.
  expect(choiceButtons(picker)[0].querySelector('.card-subtitle')!.text()).toBe(sharedText('copycat.from', { actor: 'Other' }));
  expect(choiceButtons(picker)[0].querySelector('.card-feature-text')).not.toBeNull();
  const footer = dialog.children.at(-1) as FakeElement;
  expect(footer.className).toBe('acts');
  // One primary copy button in the footer, enabled once an affordable card is chosen; it names that card's cost.
  const copy = footer.querySelectorAll('button')[1];
  expect([copy.className, copy.disabled]).toEqual(['primary', true]);
  const five = choiceButtons(picker)[1];
  expect([five.getAttribute('aria-disabled'), five.title]).toEqual(['true', sharedText('copycat.requires', { cost: 3, hope: 2 })]);
  await pickChoice(picker, 'Five');
  expect(copy.disabled).toBe(true);
  await pickChoice(picker, 'One');
  expect([copy.text(), copy.disabled]).toEqual([sharedText('copycat.copy', { cost: 1 }), false]);
  await copy.click();
  expect(submit).toHaveBeenCalledOnce();
  expect(dialog.text()).toContain('Source card was vaulted.');
  expect(dialog.open).toBe(true);
  expect(c.hope.on).toBe(2);
  await dialog.buttons(sharedText('dialog.cancel'))[0].click();
  await closed;
  expect(c.hope.on).toBe(2);
});

it('opens at once with a loading note while the cards download, then shows them or the download error', async () => {
  const { body } = installFakeDom();
  const c = emptyCharacter('Caster');
  let deliver!: (list: Array<{ actorId: string; actorName: string; card: DomainCard }>) => void;
  const closed = chooseCopycatCard(c, new Promise(resolve => { deliver = resolve; }), vi.fn(async () => {}));
  const dialog = openDialog(body)!;
  expect(dialog.querySelector('.loading-note')!.text()).toBe(sharedText('copycat.loading'));
  expect(findChoice(dialog, sharedText('copycat.title'))).toBeUndefined();
  deliver([{ actorId: 'other', actorName: 'Other', card: card('One', 1) }]);
  await settle();
  expect(dialog.querySelector('.loading-note')).toBeNull();
  expect(choiceButtons(findChoice(dialog, sharedText('copycat.title'))!)).toHaveLength(1);
  await dialog.buttons(sharedText('dialog.cancel'))[0].click();
  await closed;

  const failed = chooseCopycatCard(c, Promise.reject(new Error('Host unreachable.')), vi.fn(async () => {}));
  const second = openDialog(body)!;
  await settle();
  expect(second.querySelector('.loading-note')).toBeNull();
  expect(second.text()).toContain('Host unreachable.');
  await second.buttons(sharedText('dialog.cancel'))[0].click();
  await failed;
});
