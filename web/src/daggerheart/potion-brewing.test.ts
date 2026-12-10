// Brewing potions in the browser: the recipe rules the brew dialog previews (the host's PotionRecipe makes the potion), and the
// long rest dialog's brewing move: its Choose ingredients dialog, the brew the host commits, and the roll that follows.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { openRestDialog } from './rest-view';
import { sharedJoin, sharedText } from './text-catalog';
import { potionAutoName, potionCountdown, potionDescription, potionDifficulty, potionHasEffect, type PotionRecipe } from './potion-recipe';
import { FakeElement, installFakeDom } from '../test-support/fake-dom';
import { nameOf, sheet } from '../test-support/rest';
import type { FeatureRequest } from '../api';
import { fakeThrownDice, type ThrownDice } from '../test-support/thrown-dice';

const KIT = { slot: 'item', category: 'items', id: 'test-ingredient-kit' } as const;
const recipe = (counts: PotionRecipe['counts'], delivery: PotionRecipe['delivery'] = 'ingest'): PotionRecipe => ({ counts, delivery });

let dice: ThrownDice | undefined;
afterEach(() => { vi.unstubAllGlobals(); dice?.restore(); dice = undefined; });

describe('a brewed potion\'s recipe', () => {
  it('takes half the ingredients (rounded up) as its countdown, doubled before rounding for contact or gas', () => {
    expect(potionCountdown(recipe({ heal: 1 }))).toBe(1);
    expect(potionCountdown(recipe({ heal: 2, bolster: 1 }))).toBe(2);
    expect(potionCountdown(recipe({ heal: 1, soothe: 1, invert: 1 }, 'gas'))).toBe(3);
    expect(potionDifficulty(recipe({ heal: 2, bolster: 1 }))).toBe(13);
    expect(potionHasEffect(recipe({ bolster: 1, invert: 1 }))).toBe(false);
  });

  it('names an unnamed potion after its ingredients', () => {
    const [heal, soothe, bolster] = ['heal', 'soothe', 'bolster'].map(kind => sharedText(`potion.kind.${kind}`));
    expect(potionAutoName(recipe({ heal: 2, soothe: 1, bolster: 2 }))).toBe(sharedText('potion.autoName', { ingredients: [
      sharedText('potion.autoName.count', { count: 2, kind: heal }), soothe, sharedText('potion.autoName.count', { count: 2, kind: bolster }),
    ].join(sharedJoin('potion.autoNameJoin')) }));
    expect(potionAutoName(recipe({}))).toBe('');
  });

  it('describes its effects: each Bolster doubles them again, an Invert makes them harmful', () => {
    expect(potionDescription(recipe({ heal: 1, bolster: 2 }))).toBe(sharedText('potion.lead.ingest',
      { effects: sharedText('potion.clause.heal.self', { amount: 8 }) }));
    expect(potionDescription(recipe({ heal: 1, soothe: 1, invert: 2 }, 'contact'))).toBe(sharedText('potion.lead.contact', {
      effects: sharedText('potion.clause.heal.harmful.other', { amount: 2 }) + sharedJoin('potion.effectsLastJoin')
        + sharedText('potion.clause.soothe.harmful.other', { amount: 2 }) }));
  });
});

describe('the long rest\'s brewing move', () => {
  function open(project?: { name: string; difficulty: number }) {
    const dom = installFakeDom();
    dice = fakeThrownDice();
    const c = sheet([KIT]);
    c.proficiency.on = 3;
    c.inventory.push({ name: 'Test Heal Ingredient', type: 'gear', qty: 2 }, { name: 'Test Bolster Ingredient', type: 'gear', qty: 1 });
    const commit = vi.fn(async (_rest: NonNullable<FeatureRequest['rest']>) => {});
    const potionRoll = vi.fn();
    openRestDialog(new FakeElement('div') as unknown as HTMLElement, c, 'long', () => {}, commit, {
      potionRoll, ...project && { potionProject: () => ({ countdownId: 'cd', actorId: 'mira', name: project.name, difficulty: project.difficulty,
        kit: nameOf(KIT), recipe: recipe({ heal: 2, bolster: 1 }) }), potionCountdownValue: () => 1 } });
    const select = () => dom.body.querySelectorAll('select')[0];
    const move = () => select().querySelectorAll('option').find(option => option.value.endsWith('|action-brew'))!;
    const go = () => dom.body.buttons(sharedText('restDialog.go.long'))[0];
    return { dom, c, commit, potionRoll, select, move, go };
  }

  it('asks for the ingredients in their own dialog, then the host takes them and the roll follows the rest', async () => {
    const { dom, commit, potionRoll, select, move, go } = open();
    select().value = move().value;
    await select().dispatch('change');
    expect(go().disabled).toBe(true);
    await dom.body.buttons(sharedText('potion.rest.choose'))[0].click();
    const brew = dom.body.querySelector('.dh-brewdlg')!;
    // Only the ingredients the character carries.
    expect(brew.querySelectorAll('.dh-brew-ingredient').map(row => row.querySelector('span')!.text().split(' ')[0]))
      .toEqual(['Test', 'Test']);
    expect(brew.text()).not.toContain('Test Soothe Ingredient');
    const name = brew.querySelector('input[type="text"]')!;
    // Unnamed, it is named after its ingredients as they are chosen.
    await brew.querySelectorAll('button').find(button => button.getAttribute('aria-label') === 'Increase Test Heal Ingredient')!.click();
    expect(name.value).toBe(potionAutoName(recipe({ heal: 1 })));
    await brew.querySelectorAll('button').find(button => button.getAttribute('aria-label') === 'Decrease Test Heal Ingredient')!.click();
    name.value = 'Dragonfire Tonic';
    await name.dispatch('input');
    for (const label of ['Test Heal Ingredient', 'Test Heal Ingredient', 'Test Bolster Ingredient'])
      await brew.querySelectorAll('button').find(button => button.getAttribute('aria-label') === `Increase ${label}`)!.click();
    expect(brew.querySelector('.dh-brew-description')!.text()).toBe(sharedText('potion.lead.ingest',
      { effects: sharedText('potion.clause.heal.self', { amount: 8 }) }));
    await brew.buttons(sharedText('potion.dialog.done'))[0].click();
    expect(dom.body.querySelector('.dh-brew-pick strong')!.text()).toBe('Dragonfire Tonic');
    expect(go().disabled).toBe(false);
    await go().click();
    expect(commit).toHaveBeenCalledOnce();
    const rest = commit.mock.calls[0][0];
    expect(rest.picks[0].brew).toEqual({ name: 'Dragonfire Tonic', recipe: { counts: { heal: 2, bolster: 1 }, delivery: 'ingest' } });
    // The browser leaves the ingredients on the sheet: the host takes them.
    expect(rest.sheet.inventory.find(item => item.name === 'Test Heal Ingredient')!.qty).toBe(2);
    expect(potionRoll).toHaveBeenCalledWith({ name: 'Dragonfire Tonic', difficulty: 13 });
  });

  it('works on the potion in progress: no ingredients to choose, only the roll after the rest', async () => {
    const { dom, commit, potionRoll, select, move, go } = open({ name: 'Dragonfire Tonic', difficulty: 13 });
    expect(move().text()).toBe(sharedText('potion.move.work', { source: nameOf(KIT), potion: 'Dragonfire Tonic', left: 1, total: 2 }));
    select().value = move().value;
    await select().dispatch('change');
    expect(dom.body.buttons(sharedText('potion.rest.choose'))).toHaveLength(0);
    await go().click();
    expect(commit).not.toHaveBeenCalled();
    expect(potionRoll).toHaveBeenCalledWith({ name: 'Dragonfire Tonic', difficulty: 13 });
  });
});
