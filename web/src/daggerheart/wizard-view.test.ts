import { testEntry } from '../test-support/test-catalogs';
import { afterEach, expect, it, vi } from 'vitest';
import type { CompendiumEntry } from './compendium';
import { emptyCharacter } from './data';
import { renderSheetView, SheetBus } from './view';
import { sharedText } from './text-catalog';

class Element {
  className = '';
  textContent = '';
  ariaLabel = '';
  disabled = false;
  readOnly = false;
  type = '';
  attributes: Record<string, string> = {};
  style = { cssText: '', setProperty: () => {} };
  dataset = {};
  children: Array<Element | string> = [];
  classList = {
    toggle: () => {}, add: () => {},
    contains: (name: string) => this.className.split(' ').includes(name),
  };
  listeners = new Map<string, (event: { target: Element }) => void>();
  constructor(readonly tag: string) {}
  get text(): string { return this.textContent + this.children.map(c => typeof c === 'string' ? c : c.text).join(''); }
  append(...children: Array<Element | string>): void { this.children.push(...children); }
  replaceChildren(...children: Array<Element | string>): void { this.children = children; }
  setAttribute(name: string, value: string): void { this.attributes[name] = value; if (name === 'aria-label') this.ariaLabel = value; }
  removeAttribute(name: string): void { delete this.attributes[name]; }
  addEventListener(event: string, handler: (event: { target: Element }) => void): void { this.listeners.set(event, handler); }
  querySelector(): null { return null; }
  querySelectorAll(selector: string): Element[] {
    if (selector === 'input, textarea, select, button') return this.all().slice(1).filter(e => ['input', 'textarea', 'select', 'button'].includes(e.tag));
    return [];
  }
  matches(): boolean { return this.attributes.role === 'tab' || this.className.split(' ').includes('description-toggle'); }
  closest(): null { return null; }
  focus(): void {}
  all(): Element[] { return [this, ...this.children.flatMap(c => typeof c === 'string' ? [] : c.all())]; }
}

afterEach(() => vi.unstubAllGlobals());

// "Test Shield Caster Class"'s feature "Test Hope Shield" adds Proficiency to Evasion while the character has at least 2 Hope (a passive with a track condition).
it('refreshes a Hope-conditioned Evasion bonus and its tooltip source when manual Hope crosses 2 in either direction', () => {
  const created: Element[] = [];
  vi.stubGlobal('document', {
    createElement: (tag: string) => { const element = new Element(tag); created.push(element); return element; },
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {},
  });

  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const entry = testEntry<CompendiumEntry>('classes', 'test-shield-caster-class');
  const shield = entry.features![0];
  const c = emptyCharacter('Shield');
  c.className = entry.name;
  c.mancer = { done: true };
  c.evasion = 11;
  c.proficiency.on = 3;
  c.hope.on = 2;
  c.features = [{ ...structuredClone(shield), text: shield.text ?? '', source: `Class feature - ${entry.name}` }];
  const evasionText = (value: number) => `${sharedText('sheet.vital.evasion')}${value}`;
  const onChange = vi.fn();
  const miniStrips: Element[] = [];
  const root = renderSheetView({ character: c, onRoll: () => false, onChange,
    onMiniStrip: strip => { if (strip) miniStrips.push(strip as unknown as Element); } }) as unknown as Element;
  const evasion = () => root.all().find(e => e.classList.contains('v-e'))!;
  const clickHope = (n: number) => {
    const target = root.all().find(e => e.ariaLabel === `hope ${n}`)!;
    target.listeners.get('click')!({ target });
  };
  const tooltipSources = () => created.filter(e => e.className === 'stat-tooltip').find(e => e.text.includes(sharedText('sheet.vitals.total')))!.text;
  expect(evasion().text).toBe(evasionText(14));
  expect(tooltipSources()).toContain(shield.name);
  created.length = 0;
  clickHope(2);
  expect(c.hope.on).toBe(1);
  expect(evasion().text).toBe(evasionText(11));
  expect(miniStrips.at(-1)?.text).toContain(evasionText(11));
  expect(onChange).toHaveBeenCalledTimes(2);
  expect(tooltipSources()).not.toContain(shield.name);
  created.length = 0;
  clickHope(2);
  expect(c.hope.on).toBe(2);
  expect(evasion().text).toBe(evasionText(14));
  expect(miniStrips.at(-1)?.text).toContain(evasionText(14));
  expect(onChange).toHaveBeenCalledTimes(3);
  expect(tooltipSources()).toContain(shield.name);
});

it('updates sheet controls and minimized trait rolls when read-only is toggled', async () => {
  class Input extends Element {}
  class Textarea extends Element {}
  vi.stubGlobal('HTMLInputElement', Input);
  vi.stubGlobal('HTMLTextAreaElement', Textarea);
  vi.stubGlobal('document', {
    createElement: (tag: string) => tag === 'input' ? new Input(tag) : tag === 'textarea' ? new Textarea(tag) : new Element(tag),
    createElementNS: (_namespace: string, tag: string) => new Element(tag),
    addEventListener: () => {},
  });
  vi.stubGlobal('ResizeObserver', class { observe(): void {} disconnect(): void {} });
  vi.stubGlobal('requestAnimationFrame', () => {});
  const c = emptyCharacter('Character');
  c.mancer = { done: true };
  const bus = new SheetBus();
  const onChange = vi.fn();
  const strips: Element[] = [];
  let disabled = false;
  const root = renderSheetView({ character: c, bus, readOnly: () => disabled, onRoll: () => false, onChange,
    onMiniStrip: strip => { if (strip) strips.push(strip as unknown as Element); } }) as unknown as Element;
  const miniButtons = () => strips.at(-1)!.all().filter(e => e.className === 'mini-trait');
  const name = () => root.all().find(e => e.tag === 'p' && e.className === 'name')!;
  expect(name().text).not.toContain('Disabled');
  expect(miniButtons().every(button => !button.disabled)).toBe(true);
  disabled = true;
  bus.notify();
  await Promise.resolve();
  expect(name().text).toContain('Disabled - read-only');
  expect(root.all().some(e => e.className === 'sheet-error')).toBe(false);
  expect(miniButtons().every(button => button.disabled)).toBe(true);
  const controls = root.querySelectorAll('input, textarea, select, button');
  expect(controls.filter(control => control.attributes.role === 'tab').every(control => !control.disabled)).toBe(true);
  expect(controls.filter(control => control.tag === 'button' && control.attributes.role !== 'tab').every(control => control.disabled)).toBe(true);
  root.listeners.get('click')!({ target: root });
  root.listeners.get('input')!({ target: root });
  root.listeners.get('change')!({ target: root });
  expect(onChange).toHaveBeenCalledTimes(1);
  disabled = false;
  bus.notify();
  await Promise.resolve();
  expect(name().text).not.toContain('Disabled');
  expect(miniButtons().every(button => !button.disabled)).toBe(true);
  expect(onChange).toHaveBeenCalledTimes(2);
  root.listeners.get('click')!({ target: root });
  expect(onChange).toHaveBeenCalledTimes(3);
});
