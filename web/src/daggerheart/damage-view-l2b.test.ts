// Task L2b: the incoming-damage dialog reads a v2 rule's quantity, recovery choice and host-settled fields exactly as it reads the
// matching v1 option (companion to damage-view.test.ts).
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

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

const stub = () => { vi.spyOn(Math, 'random').mockReturnValue(0.5); vi.stubGlobal('document', { createElement: (tag: string) => new Element(tag),
  addEventListener: () => {}, removeEventListener: () => {} }); };
const v2Of = (v1: unknown) => convertV1Automation(structuredClone(v1), 'classes', '/automation');

it('shows and applies a v2 quantity and recovery option exactly like its v1 option', async () => {
  stub();
  const v1 = { resources: [{ id: 'tokens', label: 'Tokens', initial: 0 }], mitigation: [
    { id: 'armor', label: 'Flexible armor', defaultOn: true, armorSlots: 'any' },
    { id: 'tokens', label: 'Spend protection', defaultOn: true, quantity: true, cost: { tokens: 1 }, reduce: 1, texts: { option: 'Reduce by 1 per token' } },
    { id: 'recovery', label: 'Recover', passive: true, recoveryChoice: true, report: 'it works.' },
  ] } as const;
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
    const select = root.all(e => e.tag === 'select')[0];
    select.value = 'stress';
    select.fire('change');
    return { c, root, done, before, after: root.text, select };
  };
  const one = dialog(v1), two = dialog(v2Of(v1));
  expect(two.before).toBe(one.before);
  expect(one.before).toContain('Not Done Yet (automatic on Severe damage)');
  expect(one.before).toContain('Reduce by 1 per token (1 Tokens each)');
  expect(two.after).toBe(one.after);
  expect(two.select.all(e => e.tag === 'option').map(e => e.text)).toEqual(['Gain 1 Hope', 'Clear 1 Stress']);
  await one.root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  await two.root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
  expect(two.done.mock.calls).toEqual(one.done.mock.calls);
  expect(one.done.mock.calls[0][0]).toContain('Not Done Yet: cleared 1 Stress.');
  expect(two.c.resources).toEqual(one.c.resources);
  expect([two.c.hp.on, two.c.stress.on, two.c.hope.on, two.c.armorTrack.on]).toEqual([one.c.hp.on, one.c.stress.on, one.c.hope.on, one.c.armorTrack.on]);
});

it('commits a v2 option that gives Fear, clears Stress or hides its roll through the host like its v1 option', async () => {
  stub();
  const v1 = { mitigation: [
    { id: 'octarine', label: 'Octarine', defaultOn: true, when: { armor: true }, armorSlots: 'any', giveFear: 1 },
    { id: 'rise', label: 'Rise Up', passive: true, when: { markingHp: true }, clearStress: 1 },
    { id: 'hidden', label: 'Unyielding', hiddenRoll: true, defaultOn: true, when: { armor: true },
      roll: { count: '@proficiency', sides: 6, success: 6 }, saveArmor: 1 },
  ] } as const;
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
    await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
    return { done, commit, text: root.text };
  };
  const one = await run(v1), two = await run(v2Of(v1));
  expect(one.commit).toHaveBeenCalledOnce();
  expect(two.commit).toHaveBeenCalledOnce();
  expect(one.done).not.toHaveBeenCalled();
  expect(two.done).not.toHaveBeenCalled();
  expect(two.text).toBe(one.text);
  const request = (r: typeof one) => r.commit.mock.calls[0][0];
  // The same committed result and report, naming each applied option by its key and ID (a v2 ID is its rule's).
  expect({ ...request(two).result, applied: [] }).toEqual({ ...request(one).result, applied: [] });
  expect(request(two).result.applied.map(({ key, id }) => [key, id.replace('mitigation-', '')]))
    .toEqual(request(one).result.applied.map(({ key, id }) => [key, id]));
  expect(request(two).report).toBe(request(one).report);
  expect(request(two).sheet.stress.on).toBe(request(one).sheet.stress.on);
});

it('posts the counted dice of a v2 option that reports its roll like its v1 option', async () => {
  stub();
  const v1 = { resources: [{ id: 'ward', label: 'Ward power', initial: 1 }], mitigation: [
    { id: 'ward', label: 'Ward', defaultOn: true, roll: { sides: 8 }, destroyResourceOnMax: 'ward', reportRoll: true },
  ] } as const;
  const run = async (automation: unknown) => {
    vi.spyOn(Math, 'random').mockReturnValue(0.999);
    const c = mockCharacter();
    c.heritage = []; c.loadout = []; c.inventory = []; c.activeWeapons = []; c.effects = []; c.usage = {}; c.activeArmor = undefined;
    c.features = [{ source: 'Test', name: 'Charm', text: '', automation: structuredClone(automation) as never }];
    expect(syncAutomationState(c)).toBeUndefined();
    c.resources = { ward: 1 };
    const root = new Element('root');
    const done = vi.fn();
    const posted = vi.fn();
    openDamageDialog(root as unknown as HTMLElement, c, done, { damage: 12, type: 'physical' }, undefined, posted);
    await root.all(e => e.tag === 'button' && e.text === 'Apply')[0].onclick!();
    return { c, done, posted };
  };
  const one = await run(v1), two = await run(v2Of(v1));
  expect(one.posted).toHaveBeenCalledWith('Ward', 8);
  expect(two.posted.mock.calls).toEqual(one.posted.mock.calls);
  expect(two.done.mock.calls).toEqual(one.done.mock.calls);
  expect(one.done.mock.calls[0][0]).toContain('the trinket is destroyed');
  expect(two.c.resources).toEqual(one.c.resources);
});
