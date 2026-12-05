import { afterEach, expect, it, vi } from 'vitest';
import { emptyCharacter } from './data';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus, type RollRequest } from './view';

class Element {
  className = '';
  textContent = '';
  type = '';
  value = '';
  hidden = false;
  disabled = false;
  checked = false;
  style = {};
  classList = { toggle: vi.fn() };
  children: Array<Element | string> = [];
  listeners = new Map<string, () => unknown>();
  constructor(readonly tag: string) {}
  get ownerDocument() { return document; }
  append(...nodes: Array<Element | string>) { this.children.push(...nodes); }
  replaceChildren(...nodes: Array<Element | string>) { this.children = nodes; }
  addEventListener(type: string, listener: () => unknown) { this.listeners.set(type, listener); }
  setAttribute() {}
  removeAttribute() {}
  showModal() {}
  close() { void this.listeners.get('close')?.(); }
  contains() { return true; }
  querySelector() { return null; }
  querySelectorAll() { return []; }
  focus() {}
  remove() {}
  get text(): string { return this.textContent + this.children.map(node => typeof node === 'string' ? node : node.text).join(''); }
  all(predicate: (node: Element) => boolean): Element[] {
    return [...(predicate(this) ? [this] : []), ...this.children.flatMap(node => typeof node === 'string' ? [] : node.all(predicate))];
  }
}
afterEach(() => vi.unstubAllGlobals());

it('keeps hidden-sheet damage/spell handlers live without building full DOM, and coalesces notifications', async () => {
  const body = new Element('body');
  const created = vi.fn((tag: string) => new Element(tag));
  vi.stubGlobal('document', { body, createElement: created, addEventListener: vi.fn(), removeEventListener: vi.fn() });
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const c = emptyCharacter('Hero');
  c.activeWeapons = [{ name: 'Sword', slot: 'Primary', damageType: 'phys', damage: 'd8', hands: 1, tier: 1, trait: 'Agility', range: 'Melee' }];
  const bus = new SheetBus();
  const changed = vi.fn();
  const onRoll = vi.fn((_request: RollRequest) => true);
  const view = renderSheetView({ character: c, bus, visible: () => false, onChange: changed, onRoll }) as unknown as Element;
  expect(view.children).toEqual([]);
  expect(created).toHaveBeenCalledTimes(1);
  changed.mockClear();
  bus.notify();
  bus.notify(false);
  bus.notify();
  await Promise.resolve();
  expect(changed).toHaveBeenCalledTimes(1);
  expect(bus.damage?.('Sword')).toBe(true);
  expect(body.text).toContain(sharedText('sheet.roll.weaponDamage', { weapon: 'Sword' }));
  const go = body.all(node => node.tag === 'button' && node.text === sharedText('rollDialog.go'))[0];
  await go.listeners.get('click')?.();
  expect(onRoll).toHaveBeenCalledTimes(1);
  expect(view.children).toEqual([]);
  expect(bus.spellDamage?.('Spell', { dice: '2d6', fixed: true }, false, vi.fn())).toBe(true);
  expect(body.text).toContain(sharedText('damage.rollLabel', { label: 'Spell' }));
});

it.each([
  ['Successful Test Push', sharedText('damage.rollLabel', { label: 'Successful Test Push' })],
  ['Successful Test Blast: damage', 'Successful Test Blast: damage'],
  ['Test Puppet: puppet damage', 'Test Puppet: puppet damage'],
  ['Test Blades: roll d8+2 magic damage', 'Test Blades: roll d8+2 magic damage'],
  ['Test Siphon: roll d12+4 damage (once per long rest)', 'Test Siphon: roll d12+4 damage (once per long rest)'],
])('sends one damage label for %s in the title and breakdown', async (label, expected) => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag), addEventListener: vi.fn(), removeEventListener: vi.fn() });
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const c = emptyCharacter('Hero');
  const bus = new SheetBus();
  const onRoll = vi.fn((_request: RollRequest) => true);
  const after = vi.fn();
  renderSheetView({ character: c, bus, visible: () => false, onRoll });
  expect(bus.spellDamage?.(label, { dice: 'd10+2', type: 'magic' }, false, after)).toBe(true);
  expect(body.text).toContain(expected);
  expect(body.text).not.toContain(`${label} damage damage`);
  await body.all(node => node.tag === 'button' && node.text === sharedText('rollDialog.go'))[0].listeners.get('click')?.();
  expect(onRoll.mock.calls[0][0]).toMatchObject({
    label: expected,
    contributions: expect.arrayContaining([
      expect.objectContaining({ label: sharedText('damage.breakdown.proficiency', { label: expected, proficiency: 1 }), expression: '1d10' }),
      expect.objectContaining({ label: sharedText('damage.breakdown.bonus', { label: expected }), expression: '+2' }),
    ]),
  });
  expect(after).toHaveBeenCalledOnce();
});

it.each([6, 12])('includes the linked bonus source in a %i damage bonus', async bonus => {
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag), addEventListener: vi.fn(), removeEventListener: vi.fn() });
  vi.stubGlobal('ResizeObserver', class { observe() {} disconnect() {} });
  vi.stubGlobal('requestAnimationFrame', vi.fn());
  const c = emptyCharacter('Hero');
  c.activeWeapons = [{ name: 'Sword', slot: 'Primary', damageType: 'phys', damage: 'd8', hands: 1, tier: 1, trait: 'Strength', range: 'Melee' }];
  const source = { name: 'Test Linked Bonus', text: 'Test linked bonus rules', source: 'Test Copier - Test Domain - Level 6 Ability' };
  const bus = new SheetBus();
  const onRoll = vi.fn((_request: RollRequest) => true);
  renderSheetView({ character: c, bus, visible: () => false, onRoll });
  expect(bus.damage?.('Sword', false, undefined, 0, bonus, undefined, undefined, undefined, source)).toBe(true);
  await body.all(node => node.tag === 'button' && node.text === sharedText('rollDialog.go'))[0].listeners.get('click')?.();
  expect(onRoll.mock.calls[0][0]).toMatchObject({
    contributions: expect.arrayContaining([{ label: sharedText('sheet.roll.rageUp'), expression: String(bonus), rollSource: source }]),
  });
});
