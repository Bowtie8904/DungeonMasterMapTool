// A downtime table's rows in the entry editor: a text each, and an Item switch that makes the row a compendium item (`{item}`).
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, type FakeElement } from '../test-support/fake-dom';
import { STEPS } from './descriptors';
import { fieldControl, type FieldContext } from './field-controls';
import { EntryModel } from './model';
import { summaryNames } from './summary';

const POINTER = '/automation/rules/0/steps/0/table/outcomes';

describe('the rows of a downtime table', () => {
  beforeEach(() => { installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  it('edits text rows and item rows, switching a row between them', async () => {
    const model = new EntryModel('items', 'kit', 'rev', { id: 'kit', name: 'Kit', automation: { rules: [{ id: 'forage', label: 'Forage',
      trigger: { type: 'action', timing: 'downtime' }, steps: [{ type: 'restConfig', table: { dice: { count: 1, sides: 6 },
        outcomes: ['Heal', { item: 'Rope' }] } }] }] } });
    const ctx = { model, expert: false, setExpert: () => {}, names: summaryNames({ rules: [] }), place: {} as never,
      steps: () => { throw new Error('unused'); }, condition: () => { throw new Error('unused'); },
      automation: () => { throw new Error('unused'); }, refresh: () => {} } as FieldContext;
    const field = STEPS.restConfig.fields.table.fields!.outcomes;
    const render = () => fieldControl(ctx, POINTER, field) as unknown as FakeElement;
    const rows = render().querySelectorAll('input[type="text"]');
    expect(rows.map(input => input.value)).toEqual(['Heal', 'Rope']);
    const toggles = render().querySelectorAll('input[type="checkbox"]');
    expect(toggles.map(toggle => toggle.checked)).toEqual([false, true]);
    await toggles[0].toggle(true);
    expect(model.get(POINTER)).toEqual([{ item: 'Heal' }, { item: 'Rope' }]);
    await toggles[1].toggle(false);
    expect(model.get(POINTER)).toEqual([{ item: 'Heal' }, 'Rope']);
  });
});
