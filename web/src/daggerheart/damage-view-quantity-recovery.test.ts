// The incoming-damage dialog reads a damage.before rule's quantity, recovery choice and host-settled fields (companion to
// damage-view.test.ts). The automation is frozen in test-support/fixtures/daggerheart/damage-view-quantity-recovery.json.
import { afterEach, expect, it, vi } from 'vitest';
import type { FeatureRequest } from '../api';
import { mockCharacter } from './data';
import { sharedText } from './text-catalog';
import { openDamageDialog } from './damage-view';
import { fakeThrownDice, type ThrownDice } from '../test-support/thrown-dice';
import { syncAutomationState } from './automation-state';
import FIXTURES from '../test-support/fixtures/daggerheart/damage-view-quantity-recovery.json';

class Element {
  className = '';
  textContent = '';
  type = '';
  value = '';
  get valueAsNumber(): number { return this.value.trim() === '' ? NaN : Number(this.value); }
  checked = false;
  disabled = false;
  onclick?: () => Promise<void>;
  classList = { toggle: () => {} };
  children: Array<Element | string> = [];
  listeners = new Map<string, () => void>();
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  setAttribute(): void {}
  removeAttribute(): void {}
  addEventListener(event: string, handler: () => void): void { this.listeners.set(event, handler); }
  focus(): void {}
  remove(): void {}
  /** The element stands in for the dialog's document body too. */
  get ownerDocument(): unknown { return { body: this }; }
  showModal(): void {}
  close(): void { this.fire('close'); }
  contains(): boolean { return true; }
  fire(event: string): void { this.listeners.get(event)?.(); }
  get text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
  all(predicate: (element: Element) => boolean): Element[] {
    return [...(predicate(this) ? [this] : []), ...this.children.flatMap(child => typeof child === 'string' ? [] : child.all(predicate))];
  }
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

let dice: ThrownDice | undefined;
afterEach(() => { dice?.restore(); dice = undefined; });

/** Thrown dice show their middle faces (a d6 shows 4), as a stub `Math.random` of 0.5 rolled before the dice were thrown. */
const stub = () => { dice = fakeThrownDice(sides => sides.map(side => 1 + Math.floor(side / 2))); vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
  addEventListener: () => {}, removeEventListener: () => {} }); };

it('shows and applies a v2 quantity and recovery option', async () => {
  stub();
  const dialog = (automation: unknown) => {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.armorTrack = { on: 0, slots: 3, total: 3 }; c.hope.on = 2; c.hope.slots = 6; c.stress.on = 3; c.stress.slots = 6;
    c.features = [{ source: 'Test', name: 'Protection', text: '', automation: structuredClone(automation) as never }];
    expect(syncAutomationState(c)).toBeUndefined();
    c.resources = { tokens: 5 };
    const root = new Element('root');
    const done = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 9, type: 'physical' });
    const before = root.text;
    const quantity = root.all(e => e.className === 'dh-roll-option-control').flatMap(control => control.all(e => e.type === 'number'))[0];
    quantity.value = '3';
    quantity.fire('change');
    // The recovery choice is a segmented picker of its options.
    const select = root.all(e => e.className.includes('dh-roll-field'))[0];
    select.all(e => e.tag === 'button' && e.text === 'Clear 1 Stress')[0].fire('click');
    return { c, root, done, before, after: root.text, select };
  };
  const two = dialog(FIXTURES['quantity and recovery']);
  expect(two.before).toContain('Recovery (automatic on Severe damage)');
  expect(two.before).toContain(sharedText('damageDialog.withInfo', { text: 'Reduce by 1 per token', info: `${sharedText('cost.part', { amount: 1, resource: 'Tokens' })} each` }));
  expect(two.select.all(e => e.tag === 'button').map(e => e.text)).toEqual(['Gain 1 Hope', 'Clear 1 Stress']);
  await two.root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
  expect(two.done.mock.calls[0][0]).toContain('Recover: cleared 1 Stress.');
  expect({ before: two.before, after: two.after, done: two.done.mock.calls, resources: two.c.resources,
    tracks: [two.c.hp.on, two.c.stress.on, two.c.hope.on, two.c.armorTrack.on] }).toMatchSnapshot();
});

it('commits a v2 option that gives Fear, clears Stress or hides its roll through the host', async () => {
  stub();
  const run = async (automation: unknown) => {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.armorTrack = { on: 0, slots: 3, total: 3 }; c.stress.on = 2; c.stress.slots = 6; c.proficiency.on = 2;
    c.features = [{ source: 'Test', name: 'Protection', text: '', automation: structuredClone(automation) as never }];
    expect(syncAutomationState(c)).toBeUndefined();
    const root = new Element('root');
    const done = vi.fn();
    const commit = vi.fn(async (_damage: NonNullable<FeatureRequest['incomingDamage']>) => {});
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 9, type: 'physical' }, commit);
    const armor = root.all(e => e.className === 'dh-roll-option-row')[0].all(e => e.type === 'checkbox')[0];
    armor.checked = true; armor.fire('change');
    await root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
    return { done, commit, text: root.text };
  };
  const two = await run(FIXTURES['Fear, Stress and hidden roll']);
  expect(two.commit).toHaveBeenCalledOnce();
  expect(two.done).not.toHaveBeenCalled();
  const request = two.commit.mock.calls[0][0];
  // The committed result and report, naming each applied option by its key and ID (its rule's ID).
  expect({ text: two.text, result: { ...request.result, applied: [] },
    applied: request.result.applied.map(({ key, id }) => [key, id.replace('mitigation-', '')]),
    report: request.report, stress: request.sheet.stress.on }).toMatchSnapshot();
});

it('posts the counted dice of a v2 option that reports its roll', async () => {
  stub();
  const run = async (automation: unknown) => {
    dice?.restore();
    dice = fakeThrownDice();
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.features = [{ source: 'Test', name: 'Charm', text: '', automation: structuredClone(automation) as never }];
    expect(syncAutomationState(c)).toBeUndefined();
    c.resources = { ward: 1 };
    const root = new Element('root');
    const done = vi.fn();
    const posted = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 12, type: 'physical' }, undefined, posted);
    await root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
    return { c, done, posted };
  };
  const two = await run(FIXTURES['reported roll']);
  expect(two.posted.mock.calls).toEqual([['Ward', 8]]);
  expect(two.done.mock.calls[0][0]).toContain('Ward: every Ward die spent.');
  expect({ done: two.done.mock.calls, resources: two.c.resources }).toMatchSnapshot();
});
