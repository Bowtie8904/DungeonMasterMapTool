// Task CE4: the step picker offers the steps that fit the behaviour and greys out the others with the reason.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { installFakeDom, openDialog, type FakeDom, type FakeElement } from '../automation-v2/test-dom';
import { COMMON_STEPS, STEPS } from './descriptors';
import { openStepPicker, pickerFamilies } from './step-picker';

const step = (families: ReturnType<typeof pickerFamilies>, type: string) => families.flatMap(family => family.steps).find(item => item.type === type)!;

describe('step picker', () => {
  it('opens on the most used steps and lists every step in a family', () => {
    const families = pickerFamilies({ context: 'action' });
    expect(families[0].steps.map(item => item.type)).toEqual([...COMMON_STEPS]);
    const listed = new Set(families.slice(1).flatMap(family => family.steps.map(item => item.type)));
    expect([...listed].sort()).toEqual(Object.keys(STEPS).sort());
  });

  it('filters by the behaviour\'s context', () => {
    const action = pickerFamilies({ context: 'action' });
    expect(step(action, 'spend').reason).toBeUndefined();
    expect(step(action, 'modify').reason).toBe('Only in an always-on behaviour.');
    expect(step(action, 'rollModifier').reason).toBe('Only before or after a roll.');
    const passive = pickerFamilies({ context: 'passive' });
    expect(step(passive, 'modify').reason).toBeUndefined();
    expect(step(passive, 'spend').reason).toBeDefined();
    expect(step(pickerFamilies({ context: 'passive', conditional: true }), 'counter').reason).toBeDefined();
    expect(step(pickerFamilies({ context: 'rollBefore' }), 'rollModifier').reason).toBeUndefined();
    expect(step(pickerFamilies({ context: 'action', category: 'domain-cards' }), 'consumeItem').reason).toBeDefined();
    expect(step(pickerFamilies({ context: 'action', category: 'consumables' }), 'consumeItem').reason).toBeUndefined();
  });

  describe('dialog', () => {
    let dom: FakeDom;
    beforeEach(() => { dom = installFakeDom(); });
    afterEach(() => { vi.unstubAllGlobals(); });

    it('shows disabled steps with their reason and adds an allowed one from the details pane', async () => {
      const picked: string[] = [];
      openStepPicker({ behaviour: 'Test', where: { context: 'action' }, pick: type => picked.push(type) });
      const dialog = openDialog(dom.body as unknown as FakeElement, 'Add a step to “Test”')!;
      const cards = dialog.querySelectorAll('button.ee-picker-card') as FakeElement[];
      const modify = cards.find(card => card.dataset.step === 'modify')!;
      expect(modify.getAttribute('aria-disabled')).toBe('true');
      expect(modify.text()).toContain('Only in an always-on behaviour.');
      await modify.click();
      expect(dialog.buttons('Add this step')[0].disabled).toBe(true);
      await cards.find(card => card.dataset.step === 'spend')!.click();
      await dialog.buttons('Add this step')[0].click();
      expect(picked).toEqual(['spend']);
      expect(dialog.open).toBe(false);
    });
  });
});
