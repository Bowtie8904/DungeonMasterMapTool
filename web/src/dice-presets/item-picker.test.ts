import { afterEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, type FakeElement } from '../test-support/fake-dom';
import { pickItem } from './item-picker';

afterEach(() => vi.unstubAllGlobals());

const items = [{ name: 'Rope', category: 'items' }, { name: 'Health Potion', category: 'consumables' }, { name: 'Dagger', category: 'weapons' }];
const names = (dialog: FakeElement) => dialog.querySelectorAll('.preset-item-result').map(row => row.querySelector('span')!.text());

describe('pickItem', () => {
  it('searches the items and adds the chosen one, Cancel left of Add', async () => {
    const { body } = installFakeDom();
    const picked = pickItem(items);
    const dialog = openDialog(body, 'Choose an item')!;
    expect(names(dialog)).toEqual(['Rope', 'Health Potion', 'Dagger']);
    expect(dialog.querySelectorAll('.acts button').map(button => button.text())).toEqual(['Cancel', 'Add']);
    const search = dialog.querySelector('input')!;
    search.value = 'o';
    await search.dispatch('input');
    expect(names(dialog)).toEqual(['Rope', 'Health Potion']);
    search.value = 'O';
    await search.dispatch('input');
    await dialog.querySelectorAll('.preset-item-result')[1].click();
    expect(dialog.querySelector('.preset-item-result.selected span')!.text()).toBe('Health Potion');
    await dialog.buttons('Add')[0].click();
    expect(await picked).toBe('Health Potion');
  });

  it('starts on the current item and resolves null when cancelled; Add is off without a match', async () => {
    const { body } = installFakeDom();
    const picked = pickItem(items, 'dagger');
    const dialog = openDialog(body, 'Choose an item')!;
    expect(dialog.querySelector('.preset-item-result.selected span')!.text()).toBe('Dagger');
    const search = dialog.querySelector('input')!;
    search.value = 'zzz';
    await search.dispatch('input');
    expect(dialog.buttons('Add')[0].disabled).toBe(true);
    await dialog.buttons('Cancel')[0].click();
    expect(await picked).toBeNull();
  });
});
