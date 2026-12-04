// Every test catalog entry (the test-step-zoo entries hold every step type) loads into the editor, is drawn on every screen with every
// step open, in the normal and the expert view, and saves back unchanged: deep-equal, with the same key order.
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { automationTab } from './automation-tab';
import { basicsTab } from './basics-tab';
import { STEPS } from './descriptors';
import { EntryModel, automationSources, getAt } from './model';
import { testCatalogFiles } from '../test-support/test-catalogs';

/** Every step pointer of an automation (to draw every step open). */
function stepPointers(value: unknown, at: string, found: Set<string>): Set<string> {
  if (Array.isArray(value)) value.forEach((item, i) => stepPointers(item, `${at}/${i}`, found));
  else if (value && typeof value === 'object') {
    const object = value as Record<string, unknown>;
    if (typeof object.type === 'string' && /\/(steps|then|else)\/\d+$/.test(at)) found.add(at);
    // Behaviours start collapsed; open them all too.
    if (/\/rules\/\d+$/.test(at)) found.add(at);
    for (const [key, child] of Object.entries(object)) stepPointers(child, `${at}/${key.replace(/~/g, '~0').replace(/\//g, '~1')}`, found);
  }
  return found;
}

describe('entry editor round trip', () => {
  beforeAll(() => { installFakeDom(); });
  afterAll(() => { vi.unstubAllGlobals(); });

  it('loads, draws and saves every test catalog entry unchanged', () => {
    const files = testCatalogFiles();
    const changed: string[] = [];
    let cards = 0;
    let openSteps = 0;
    for (const file of files) {
      const before = JSON.stringify(file.entry);
      const model = new EntryModel(file.category, String(file.entry.id), 'revision', structuredClone(file.entry));
      const writes: unknown[] = [];
      model.onChange(change => writes.push(change));
      for (const expert of [false, true]) {
        basicsTab({ model, live: [] });
        for (const source of automationSources(model.entry)) {
          const expanded = stepPointers(getAt(model.entry, source.pointer), source.pointer, new Set());
          const tab = automationTab({ model, expert, setExpert: () => {}, expanded, source: source.pointer, setSource: () => {}, live: [], refresh: () => {} }) as unknown as FakeElement;
          cards += tab.querySelectorAll('article.ee-rule').length;
          openSteps += tab.querySelectorAll('li.ee-step.open').length;
        }
      }
      const saved = model.toSave();
      if (writes.length || model.dirty() || JSON.stringify(saved) !== before) changed.push(`${file.category}/${file.stem}`);
      expect(saved).toEqual(file.entry);
    }
    expect(changed).toEqual([]);
    // Every behaviour and every step was really drawn, with its settings open.
    expect(cards).toBeGreaterThan(Object.keys(STEPS).length);
    expect(openSteps).toBeGreaterThan(cards);
  }, 300_000);
});
