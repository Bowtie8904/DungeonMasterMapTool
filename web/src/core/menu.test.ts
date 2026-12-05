// The popup menu: keyboard movement, Escape that closes only the menu, unavailable entries and focus return.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { el } from './dom';
import { openMenu } from './menu';

afterEach(() => { vi.unstubAllGlobals(); });

/** Runs the menu's keydown listeners with this key; returns whether the event's default was prevented. */
async function press(menu: FakeElement, key: string): Promise<boolean> {
  let prevented = false;
  const event = { type: 'keydown', key, target: menu, preventDefault: () => { prevented = true; }, stopPropagation: () => {} };
  for (const handler of menu.listeners.get('keydown') ?? []) await handler(event as never);
  return prevented;
}

function setup() {
  const dom = installFakeDom();
  const dialog = el('dialog') as unknown as FakeElement;
  const anchor = el('button') as unknown as FakeElement;
  dialog.append(anchor);
  dom.body.append(dialog);
  const chosen: string[] = [];
  const onClose = vi.fn();
  openMenu(anchor as unknown as HTMLElement, [
    { label: 'Unavailable', disabled: true, reason: 'why not', choose: () => chosen.push('Unavailable') },
    { label: 'First', choose: () => chosen.push('First') },
    { label: 'Second', choose: () => chosen.push('Second') },
  ], { onClose });
  const menu = dialog.querySelector('.popup-menu')!;
  return { dom, anchor, menu, chosen, onClose, items: menu.buttons() };
}

describe('openMenu', () => {
  it('opens in the anchor\'s dialog with focus on the first available entry and moves with the arrow keys', async () => {
    const { dom, menu, items } = setup();
    expect(menu.role).toBe('menu');
    expect(dom.document.activeElement).toBe(items[1]);
    expect(await press(menu, 'ArrowDown')).toBe(true);
    expect(dom.document.activeElement).toBe(items[2]);
    await press(menu, 'ArrowDown');
    expect(dom.document.activeElement, 'wraps around').toBe(items[0]);
    await press(menu, 'End');
    expect(dom.document.activeElement).toBe(items[2]);
  });

  it('shows an unavailable entry with its reason and does not choose it', async () => {
    const { menu, items, chosen } = setup();
    expect(items[0].getAttribute('aria-disabled')).toBe('true');
    expect(items[0].text()).toContain('why not');
    await items[0].click();
    expect(chosen).toEqual([]);
    expect(menu.parent).not.toBeNull();
  });

  it('closes on a choice and returns focus to the anchor', async () => {
    const { dom, anchor, menu, items, chosen, onClose } = setup();
    await items[2].click();
    expect(chosen).toEqual(['Second']);
    expect(menu.parent).toBeNull();
    expect(dom.document.activeElement).toBe(anchor);
    expect(onClose).toHaveBeenCalledOnce();
  });

  it('consumes Escape, so only the menu closes', async () => {
    const { dom, anchor, menu, chosen } = setup();
    expect(await press(menu, 'Escape')).toBe(true);
    expect(menu.parent).toBeNull();
    expect(chosen).toEqual([]);
    expect(dom.document.activeElement).toBe(anchor);
  });
});
