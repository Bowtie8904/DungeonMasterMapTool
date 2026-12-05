// The form dialog of a `transform` step over the test class's form family ("Test Shapechange Class", group `test-shape`).
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog } from '../test-support/test-catalogs';
import { chooseForm } from './druid-view';
import { emptyCharacter, tierOf } from './data';
import { catalogFormSteps } from './druid';
import { sharedPlural, sharedText } from './text-catalog';

class Element {
  ariaLabel = '';
  value = '';
  textContent = '';
  checked = false;
  children: Array<Element | string> = [];
  listeners = new Map<string, () => void>();
  constructor(readonly tag: string) {}
  append(...children: Array<Element | string>): void {
    this.children.push(...children);
    if (this.tag === 'select' && !this.value) this.value = (this.children[0] as Element)?.value ?? '';
  }
  replaceChildren(...children: Array<Element | string>): void { this.children = []; this.append(...children); }
  addEventListener(event: string, handler: () => void): void { this.listeners.set(event, handler); }
  showModal(): void {}
  close(): void { this.listeners.get('close')?.(); }
  remove(): void {}
  find(label: string): Element | undefined {
    if (this.ariaLabel === label) return this;
    return this.children.flatMap(child => typeof child === 'string' ? [] : child.find(label) ?? []).at(0);
  }
  text(): string { return this.textContent + this.children.map(x => typeof x === 'string' ? x : x.text()).join(''); }
}

afterEach(() => vi.unstubAllGlobals());

const LABEL = 'Test Shape';
const forms = catalogFormSteps(testCatalog('classes'), 'test-shape');
const byName = (name: string) => forms.find(form => form.name === name)!;
const ordinary = (maxTier: number) => forms.filter(form => form.tier <= maxTier && !form.evolved && !form.hybrid).map(form => form.name);

describe('transformation form picker', () => {
  const setup = (level: number, evolution = false) => {
    const c = emptyCharacter('Shapechanger');
    c.level = level;
    const body = new Element('body');
    vi.stubGlobal('document', { body, createElement: (tag: string) => new Element(tag) });
    const submit = vi.fn();
    chooseForm({ forms, tier: tierOf(level), evolution, label: LABEL }, submit);
    return { c, submit, dialog: body.children[0] as Element };
  };
  const categorySelect = (dialog: Element) => dialog.find(sharedText('formDialog.categoryAria', { label: LABEL }))!;

  it('only offers forms of the character tier and cancellation does not spend anything', () => {
    const { c, submit, dialog } = setup(1);
    const select = categorySelect(dialog);
    expect(select.children.map(option => (option as Element).value)).toEqual(forms.filter(form => form.tier <= 1).map(form => form.name));
    const before = JSON.stringify(c);
    dialog.listeners.get('close')?.();
    expect(submit).not.toHaveBeenCalled();
    expect(JSON.stringify(c)).toBe(before);
  });

  it('collects an explicit Evolution trait and the evolved form\'s base', () => {
    const { submit, dialog } = setup(8, true);
    const category = categorySelect(dialog);
    category.value = 'Test Greater Evolved Form'; category.listeners.get('change')!();
    const base = dialog.find(sharedText('formDialog.baseCategory'))!;
    expect(base.children.map(option => (option as Element).value)).toEqual(ordinary(byName('Test Greater Evolved Form').evolved!.maxTier));
    base.value = 'Test Winged Form';
    dialog.find(sharedText('formDialog.traitAria'))!.value = 'Knowledge';
    const go = dialog.children.find(x => x instanceof Element && x.tag === 'div' && x.text().includes(sharedText('formDialog.transform'))) as Element;
    (go.children[1] as Element).listeners.get('click')!();
    expect(submit).toHaveBeenCalledWith({ form: 'Test Greater Evolved Form', base: 'Test Winged Form', trait: 'Knowledge' });
  });

  it('offers a hybrid only ordinary forms up to its maxTier as parts', () => {
    const { dialog } = setup(8);
    const category = categorySelect(dialog);
    category.value = 'Test Greater Hybrid Form'; category.listeners.get('change')!();
    const hybrid = byName('Test Greater Hybrid Form').hybrid!;
    const details = dialog.children[2] as Element;
    expect(details.text()).toContain(sharedPlural('formDialog.chooseCategories', hybrid.count, { count: hybrid.count, stress: hybrid.stress }));
    for (const name of ordinary(hybrid.maxTier)) expect(details.text()).toContain(name);
    expect(details.text()).not.toContain('Test Evolved Form');
    expect(details.text()).not.toContain('Test Hybrid Form');
  });
});
