import { afterEach, describe, expect, it, vi } from 'vitest';
import { pickActor } from './actor-picker';
import { installFakeDom, openDialog } from './test-support/fake-dom';
import { chosenLabels, findChoice, pickChoice } from './test-support/choice';

afterEach(() => vi.unstubAllGlobals());

describe('pickActor', () => {
  it('chooses a single actor without asking', async () => {
    installFakeDom();
    expect(await pickActor([{ id: 'a', name: 'Ava' }], 'Add to', 'Add')).toEqual({ id: 'a', name: 'Ava' });
    expect(await pickActor([], 'Add to', 'Add')).toBeNull();
  });

  it('asks with a character picker, Cancel left of the primary button', async () => {
    const { body } = installFakeDom();
    const actors = [{ id: 'a', name: 'Ava', artwork: 'ava.png' }, { id: 'b', name: 'Bo' }];
    const picked = pickActor(actors, 'Add Rope to', 'Add');
    const dialog = openDialog(body, 'Add Rope to')!;
    const picker = findChoice(dialog, 'Receiving character')!;
    expect(chosenLabels(picker)).toEqual(['Ava']);
    expect(picker.querySelectorAll('.choice-person').map(row => row.querySelector('.choice-portrait')!.text())).toEqual(['', 'B']);
    expect(dialog.querySelectorAll('button').filter(button => !button.classList.contains('choice-card')).map(button => button.text()).slice(-2))
      .toEqual(['Cancel', 'Add']);
    await pickChoice(picker, 'Bo');
    await dialog.buttons('Add')[0].click();
    expect(await picked).toEqual(actors[1]);
  });

  it('resolves null when cancelled', async () => {
    const { body } = installFakeDom();
    const picked = pickActor([{ id: 'a', name: 'Ava' }], 'Grab', 'Grab', true);
    await openDialog(body, 'Grab')!.buttons('Cancel')[0].click();
    expect(await picked).toBeNull();
  });
});
