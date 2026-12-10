// The Brew a potion dialog of the rest dialog (docs/ONLINE_PLAY.md "Brewing potions"): the potion's name, ingredients and
// delivery, with a live summary drawn from the recipe rules (potion-recipe.ts).
import { closeDialog, el, openDialog } from '../core/dom';
import { stepper } from '../core/stepper';
import { choiceField } from '../core/choice';
import { gameChoice } from './game-choice';
import { sharedText } from './text-catalog';
import type { CharacterSheet } from './data';
import type { RestBrew } from '../automation/schema';
import { POTION_DELIVERIES, POTION_KINDS, potionAutoName, potionCountdown, potionDescription, potionDifficulty, potionHasEffect, potionIngredients,
  type PotionBrew, type PotionCheck, type PotionDelivery, type PotionRecipe } from './potion-recipe';

/** How many of `item` the character carries (custom rows are not ingredients). */
function carried(c: CharacterSheet, item: string): number {
  return c.inventory.filter(row => !row.custom && row.name === item).reduce((sum, row) => sum + Math.max(0, row.qty ?? 0), 0);
}

/**
 * The Brew a potion dialog: the potion's name, its ingredients (steppers up to what the character carries, at most `max` in
 * all), its delivery and a live summary; the host checks the name as it is typed (`check`). Resolves with the brew, or
 * undefined when cancelled.
 */
export function openBrewDialog(host: HTMLElement, c: CharacterSheet, config: RestBrew, max: number, initial: PotionBrew | undefined,
  check: ((brew: PotionBrew) => Promise<PotionCheck>) | undefined): Promise<PotionBrew | undefined> {
  return new Promise(resolve => {
    const recipe: PotionRecipe = { counts: { ...initial?.recipe.counts }, delivery: initial?.recipe.delivery ?? 'ingest' };
    const name = el('input', { type: 'text', value: initial?.name ?? '', maxLength: 60, autocomplete: 'off' });
    name.setAttribute('aria-label', sharedText('potion.dialog.name'));
    // Until the player types a name, the potion is named after its ingredients ("2 Heal Soothe Potion"); an emptied field goes back
    // to that name, which also shows as the placeholder.
    let autoName = !initial || initial.name === potionAutoName(initial.recipe);
    const potionName = () => name.value.trim() || potionAutoName(recipe);
    const nameHint = el('small', { class: 'muted' });
    let nameProblem: string | undefined;
    const count = el('small', { class: 'muted' });
    // Only the ingredients the character carries are offered.
    const steppers = POTION_KINDS.filter(kind => carried(c, config.ingredients[kind]) > 0).map(kind => {
      const item = config.ingredients[kind];
      const have = carried(c, item);
      const control = stepper({ value: Math.min(recipe.counts[kind] ?? 0, have), min: 0, max: have, label: item,
        onChange: value => { recipe.counts[kind] = value; update(); } });
      const row = el('div', { class: 'dh-brew-ingredient' }, el('span', {}, item, el('small', { class: 'muted' }, ` ${have}`)), control.element);
      return { kind, have, control, row };
    });
    const delivery = gameChoice({ label: sharedText('potion.dialog.delivery'), presentation: 'segmented', value: [recipe.delivery],
      options: POTION_DELIVERIES.map(id => ({ id, label: sharedText(`potion.delivery.${id}`) })),
      onChange: ([id]) => { recipe.delivery = (POTION_DELIVERIES as readonly string[]).includes(id) ? id as PotionDelivery : 'ingest'; update(); } });
    const facts = el('div', { class: 'dh-brew-facts' });
    const description = el('p', { class: 'dh-brew-description' });
    const done = el('button', { type: 'button', class: 'primary' }, sharedText('potion.dialog.done'));
    const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
    let checked = 0;
    const brew = (): PotionBrew => ({ name: potionName(), recipe: { counts: Object.fromEntries(POTION_KINDS
      .filter(kind => (recipe.counts[kind] ?? 0) > 0).map(kind => [kind, recipe.counts[kind]!])), delivery: recipe.delivery } });
    /** Asks the host about the name and effects; only the newest answer counts. */
    const checkName = () => {
      const current = brew();
      const ticket = ++checked;
      nameProblem = undefined;
      if (!current.name || !potionHasEffect(current.recipe) || !check) { nameHint.textContent = ''; update(false); return; }
      void check(current).then(answer => {
        if (ticket !== checked) return;
        nameProblem = answer.problem;
        nameHint.textContent = answer.problem ?? (answer.match ? sharedText('potion.dialog.match', { potion: answer.match }) : sharedText('potion.dialog.newPotion'));
        nameHint.classList.toggle('error', !!answer.problem);
        update(false);
      }, () => { if (ticket === checked) { nameHint.textContent = ''; update(false); } });
    };
    let timer: ReturnType<typeof setTimeout> | undefined;
    const update = (recheck = true) => {
      const total = potionIngredients(recipe);
      if (autoName && recheck && name.value.trim() !== potionAutoName(recipe)) name.value = potionAutoName(recipe);
      name.placeholder = potionAutoName(recipe);
      for (const entry of steppers) entry.control.setLimits(0, Math.min(entry.have, (recipe.counts[entry.kind] ?? 0) + max - total));
      count.textContent = sharedText('potion.dialog.count', { count: total, max });
      facts.replaceChildren(
        el('span', {}, `${sharedText('potion.dialog.countdown')} `, el('b', {}, String(potionCountdown(recipe)))),
        el('span', {}, `${sharedText('potion.dialog.difficulty')} `, el('b', {}, String(potionDifficulty(recipe)))),
        el('span', { class: 'muted' }, sharedText('potion.dialog.trait')));
      const effect = potionHasEffect(recipe);
      description.textContent = effect ? potionDescription(recipe) : sharedText('potion.error.noEffect');
      description.classList.toggle('harmful', effect && (recipe.counts.invert ?? 0) > 0);
      done.disabled = !effect || !potionName() || !!nameProblem;
      if (recheck) { clearTimeout(timer); timer = setTimeout(checkName, 250); }
    };
    name.addEventListener('input', () => {
      // Typing names the potion; emptying the field names it after its ingredients again.
      autoName = !name.value.trim();
      update();
    });
    let dialog: HTMLDialogElement | undefined;
    let result: PotionBrew | undefined;
    done.addEventListener('click', () => { if (done.disabled) return; result = brew(); closeDialog(dialog); });
    cancel.addEventListener('click', () => closeDialog(dialog));
    dialog = openDialog({ class: 'dh dh-rolldlg dh-brewdlg', heading: 'h4', title: sharedText('potion.dialog.title'), owner: host.ownerDocument,
      body: [
        el('div', { class: 'dh-brew-field' }, el('span', {}, sharedText('potion.dialog.name')), name, nameHint,
          el('small', { class: 'muted' }, sharedText('potion.dialog.autoName'))),
        el('div', { class: 'dh-brew-field' }, el('span', { class: 'dh-brew-label' }, sharedText('potion.dialog.ingredients'), count),
          ...steppers.map(entry => entry.row), el('small', { class: 'muted' },
            sharedText(steppers.length ? 'potion.dialog.limit' : 'potion.dialog.noIngredients', { max }))),
        el('div', { class: 'dh-brew-field' }, choiceField(sharedText('potion.dialog.delivery'), delivery),
          el('small', { class: 'muted' }, sharedText('potion.dialog.deliveryHint'))),
        el('div', { class: 'dh-brew-summary' }, facts, description, el('small', { class: 'muted' }, sharedText('potion.dialog.consumed'))),
      ], actions: [cancel, done], cancel, primary: done, onClose: () => { clearTimeout(timer); resolve(result); } });
    update();
    name.focus();
  });
}
