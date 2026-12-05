// The Companion page: the companion's fields, Stress, attack, Experiences and training, and its damage dialog.
import { signed } from '../../../core/util/format';
import { el, openDialog } from '../../../core/dom';
import { choiceField } from '../../../core/choice';
import { stepper, stepperField } from '../../../core/stepper';
import { openCompanionMancer } from '../../mancer';
import { companionAvailable, companionFeatures, companionRules, companionWeapon, armoredOptionName, armoredTraining, markCompanionDamage } from '../../companion';
import { rich } from '../../rich';
import { sharedText } from '../../text-catalog';
import { damageTypeChoice } from '../../game-choice';
import type { SheetCtx } from '../context';
import { card, featureCard, pips, tag, vital } from '../widgets';
import { actionRow } from '../automation-rows';
import { weaponSlot } from './equipment';

export function companionPage(ctx: SheetCtx): HTMLElement {
  const { c, opts } = ctx;
  const pet = c.companion;
  if (!pet) {
    const create = el('button', { type: 'button', class: 'primary' },sharedText('companion.page.create'));
    create.addEventListener('click', () => { void openCompanionMancer(ctx.root, c, ctx.render); });
    return el('div', { class: 'dh-start' }, create);
  }
  const w = companionWeapon(c)!;
  const available = companionAvailable(c);
  const edit = (label: string, value: string, set: (value: string) => void) => {
    const input = el('input', { value, ariaLabel: label, required: true });
    input.addEventListener('change', () => {
      if (!input.value.trim()) { input.value = value; opts.onLog?.(sharedText('companion.page.emptyField', { label })); return; }
      set(input.value.trim()); ctx.render();
    });
    return el('label', { class: 'field' }, label, input);
  };
  const command = el('button', { type: 'button', class: 'small primary', disabled: !available }, sharedText('companion.page.command'));
  command.addEventListener('click', () => ctx.rolls.duality(sharedText('companion.page.commandRoll', { companion: pet.name }), w.trait, ['companion', 'spellcast', `trait:${w.trait}`]));
  const takeDamage = el('button', { type: 'button', class: 'small', disabled: !available }, sharedText('companion.page.takeDamage'));
  takeDamage.addEventListener('click', () => openCompanionDamage(ctx));
  const stress = pips(pet.stress, sharedText('companion.page.stressPips'), 'var(--stress)', false, ctx.render);
  if (!available) stress.querySelectorAll<HTMLButtonElement>('button').forEach(b => { b.disabled = true; });
  const learned = companionFeatures(c).map(f => {
    const feature = featureCard(f);
    const count = pet.training.filter(t => companionRules(c)!.options.find(o => o.id === t.id)?.name === f.name).length;
    if (count > 1) feature.querySelector('.ft')?.append(tag(sharedText('companion.page.trainingCount', { count })));
    const actions = actionRow(ctx, `feat:${f.name}`, f.automation, f.name);
    if (actions) feature.append(actions);
    return feature;
  });
  return el('div', { class: 'cols companion-page' },
    el('div', {},
      card(sharedText('companion.page.card.companion'), null, el('div', { class: 'fields' },
        edit(sharedText('companion.page.field.name'), pet.name, value => { pet.name = value; }),
        edit(sharedText('companion.page.field.animal'), pet.animal, value => { pet.animal = value; })),
        el('div', { class: 'row' }, vital(sharedText('companion.page.field.evasion'), el('div', { class: 'big' }, String(pet.evasion))),
          vital(sharedText('companion.page.field.stress'), stress)),
        el('p', { class: available ? 'muted' : 'error' }, sharedText(available ? 'companion.page.available' : 'companion.page.unavailable')),
        el('div', { class: 'actions' }, command, takeDamage)),
      card(sharedText('companion.page.card.attack'), null, weaponSlot(ctx, w),
        edit(sharedText('companion.page.field.attack'), pet.attack, value => { pet.attack = value; })),
      card(sharedText('companion.page.card.experiences'), null, ...pet.experienceStats.map((experience, i) =>
        el('div', { class: 'row exp' }, edit(sharedText('companion.page.field.experience', { number: i + 1 }), experience.name, value => { experience.name = value; }),
          el('span', { class: 'mod' }, signed(experience.mod)))))),
    el('div', {}, card(sharedText('companion.page.card.training'), null, ...(learned.length ? learned : [el('p', { class: 'muted' }, sharedText('companion.page.noTraining'))])),
      card(sharedText('companion.page.card.together'), null, rich(sharedText('companion.page.together')))));
}

export function openCompanionDamage(ctx: SheetCtx): void {
  const { c, opts } = ctx;
  const amount = stepper({ value: 1, min: 1, max: Infinity, label: sharedText('damageDialog.amountLabel') });
  const type = damageTypeChoice(sharedText('companion.damageDialog.typeLabel'), 'physical');
  const armoredName = armoredTraining(c);
  const armored = el('input', { type: 'checkbox', disabled: !armoredName || c.armorTrack.on >= c.armorTrack.slots });
  const error = el('div', { class: 'error', role: 'alert' });
  const apply = el('button', { type: 'button', class: 'primary' }, sharedText('dialog.apply'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  cancel.addEventListener('click', () => dialog.close());
  apply.addEventListener('click', () => {
    if (!Number.isInteger(amount.value) || amount.value < 1) { error.textContent = sharedText('companion.damageDialog.invalidAmount'); return; }
    if (!companionAvailable(c)) { error.textContent = sharedText('companion.unavailable'); return; }
    try {
      const summary = markCompanionDamage(c, armored.checked);
      opts.onLog?.(summary);
      dialog.close(); ctx.render();
    }
    catch (e) { error.textContent = (e as Error).message; }
  });
  const dialog = openDialog({ class: 'dh dh-rolldlg', ariaLabel: sharedText('companion.damageDialog.ariaLabel'), heading: 'h4',
    title: sharedText('companion.damageDialog.title'), body: [stepperField(sharedText('damageDialog.amountLabel'), amount),
      choiceField(sharedText('companion.damageDialog.typeLabel'), type),
      // Named by the companion declaration's armored option (trained or not), not by code.
      el('label', { class: 'dh-roll-option' }, armored, el('span', {}, sharedText('companion.damageDialog.armored', { option: armoredOptionName(c) }))),
      error],
    actions: [cancel, apply], cancel, primary: apply });
}
