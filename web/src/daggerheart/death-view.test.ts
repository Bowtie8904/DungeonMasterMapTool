import { afterEach, describe, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { openDeathDialog, openDeathRecovery, openScarsDialog } from './death-view';
import type { RollMessage } from '../protocol';
import { sharedText } from './text-catalog';

class Element {
  className = '';
  textContent = '';
  value = '';
  disabled = false;
  removed = false;
  isConnected = true;
  checked = false;
  max = '';
  children: Array<Element | string> = [];
  listeners = new Map<string, () => unknown>();
  constructor(readonly tag: string) {}
  get valueAsNumber(): number { return this.value === '' ? NaN : Number(this.value); }
  get text(): string { return this.textContent + this.children.map(c => typeof c === 'string' ? c : c.text).join(''); }
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  title = '';
  hidden = false;
  tabIndex = 0;
  classList = { toggle: () => {} };
  setAttribute(): void {}
  removeAttribute(): void {}
  focus(): void {}
  addEventListener(event: string, handler: () => unknown): void { this.listeners.set(event, handler); }
  remove(): void { this.removed = true; this.isConnected = false; }
  /** The element stands in for the dialog's document body too. */
  get ownerDocument(): unknown { return { body: this }; }
  showModal(): void {}
  close(): void { this.fire('close'); }
  contains(): boolean { return true; }
  fire(event: string): unknown { return this.listeners.get(event)?.(); }
  all(tag: string): Element[] {
    return [...(this.tag === tag ? [this] : []), ...this.children.flatMap(c => typeof c === 'string' ? [] : c.all(tag))];
  }
}

function root(): HTMLElement {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag) });
  return new Element('root') as unknown as HTMLElement;
}

afterEach(() => vi.unstubAllGlobals());

describe('death-move dialogs', () => {
  it('only sends the confirmed choice, disables duplicates and displays host errors', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    const take = vi.fn().mockRejectedValueOnce(new Error('Host unavailable')).mockResolvedValueOnce(undefined);
    openDeathDialog(r, c, take);
    const box = r as unknown as Element;
    // The moves are cards with their descriptions.
    expect(box.text).toContain(sharedText('death.text.risk'));
    box.all('button').find(b => b.text.startsWith(sharedText('death.title.risk')))!.fire('click');
    expect(take).not.toHaveBeenCalled();
    const confirm = box.all('button').find(b => b.text === sharedText('death.dialog.confirm'))!;
    const pending = confirm.fire('click');
    expect(confirm.disabled).toBe(true);
    await pending;
    expect(take).toHaveBeenCalledWith('risk');
    expect(box.text).toContain('Host unavailable');
    expect(confirm.disabled).toBe(false);
    await confirm.fire('click');
    expect(box.all('dialog')[0].removed).toBe(true);
  });

  it('cancels without taking a death move and rechecks HP before confirmation', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    const take = vi.fn();
    openDeathDialog(r, c, take);
    const box = r as unknown as Element;
    c.hp.on--;
    await box.all('button').find(b => b.text === sharedText('death.dialog.confirm'))!.fire('click');
    expect(take).not.toHaveBeenCalled();
    expect(box.text).toContain(sharedText('death.dialog.notAllowed'));
    box.all('button').find(b => b.text === sharedText('dialog.cancel'))!.fire('click');
    expect(box.all('dialog')[0].removed).toBe(true);
  });

  it('keeps scar adjustments within the Hope slots and makes healing an explicit GM-approved edit', () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.scars = 2;
    const changed = vi.fn();
    openScarsDialog(r, c, changed);
    const box = r as unknown as Element;
    const amount = box.all('input')[0];
    const apply = box.all('button').find(b => b.text === sharedText('scarsDialog.save'))!;
    expect(box.text).toContain(sharedText('scarsDialog.heal'));
    // A typed amount is clamped to 0..Hope slots; anything that is not a number reverts.
    for (const [typed, shown] of [['', '2'], ['-1', '0'], ['7', String(c.hope.total)], ['1.4', '1']]) {
      amount.value = typed;
      amount.fire('change');
      expect(amount.value).toBe(shown);
    }
    expect(changed).not.toHaveBeenCalled();
    apply.fire('click');
    expect(c.scars).toBe(1);
    expect(changed).toHaveBeenCalledOnce();
  });

  it('loads authoritative alternatives and only sends relevant confirmed bonuses', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    c.hope.on = 3;
    const take = vi.fn().mockResolvedValue(undefined);
    const load = vi.fn().mockResolvedValue({
      options: [{ move: 'risk', label: 'Risk It All' }, { move: 'spectral', label: 'Spectral Form', disabled: 'Blocked for this trigger',
        description: 'Become spectral.' }],
      // The bonuses' field labels and the Mask's confirmation come from their declarations, sent by the host.
      bonuses: [{ key: 'blessed', label: 'Blessed', kind: 'hopeSpend', moves: ['risk'], field: 'Optional Hope spend (Blessed)' },
        { key: 'mask', label: 'Mask', kind: 'mask', moves: ['risk'], bonus: 1, field: 'Spend one Mask token (+1 Hope)',
          confirm: 'I confirm I am wearing the mask', confirmMissing: 'Confirm you are wearing the mask before spending a token.' }], undying: true,
    });
    openDeathDialog(r, c, take, load);
    const box = r as unknown as Element;
    const confirm = box.all('button').find(b => b.text === sharedText('death.dialog.confirm'))!;
    expect(confirm.disabled).toBe(true);
    await Promise.resolve();
    const [spend, mask, wearing] = box.all('input');
    expect(box.text).toContain('Optional Hope spend (Blessed)');
    expect(box.text).toContain('I confirm I am wearing the mask');
    spend.value = '2';
    spend.fire('change');
    mask.checked = true;
    await confirm.fire('click');
    expect(take).not.toHaveBeenCalled();
    expect(box.text).toContain('Confirm you are wearing');
    wearing.checked = true;
    await confirm.fire('click');
    expect(take).toHaveBeenCalledWith('risk', { blessedHope: 2, mask: true, wearingMask: true });
  });

  it('shows authoritative disabled reasons and rejects unsupported action routes', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    const take = vi.fn();
    openDeathDialog(r, c, take, async () => ({ options: [{ move: 'spectral', label: 'Spectral Form', disabled: 'Already used for this trigger' }], bonuses: [], undying: false }));
    await Promise.resolve();
    const box = r as unknown as Element;
    expect(box.text).toContain('Already used for this trigger');
    await box.all('button').find(b => b.text === sharedText('death.dialog.confirm'))!.fire('click');
    expect(take).not.toHaveBeenCalled();
    const old = root();
    openDeathDialog(old, c, take, undefined, 'egg');
    expect((old as unknown as Element).text).toContain(sharedText('death.dialog.hostNoSupport'));
  });

  it('bounds recovery by budget and nonpermanent marks and sends critical amounts', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    c.permanentHp = 2;
    c.stress.on = 3;
    const roll = { deathResult: { outcome: 'hope', budget: 5, claimed: false } } as RollMessage;
    const submit = vi.fn().mockResolvedValue(undefined);
    openDeathRecovery(r, c, roll, submit);
    const box = r as unknown as Element;
    const [hp, stress] = box.all('input');
    const type = (input: Element, value: string) => { input.value = value; input.fire('change'); };
    // Each track takes at most its nonpermanent marks and what the budget leaves after the other track.
    type(hp, '5');
    expect(hp.value).toBe('4');
    type(stress, '3');
    expect(stress.value).toBe('1');
    expect(box.text).toContain(sharedText('death.recoveryDialog.allocated', { amount: 5, budget: 5 }));
    type(hp, '2');
    type(stress, '3');
    expect([hp.value, stress.value, hp.max, stress.max]).toEqual(['2', '3', '2', '3']);
    const apply = box.all('button').find(b => b.text === sharedText('death.recoveryDialog.apply'))!;
    await apply.fire('click');
    expect(submit).toHaveBeenCalledWith({ hp: 2, stress: 3 });
    const critical = root();
    roll.deathResult!.outcome = 'crit';
    openDeathRecovery(critical, c, roll, submit);
    await (critical as unknown as Element).all('button').find(b => b.text === sharedText('death.recoveryDialog.clearAll'))!.fire('click');
    expect(submit).toHaveBeenLastCalledWith({ hp: 4, stress: 3 });
  });

  it('confirms undying permanent cost without sending recovery and handles host failure', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    const submit = vi.fn().mockRejectedValue(new Error('Already resolved'));
    openDeathRecovery(r, c, { deathResult: { outcome: 'fear', undying: true, claimed: false,
      undyingTexts: { title: 'Stay', confirm: 'Confirm Stay', description: 'Permanently mark one HP ({before} to {after}).' } } } as RollMessage, submit);
    const box = r as unknown as Element;
    expect(box.text).toContain('Permanently mark one HP (0 to 1).');
    await box.all('button').find(b => b.text === 'Confirm Stay')!.fire('click');
    expect(submit).toHaveBeenCalledWith({ undying: true });
    expect(box.text).toContain('Already resolved');
  });

  it('words the alternative recovery by the texts its source declares, sent with the roll', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    c.permanentHp = 1;
    const submit = vi.fn().mockResolvedValue(undefined);
    openDeathRecovery(r, c, { deathResult: { outcome: 'fear', undying: true, claimed: false,
      undyingTexts: { title: 'Rise again', confirm: 'Rise', description: 'Mark it ({before} to {after}).' } } } as RollMessage, submit);
    const box = r as unknown as Element;
    expect(box.text).toContain('Rise again');
    expect(box.text).toContain('Mark it (1 to 2).');
    await box.all('button').find(b => b.text === 'Rise')!.fire('click');
    expect(submit).toHaveBeenCalledWith({ undying: true });
  });

  it('shows a source move\'s description from the host\'s options', async () => {
    const r = root();
    const c = emptyCharacter('Aria');
    c.hp.on = c.hp.slots = 6;
    openDeathDialog(r, c, vi.fn(), async () => ({ options: [{ move: 'egg', label: 'Break it', description: 'Hatch the egg.' }], bonuses: [], undying: false }));
    await Promise.resolve();
    await Promise.resolve();
    expect((r as unknown as Element).text).toContain('Hatch the egg.');
  });
});
