import { afterEach, expect, it, vi } from 'vitest';
import { emptyCharacter, type Weapon } from './data';
import { rollBonus } from './engine';
import { openRollDialog, type RollRequest } from './view';
import { sharedText } from './text-catalog';

class Element {
  className = '';
  textContent = '';
  type = '';
  value = '';
  checked = false;
  disabled = false;
  hidden = false;
  removed = false;
  classList = { toggle: () => {} };
  children: Array<Element | string> = [];
  listeners = new Map<string, () => unknown>();
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  setAttribute(): void {}
  removeAttribute(): void {}
  showModal(): void {}
  close(): void { void this.fire('close'); }
  contains(): boolean { return true; }
  addEventListener(event: string, handler: () => unknown): void { this.listeners.set(event, handler); }
  focus(): void {}
  remove(): void { this.removed = true; }
  async fire(event: string): Promise<void> { await this.listeners.get(event)?.(); }
  get text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
  all(predicate: (element: Element) => boolean): Element[] {
    return [...(predicate(this) ? [this] : []), ...this.children.flatMap(child => typeof child === 'string' ? [] : child.all(predicate))];
  }
}

afterEach(() => vi.unstubAllGlobals());

// Glancing Blow's weapon damage at half live Proficiency.
function setup(submit: (request: RollRequest) => Promise<boolean>) {
  const c = emptyCharacter('Fighter');
  c.proficiency.on = 5;
  c.stress = { on: 0, slots: 6, total: 6 };
  const weapon: Weapon = { name: 'Blade', damage: 'd8+2', damageType: 'phys', slot: 'Primary', hands: 1, tier: 1, trait: 'Agility', range: 'Melee' };
  c.activeWeapons = [weapon];
  const body = new Element('body');
  vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag), addEventListener: () => {}, removeEventListener: () => {} });
  const host = { ownerDocument: { body } } as unknown as HTMLElement;
  const sent = vi.fn();
  openRollDialog({ host, character: c, label: 'Blade damage', trait: [], bonus: rollBonus(c, ['damage'], weapon, false), onRoll: submit,
    onSent: sent, targets: ['damage'], weapon, halfProficiency: true });
  return { c, body, sent, go: body.all(e => e.tag === 'button' && e.text === sharedText('rollDialog.go'))[0] };
}

it('rolls the weapon damage at half live proficiency rounded up', async () => {
  let resolve!: (sent: boolean) => void;
  const submit = vi.fn((_request: RollRequest) => new Promise<boolean>(done => { resolve = done; }));
  const { c, sent, go } = setup(submit);
  c.proficiency.on = 7;
  const rolling = go.fire('click');
  expect(submit.mock.calls[0][0]).toMatchObject({
    expression: '4d8+2', weaponDamage: { proficiency: 4, proficiencyBonus: 0 },
  });
  expect(go.disabled).toBe(true);
  await go.fire('click');
  expect(submit).toHaveBeenCalledTimes(1);
  resolve(true);
  await rolling;
  expect(c.stress.on).toBe(0);
  expect(sent).toHaveBeenCalledOnce();
});
