import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { button, closeDialog, hideDialog, openDialog, showDialog } from './dom';

/** Runs the dialog's own listeners for a key press on `target` and tells whether one prevented its default. */
async function press(dialog: FakeElement, key: string, target: FakeElement, modifiers: Partial<KeyboardEvent> = {}): Promise<boolean> {
  let prevented = false;
  const event = { type: 'keydown', key, target, defaultPrevented: false, isComposing: false, shiftKey: false, ctrlKey: false,
    altKey: false, metaKey: false, ...modifiers, preventDefault() { prevented = true; this.defaultPrevented = true; }, stopPropagation() {} };
  for (const handler of [...dialog.listeners.get('keydown') ?? []]) await handler(event as never);
  return prevented;
}

describe('openDialog', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  it('adds the wide class only to a dialog opened as wide', () => {
    const wide = openDialog({ class: 'test', title: 'Cards', wide: true }) as unknown as FakeElement;
    const standard = openDialog({ class: 'test', title: 'Plain' }) as unknown as FakeElement;
    expect([wide.classList.contains('wide'), standard.classList.contains('wide')]).toEqual([true, false]);
    expect(standard.className).toBe('modal test');
  });

  it('hides a dialog while its action finishes, shows it again with its state, and removes it on close', () => {
    const closed = vi.fn();
    const field = document.createElement('input');
    const dialog = openDialog({ class: 'test', title: 'Rest', body: [field], onClose: closed });
    const fake = dialog as unknown as FakeElement;
    hideDialog(dialog);
    expect(fake.open).toBe(false);
    expect(closed).not.toHaveBeenCalled();
    expect(fake.parentElement).toBe(dom.body);
    showDialog(dialog);
    expect(fake.open).toBe(true);
    hideDialog(dialog);
    closeDialog(dialog);
    expect(closed).toHaveBeenCalledOnce();
    expect(fake.parentElement).toBeNull();
    showDialog(dialog);
    expect(fake.open).toBe(false);
  });

  function open(extra: { cancelDisabled?: boolean; primaryDisabled?: boolean; withCancel?: boolean } = {}) {
    const calls: string[] = [];
    let dialog: HTMLDialogElement;
    const cancel = button('Cancel', () => { calls.push('cancel'); dialog.close(); });
    const go = button('Go', () => calls.push('go'), { class: 'primary' });
    cancel.disabled = !!extra.cancelDisabled;
    go.disabled = !!extra.primaryDisabled;
    const field = document.createElement('input');
    const notes = document.createElement('textarea');
    dialog = openDialog({ class: 'test', title: 'Test dialog', body: [field, notes], actions: [cancel, go],
      ...extra.withCancel === false ? {} : { cancel }, primary: go, onClose: () => calls.push('closed') });
    return { calls, dialog: dialog as unknown as FakeElement, field: field as unknown as FakeElement,
      notes: notes as unknown as FakeElement, go: go as unknown as FakeElement };
  }

  it('is named by its title and has the modal class', () => {
    const { dialog } = open();
    expect(dialog.ariaLabel).toBe('Test dialog');
    expect(dialog.classList.contains('modal')).toBe(true);
    expect(dialog.open).toBe(true);
  });

  it('cancels on Escape through the Cancel button, running onClose', async () => {
    const { calls, dialog, field } = open();
    expect(await press(dialog, 'Escape', field)).toBe(true);
    expect(calls).toEqual(['cancel', 'closed']);
    expect(dom.body.querySelector('dialog')).toBeNull();
  });

  it('ignores Escape while Cancel is disabled', async () => {
    const { calls, dialog, field } = open({ cancelDisabled: true });
    await press(dialog, 'Escape', field);
    expect(calls).toEqual([]);
    expect(dialog.open).toBe(true);
  });

  it('closes on Escape without a Cancel button, and on the native cancel event', async () => {
    const { calls, dialog, field } = open({ withCancel: false });
    await press(dialog, 'Escape', field);
    expect(calls).toEqual(['closed']);
    const other = open({ withCancel: false });
    await other.dialog.dispatch('cancel');
    expect(other.calls).toEqual(['closed']);
  });

  it('runs the main action on Enter in a field, but not in a textarea or while it is disabled', async () => {
    const { calls, dialog, field, notes, go } = open();
    expect(await press(dialog, 'Enter', field)).toBe(true);
    expect(calls).toEqual(['go']);
    await press(dialog, 'Enter', notes);
    await press(dialog, 'Enter', go);
    await press(dialog, 'Enter', field, { shiftKey: true });
    expect(calls).toEqual(['go']);
    const disabled = open({ primaryDisabled: true });
    expect(await press(disabled.dialog, 'Enter', disabled.field)).toBe(false);
    expect(disabled.calls).toEqual([]);
  });

  it('leaves Enter in a form to the form', async () => {
    const form = document.createElement('form');
    const input = document.createElement('input');
    form.append(input);
    const go = button('Go', () => { throw new Error('must not run'); });
    const dialog = openDialog({ class: 'test', ariaLabel: 'Form', body: [form], actions: [go], primary: go }) as unknown as FakeElement;
    expect(await press(dialog, 'Enter', input as unknown as FakeElement)).toBe(false);
  });

  it('does nothing on a click on the backdrop', async () => {
    const { calls, dialog } = open();
    await dialog.dispatch('click');
    expect(calls).toEqual([]);
    expect(dialog.open).toBe(true);
  });
});
