// The app's one confirmation dialog: a destructive action is drawn in the danger style, and Cancel (or its own label) has the focus.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeDom, type FakeElement } from './test-support/fake-dom';
import { confirmDialog } from './dialogs';

describe('confirmDialog', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  const open = () => {
    const dialog = dom.body.querySelector('dialog')!;
    const [keep, accept] = dialog.querySelectorAll('button') as FakeElement[];
    return { dialog, keep, accept };
  };

  it('draws a destructive action in the danger style, with its own cancel label focused', async () => {
    const answer = confirmDialog('Your choices will be lost.', 'Discard character?', 'Discard', { danger: true, cancelLabel: 'Keep editing' });
    const { dialog, keep, accept } = open();
    expect([dialog.ariaLabel, keep.text(), accept.text()]).toEqual(['Discard character?', 'Keep editing', 'Discard']);
    expect(accept.classList.contains('danger')).toBe(true);
    expect(accept.classList.contains('primary')).toBe(false);
    expect((document as unknown as { activeElement: unknown }).activeElement).toBe(keep);
    await accept.click();
    expect(await answer).toBe(true);
  });

  it('keeps the primary style and Cancel otherwise, and resolves false on Cancel', async () => {
    const answer = confirmDialog('Send again?', 'Confirm', 'Send');
    const { keep, accept } = open();
    expect([keep.text(), accept.classList.contains('primary'), accept.classList.contains('danger')]).toEqual(['Cancel', true, false]);
    await keep.click();
    expect(await answer).toBe(false);
  });
});
