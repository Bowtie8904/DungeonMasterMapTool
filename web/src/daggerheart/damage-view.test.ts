import { afterEach, expect, it, vi } from 'vitest';
import type { FeatureRequest } from '../api';
import { mockCharacter } from './data';
import { openDamageDialog } from './damage-view';
import { syncAutomationState } from './automation-state';
import { convertV1Automation } from '../automation-v2/convert-v1';

class Element {
  className = '';
  textContent = '';
  type = '';
  value = '';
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
  addEventListener(event: string, handler: () => void): void { this.listeners.set(event, handler); }
  focus(): void {}
  remove(): void {}
  fire(event: string): void { this.listeners.get(event)?.(); }
  get text(): string { return this.textContent + this.children.map(child => typeof child === 'string' ? child : child.text).join(''); }
  all(predicate: (element: Element) => boolean): Element[] {
    return [...(predicate(this) ? [this] : []), ...this.children.flatMap(child => typeof child === 'string' ? [] : child.all(predicate))];
  }
}

afterEach(() => vi.unstubAllGlobals());

it.each([false, true])('marks ordinary damage reports for ally reactions, excluding negated damage (%s)', async negated => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.features = [];
  c.activeArmor = undefined;
  c.effects = negated ? [{ id: 'mist', name: 'Mist', kind: 'buff', mitigation: [
    { id: 'immune', label: 'Physical immunity', passive: true, negate: true },
  ] }] : [];
  const root = new Element('root');
  const done = vi.fn();
  openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 12, type: 'physical' });
  await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  expect(done).toHaveBeenCalledOnce();
  expect(done.mock.calls[0][2]).toBe(!negated);
});

it.each(['commit', 'missing', 'rejected'] as const)('commits Zone of Protection through the host without other special mitigation (%s)', async mode => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.features = [];
  c.activeArmor = undefined;
  c.resources = {};
  c.effects = [{ id: 'zone', name: 'Zone of Protection', kind: 'buff', until: 'manual', mitigation: [
    { id: 'protection', label: 'Zone of Protection', defaultOn: true, reduce: 2, protectionZone: true },
  ] }];
  const before = structuredClone(c);
  const root = new Element('root');
  const done = vi.fn();
  const commit = vi.fn(async (_damage: NonNullable<FeatureRequest['incomingDamage']>) => {
    if (mode === 'rejected') throw new Error('Zone changed. Reopen incoming damage.');
  });
  openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 12, type: 'physical' },
    mode === 'missing' ? undefined : commit);
  const zone = root.all(e => e.className === 'dh-roll-option-row').find(row => row.text.includes('Zone of Protection'))!;
  expect(zone.all(e => e.type === 'checkbox')[0].checked).toBe(true);
  await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  expect(done).not.toHaveBeenCalled();
  expect(c).toEqual(before);
  if (mode === 'missing') {
    expect(commit).not.toHaveBeenCalled();
    expect(root.text).toContain('Update the host to resolve Zone of Protection damage.');
  } else {
    expect(commit).toHaveBeenCalledOnce();
    expect(commit.mock.calls[0][0]).toMatchObject({
      input: { selected: ['effect:zone/protection'] },
      result: { applied: [{ key: 'effect:zone', id: 'protection' }] },
    });
    if (mode === 'rejected') expect(root.text).toContain('Zone changed. Reopen incoming damage.');
  }
});

it('recomputes a host-backed damage result against a refreshed sheet using the original selections', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.features = [];
  c.activeArmor = undefined;
  c.resources = {};
  c.effects = [{ id: 'zone', name: 'Zone of Protection', kind: 'buff', until: 'manual', mitigation: [
    { id: 'protection', label: 'Zone of Protection', defaultOn: true, reduce: 2, protectionZone: true },
  ] }];
  const commit = vi.fn(async (
    _damage: NonNullable<FeatureRequest['incomingDamage']>,
    _rebase?: (sheet: typeof c) => NonNullable<FeatureRequest['incomingDamage']>,
  ) => {});
  const root = new Element('root');
  openDamageDialog(root as unknown as HTMLElement, c, vi.fn(), { damage: 12, type: 'physical' }, commit);
  await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  const latest = structuredClone(c);
  latest.gold = 19;
  latest.notes = 'Saved while damage was open';
  const rebase = commit.mock.calls[0][1]!;
  const retried = rebase(latest);
  expect(retried.sheet.gold).toBe(19);
  expect(retried.sheet.notes).toBe('Saved while damage was open');
  expect(retried.input).toMatchObject({ damage: 12, selected: ['effect:zone/protection'] });
});

it('groups mitigation and Armor Slot counts beside independent checkboxes, and aligns recovery dropdowns', () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const c = mockCharacter();
  c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = [];
  c.activeArmor = undefined;
  c.armorTrack.on = 0;
  c.armorTrack.slots = 3;
  c.hope.on = 5;
  c.features = [{ source: 'Test', name: 'Protection', text: '', automation: { mitigation: [
    { id: 'armor', label: 'Flexible armor', defaultOn: true, armorSlots: 'any' },
    { id: 'tokens', label: 'Spend protection', defaultOn: true, quantity: true, cost: { hope: 1 }, reduce: 1 },
    { id: 'recovery', label: 'Recover', passive: true, recoveryChoice: true },
  ] } }];
  const root = new Element('root');
  const done = vi.fn();
  openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 1, type: 'physical' });
  const rows = () => root.all(element => element.className === 'dh-roll-option-row');
  const armor = rows().find(row => row.text.includes('Mark Armor'))!;
  armor.all(element => element.type === 'checkbox')[0].checked = true;
  armor.all(element => element.type === 'checkbox')[0].fire('change');
  const controls = root.all(element => element.className === 'dh-roll-option-control');
  expect(controls.map(control => control.text)).toEqual(['Armor Slots', 'How many to spend']);
  for (const row of rows().filter(row => row.all(element => element.type === 'number').length)) {
    const labels = row.all(element => element.tag === 'label');
    expect(labels).toHaveLength(2);
    expect(labels[0].all(element => element.tag === 'input').map(input => input.type)).toEqual(['checkbox']);
    expect(labels[1].all(element => element.tag === 'input').map(input => input.type)).toEqual(['number']);
  }
  const quantity = controls[1].all(element => element.type === 'number')[0];
  quantity.value = '2';
  quantity.fire('change');
  expect(rows().find(row => row.text.includes('Spend protection'))!.all(element => element.type === 'checkbox')[0].checked).toBe(true);
  expect(c.hope.on).toBe(5);
  expect(done).not.toHaveBeenCalled();
  const recovery = root.all(element => element.className === 'dh-roll-field')[0];
  expect(recovery.text).toContain('Not Done Yet');
  expect(recovery.all(element => element.tag === 'select')).toHaveLength(1);
  const dialog = root.all(element => element.className.includes('dh-option-rolldlg'))[0];
  const options = dialog.all(element => element.className.includes('dh-roll-options'))[0];
  expect(dialog.children.some(child => child instanceof Element && child.children.includes(recovery))).toBe(true);
  expect(options.all(element => element === recovery)).toHaveLength(0);
  expect(options.all(element => element.className === 'dh-roll-option-row').length).toBeGreaterThan(0);
});

it('keeps Unyielding Armor faces out of every mitigation preview and reveals them only on Apply', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  vi.spyOn(Math, 'random').mockReturnValue(0.999);
  try {
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.activeArmor = undefined;
    c.armorTrack = { on: 0, slots: 3, total: 3 };
    c.proficiency.on = 2;
    c.features = [{ source: 'Test', name: 'Unyielding Armor', text: '', automation: { mitigation: [
      { id: 'hidden', label: 'Unyielding Armor', hiddenRoll: true, defaultOn: true, when: { armor: true },
        roll: { count: '@proficiency', sides: 6, success: 6 }, saveArmor: 1 },
    ] } }];
    const root = new Element('root');
    const done = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 15, type: 'physical' });
    const armor = root.all(e => e.className === 'dh-roll-option-row').find(row => row.text.includes('Reduces severity'))!;
    const box = armor.all(e => e.type === 'checkbox')[0];
    box.checked = true; box.fire('change');
    expect(root.text).not.toMatch(/rolled\s+6|\[6,\s*6\]/i);
    expect(done).not.toHaveBeenCalled();
    await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
    expect(done).toHaveBeenCalledOnce();
    expect(done.mock.calls[0][0]).toContain('Unyielding Armor [6, 6]');
  } finally { vi.restoreAllMocks(); }
});

it('shows a v2 damage.before option exactly like its v1 option, and applies it the same way (task L1)', async () => {
  vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
    addEventListener: () => {}, removeEventListener: () => {} });
  const v1 = { mitigation: [
    { id: 'ward', label: 'Ward', texts: { option: '{label}: halve physical damage' }, description: 'Once per scene.',
      halve: true, when: { type: 'physical' }, uses: { max: 1, per: 'scene' }, cost: { stress: 1 } },
    { id: 'plate', label: 'Plate', passive: true, armorCost: { hope: 1 }, armorSeverity: 1 },
  ] } as const;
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
    const armor = rows().find(row => row.text.includes('Reduces severity'))!.all(e => e.type === 'checkbox')[0];
    armor.checked = true; armor.fire('change');
    return { c, root, done, before, after: root.text };
  };
  const one = dialog(v1), two = dialog(convertV1Automation(structuredClone(v1), 'classes', '/automation'));
  expect(two.before).toBe(one.before);
  expect(one.before).toContain('Ward: halve physical damage (1 Stress)');
  expect(one.before).toContain('Once per scene. (1/1 left)');
  expect(two.after).toBe(one.after);
  await one.root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  await two.root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  expect(two.done.mock.calls).toEqual(one.done.mock.calls);
  expect([two.c.hp.on, two.c.stress.on, two.c.hope.on, two.c.armorTrack.on]).toEqual([one.c.hp.on, one.c.stress.on, one.c.hope.on, one.c.armorTrack.on]);
  // The spent use: v1 in the sheet's usage, v2 in the source's saved counter.
  expect(one.c.usage['feat:Guard:mitigation:ward']).toEqual({ used: 1, per: 'scene' });
  expect(Object.values(two.c.automationState!.sources).map(source => source.counters)).toContainEqual({ 'mitigation-ward': { used: 1, per: 'scene' } });
});
