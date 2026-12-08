import { afterEach, expect, it, vi } from 'vitest';
import type { FeatureRequest } from '../api';
import { mockCharacter } from './data';
import { sharedJoin, sharedText } from './text-catalog';
import { trackCountText } from './texts';
import { openDamageDialog } from './damage-view';
import { syncAutomationState } from './automation-state';
import type { Automation } from '../automation/schema';
import FIXTURES from '../test-support/fixtures/daggerheart/damage-view.json';
import { fakeThrownDice } from '../test-support/thrown-dice';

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

afterEach(() => vi.unstubAllGlobals());

// The sources and effects below carry damage.before rules frozen in test-support/fixtures/daggerheart/damage-view.json.
const fixture = (name: keyof typeof FIXTURES): Automation => structuredClone(FIXTURES[name]) as unknown as Automation;

it.each([false, true])('marks ordinary damage reports for ally reactions, excluding negated damage (%s)', async negated => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.features = [];
  c.activeArmor = undefined;
  c.effects = negated ? [structuredClone(FIXTURES['Mist effect']) as never] : [];
  expect(syncAutomationState(c)).toBeUndefined();
  const root = new Element('root');
  const done = vi.fn();
  openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 12, type: 'physical' });
  await root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
  expect(done).toHaveBeenCalledOnce();
  expect(done.mock.calls[0][2]).toBe(!negated);
});

it('recomputes a host-backed damage result against a refreshed sheet using the original selections', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.features = [];
  c.activeArmor = undefined;
  c.resources = {};
  c.effects = [];
  c.stress.on = 2; c.stress.slots = 6;
  // A host-settled automation option (it clears Stress through the host commit).
  c.features = [{ source: 'Test', name: 'Rise', text: '', automation: fixture('Rise') }];
  expect(syncAutomationState(c)).toBeUndefined();
  const commit = vi.fn(async (
    _damage: NonNullable<FeatureRequest['incomingDamage']>,
    _rebase?: (sheet: typeof c) => NonNullable<FeatureRequest['incomingDamage']>,
  ) => {});
  const root = new Element('root');
  openDamageDialog(root as unknown as HTMLElement, c, vi.fn(), { damage: 12, type: 'physical' }, commit);
  await root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
  const latest = structuredClone(c);
  latest.gold = 19;
  latest.notes = 'Saved while damage was open';
  const rebase = commit.mock.calls[0][1]!;
  const retried = rebase(latest);
  expect(retried.sheet.gold).toBe(19);
  expect(retried.sheet.notes).toBe('Saved while damage was open');
  expect(retried.input).toMatchObject({ damage: 12, selected: commit.mock.calls[0][0].input.selected });
});

it('groups mitigation and Armor Slot counts beside independent checkboxes, and aligns recovery dropdowns', () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = [];
  c.activeArmor = undefined;
  c.armorTrack.on = 0;
  c.armorTrack.slots = 3;
  c.hope.on = 5;
  c.features = [{ source: 'Test', name: 'Protection', text: '', automation: fixture('Protection') }];
  expect(syncAutomationState(c)).toBeUndefined();
  const root = new Element('root');
  const done = vi.fn();
  openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 1, type: 'physical' });
  const rows = () => root.all(element => element.className === 'dh-roll-option-row');
  const armor = rows().find(row => row.text.includes(sharedText('damageDialog.armorHint', { free: 3, slots: 3 })))!;
  armor.all(element => element.type === 'checkbox')[0].checked = true;
  armor.all(element => element.type === 'checkbox')[0].fire('change');
  const controls = root.all(element => element.className === 'dh-roll-option-control');
  expect(controls.map(control => control.text)).toEqual([sharedText('damageDialog.armorSlotsLabel'), 'How many to spend']);
  for (const row of rows().filter(row => row.all(element => element.type === 'number').length)) {
    const labels = row.all(element => element.tag === 'label');
    expect(labels).toHaveLength(1);
    expect(labels[0].all(element => element.tag === 'input').map(input => input.type)).toEqual(['checkbox']);
    const control = row.all(element => element.className === 'dh-roll-option-control');
    expect(control[0].all(element => element.tag === 'input').map(input => input.type)).toEqual(['number']);
    expect(control[0].all(element => element.className === 'stepper')).toHaveLength(1);
  }
  const quantity = controls[1].all(element => element.type === 'number')[0];
  quantity.value = '2';
  quantity.fire('change');
  expect(rows().find(row => row.text.includes('Spend protection'))!.all(element => element.type === 'checkbox')[0].checked).toBe(true);
  expect(c.hope.on).toBe(5);
  expect(done).not.toHaveBeenCalled();
  const recovery = root.all(element => element.className.includes('dh-roll-field'))[0];
  expect(recovery.text).toContain('Recovery (automatic on Severe damage)');
  expect(recovery.all(element => element.className === 'choice')).toHaveLength(1);
  const dialog = root.all(element => element.className.includes('dh-option-rolldlg'))[0];
  const options = dialog.all(element => element.className.includes('dh-roll-options'))[0];
  expect(dialog.children.some(child => child instanceof Element && child.children.includes(recovery))).toBe(true);
  expect(options.all(element => element === recovery)).toHaveLength(0);
  expect(options.all(element => element.className === 'dh-roll-option-row').length).toBeGreaterThan(0);
});

it('keeps hidden mitigation faces out of every mitigation preview and reveals them only on Apply', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const dice = fakeThrownDice();
  try {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.activeArmor = undefined;
    c.armorTrack = { on: 0, slots: 3, total: 3 };
    c.proficiency.on = 2;
    c.features = [{ source: 'Test', name: 'Hidden Dice', text: '', automation: fixture('Hidden Dice') }];
    expect(syncAutomationState(c)).toBeUndefined();
    const root = new Element('root');
    const done = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 15, type: 'physical' });
    const armor = root.all(e => e.className === 'dh-roll-option-row').find(row => row.text.includes(sharedText('damageDialog.armorHint', { free: 3, slots: 3 })))!;
    const box = armor.all(e => e.type === 'checkbox')[0];
    box.checked = true; box.fire('change');
    expect(root.text).not.toMatch(/rolled\s+6|\[6,\s*6\]/i);
    expect(done).not.toHaveBeenCalled();
    // Showing the dialog throws no dice; Apply throws the option's dice once, together.
    expect(dice.throws).toEqual([]);
    await root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
    expect(dice.throws).toEqual([[6, 6]]);
    expect(done).toHaveBeenCalledOnce();
    expect(done.mock.calls[0][0]).toContain(sharedText('damage.mitigationFaces', { label: 'Hidden Dice', dice: [6, 6].join(sharedJoin('damage.facesJoin')) }));
  } finally { dice.restore(); }
});

it('shows a v2 damage.before option exactly like its v1 option did, and applies it the same way', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const dialog = (automation: unknown) => {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.hope.on = 3; c.stress.on = 0; c.armorTrack = { on: 0, slots: 3, total: 3 };
    c.features = [{ source: 'Test', name: 'Guard', text: '', automation: structuredClone(automation) as never }];
    expect(syncAutomationState(c)).toBeUndefined();
    const root = new Element('root');
    const done = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 14, type: 'physical' });
    const rows = () => root.all(e => e.className === 'dh-roll-option-row');
    const before = root.text;
    const ward = rows().find(row => row.text.includes('Ward'))!;
    const box = ward.all(e => e.type === 'checkbox')[0];
    box.checked = true; box.fire('change');
    const armor = rows().find(row => row.text.includes(sharedText('damageDialog.armorHint', { free: 3, slots: 3 })))!.all(e => e.type === 'checkbox')[0];
    armor.checked = true; armor.fire('change');
    return { c, root, done, before, after: root.text };
  };
  const two = dialog(fixture('Guard'));
  expect(two.before).toContain(sharedText('damageDialog.withInfo', { text: 'Ward: halve physical damage', info: trackCountText('stress', 1) }));
  expect(two.before).toContain(`Once per scene. ${sharedText('damageDialog.limits', { limits: sharedText('damageDialog.usesLeft', { left: 1, max: 1 }) })}`);
  await two.root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0].onclick!();
  // What the dialog showed and applied.
  expect({ before: two.before, after: two.after, done: two.done.mock.calls,
    tracks: [two.c.hp.on, two.c.stress.on, two.c.hope.on, two.c.armorTrack.on] }).toMatchSnapshot();
  // The spent use is in the source's saved counter.
  expect(Object.values(two.c.automationState!.sources).map(source => source.counters)).toContainEqual({ 'mitigation-ward': { used: 1, per: 'scene' } });
});

it('shows rolled mitigation as rolling on Apply, throws its dice once per stage there, and retries with the same faces', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag), createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const dice = fakeThrownDice((_sides, at) => at === 0 ? [2, 3] : [4]);
  try {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.hp = { ...c.hp, on: 0, slots: 6 };
    c.features = [{ source: 'Test', name: 'Guard', text: '', automation: fixture('Rolled Guard') }];
    expect(syncAutomationState(c)).toBeUndefined();
    const root = new Element('root');
    const done = vi.fn();
    const commit = vi.fn(async (_damage: NonNullable<FeatureRequest['incomingDamage']>) => {});
    commit.mockRejectedValueOnce(new Error('offline'));
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 10, type: 'physical' }, commit);
    // Showing the dialog throws nothing: the option's dice and the HP to mark are shown as rolling on Apply.
    expect(dice.throws).toEqual([]);
    expect(root.text).toContain(sharedText('damageDialog.rollsOnApply'));
    expect(root.text).toContain(sharedText('damageDialog.markHpPending'));
    const apply = () => root.all(e => e.tag === 'button' && e.text === sharedText('dialog.apply'))[0];
    // A second click while the dice roll is ignored.
    await Promise.all([apply().onclick!(), apply().onclick!()]);
    // One throw for the resolution's dice, then one for the applied option's rolled step.
    expect(dice.throws).toEqual([[6, 6], [4]]);
    expect(commit).toHaveBeenCalledOnce();
    expect(root.text).toContain('offline');
    expect(root.text).toContain(sharedText('damageDialog.rolled', { faces: [2, 3].join(sharedJoin('damage.facesJoin')) }));
    await apply().onclick!();
    expect(dice.throws).toHaveLength(2);
    expect(commit).toHaveBeenCalledTimes(2);
    const request = commit.mock.calls[1][0];
    expect(request.input.rolls).toEqual({ [Object.keys(request.input.rolls!)[0]]: [2, 3] });
    expect(request.report).toContain('Guard after-roll 4.');
  } finally { dice.restore(); }
});
