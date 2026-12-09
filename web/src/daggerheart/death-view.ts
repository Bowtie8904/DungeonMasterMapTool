import { closeDialog, el, hideDialog, openDialog, showDialog } from '../core/dom';
import { stepper, stepperField } from '../core/stepper';
import type { CharacterSheet } from './data';
import { basicDeathOptions, canMakeDeathMove, recoverableHp, undyingTexts, type DeathMove, type DeathMoveExtras, type DeathOptions } from './death';
import type { RollMessage } from '../protocol';
import { sharedText } from './text-catalog';
import { formatText } from '../core/util/text-template';
import type { ChoiceOption } from '../core/choice';
import { gameChoice } from './game-choice';

export function openDeathDialog(root: HTMLElement, c: CharacterSheet, take: (move: DeathMove, extras?: DeathMoveExtras) => Promise<void>, load?: () => Promise<DeathOptions>, initial?: string): void {
  let dialog: HTMLDialogElement | undefined;
  const error = el('p', { class: 'error', role: 'alert' });
  // The core moves' descriptions are shared texts; a source move's is its declaration's, sent with the host's options.
  const descriptions: Partial<Record<DeathMove, string>> = {
    blaze: sharedText('death.text.blaze'),
    avoid: sharedText('death.text.avoid'),
    risk: sharedText('death.text.risk'),
  };
  const moveOptions = (list: DeathOptions['options']): ChoiceOption[] => list.map(o => ({ id: o.move, label: o.label,
    description: descriptions[o.move as DeathMove] ?? o.description ?? '', ...o.disabled !== undefined && { disabled: o.disabled } }));
  const select = gameChoice({ label: sharedText('death.dialog.ariaLabel'), options: moveOptions(basicDeathOptions().options), value: ['blaze'],
    presentation: 'cards', onChange: () => paint() });
  const fields = el('div', { class: 'dh-roll-options' });
  const notes = el('div', {});
  let options = basicDeathOptions();
  let extras: () => DeathMoveExtras = () => ({});
  let validateExtras: () => string | undefined = () => undefined;
  let maskRefusal = '';
  const paint = () => {
    const move = select.value as DeathMove;
    fields.replaceChildren();
    const reason = options.options.find(o => o.move === move)?.disabled;
    if (reason) fields.append(el('p', { class: 'error' }, reason));
    const relevant = options.bonuses.filter(b => b.moves.includes(move));
    const spendBonus = relevant.find(b => b.kind === 'hopeSpend');
    const maskBonus = relevant.find(b => b.kind === 'mask');
    // The bonuses' field labels are their declarations' texts (sent with the host's options).
    const spend = stepper({ value: 0, min: 0, max: c.hope.on, label: spendBonus?.field ?? '' });
    const mask = el('input', { type: 'checkbox', ariaLabel: maskBonus?.field ?? '' });
    const wearing = el('input', { type: 'checkbox', ariaLabel: maskBonus?.confirm ?? '' });
    for (const bonus of relevant) {
      const text = bonus.bonus !== undefined ? sharedText('death.dialog.bonusHope', { text: bonus.label, amount: bonus.bonus }) : bonus.label;
      fields.append(el('p', { class: 'muted' }, bonus.disabled ? sharedText('death.dialog.withReason', { text, reason: bonus.disabled }) : text));
    }
    if (spendBonus) { spend.disabled = !!spendBonus.disabled; fields.append(stepperField(spendBonus.field ?? '', spend)); }
    if (maskBonus) {
      mask.disabled = wearing.disabled = !!maskBonus.disabled;
      fields.append(el('label', {}, maskBonus.field ?? '', mask), el('label', {}, maskBonus.confirm ?? '', wearing));
    }
    maskRefusal = maskBonus?.confirmMissing ?? '';
    extras = () => ({
      ...(spendBonus && !spend.disabled && spend.value > 0 ? { blessedHope: spend.value } : {}),
      ...(maskBonus && !mask.disabled && mask.checked ? { mask: true, wearingMask: wearing.checked } : {}),
    });
    validateExtras = () => spendBonus && !spend.disabled && (!Number.isInteger(spend.value) || spend.value < 0 || spend.value > c.hope.on)
      ? sharedText('death.dialog.invalidHope') : undefined;
    confirm.disabled = !!reason || !options.options.some(o => o.move === move);
  };
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  cancel.addEventListener('click', () => dialog?.close());
  const confirm = el('button', { type: 'button', class: 'primary' }, sharedText('death.dialog.confirm'));
  confirm.addEventListener('click', async () => {
    if (confirm.disabled) return;
    if (!canMakeDeathMove(c)) { error.textContent = sharedText('death.dialog.notAllowed'); return; }
    const invalid = validateExtras();
    if (invalid) { error.textContent = invalid; return; }
    const values = extras();
    if (values.blessedHope !== undefined && (!Number.isInteger(values.blessedHope) || values.blessedHope > c.hope.on)) { error.textContent = sharedText('death.dialog.invalidHope'); return; }
    if (values.mask && !values.wearingMask) { error.textContent = maskRefusal; return; }
    confirm.disabled = select.disabled = cancel.disabled = true;
    // The dialog gets out of the way while the dice roll and the move commits; a failure brings it back with the error.
    hideDialog(dialog);
    try {
      if (Object.keys(values).length) await take(select.value as DeathMove, values);
      else await take(select.value as DeathMove);
      closeDialog(dialog);
    } catch (e) {
      error.textContent = (e as Error).message;
      confirm.disabled = select.disabled = cancel.disabled = false;
      showDialog(dialog);
    }
  });
  dialog = openDialog({ class: 'dh dh-rolldlg dh-option-rolldlg', wide: true, ariaLabel: sharedText('death.dialog.ariaLabel'), heading: 'h4',
    title: sharedText('death.dialogTitle', { actor: c.name }), owner: root.ownerDocument,
    body: [select.element, fields, notes, el('p', { class: 'muted' }, sharedText('death.dialog.publicNote')), error],
    actions: [cancel, confirm], cancel, primary: confirm });
  if (load) {
    confirm.disabled = select.disabled = true;
    error.textContent = sharedText('death.dialog.loading');
    void load().then(result => {
      if (!dialog?.isConnected) return;
      options = result;
      // A source the host could not use is left out; the base moves stay available.
      notes.replaceChildren(...(result.problems ?? []).map(problem => el('p', { class: 'muted' }, problem)));
      const first = result.options.find(o => o.disabled === undefined) ?? result.options[0];
      select.setOptions(moveOptions(result.options), [result.options.some(o => o.move === initial) ? initial! : first?.move ?? '']);
      select.disabled = false;
      error.textContent = '';
      paint();
      if (initial && !result.options.some(o => o.move === initial)) {
        error.textContent = sharedText('death.dialog.hostNoMove');
        confirm.disabled = true;
      }
    }).catch((e: Error) => { error.textContent = e.message; });
  } else if (initial) {
    if (options.options.some(o => o.move === initial)) { select.value = initial; paint(); }
    else { error.textContent = sharedText('death.dialog.hostNoSupport'); confirm.disabled = true; }
  }
}

export function openDeathRecovery(root: HTMLElement, c: CharacterSheet, roll: RollMessage, submit: (recovery: { hp?: number; stress?: number; undying?: boolean }) => Promise<void>, onClose?: () => void): void {
  const result = roll.deathResult!;
  let dialog: HTMLDialogElement | undefined;
  const error = el('p', { class: 'error', role: 'alert' });
  const controls = el('div');
  const hpLabel = sharedText('death.recoveryDialog.track.hp');
  const stressLabel = sharedText('death.recoveryDialog.track.stress');
  const track = (label: string, max: number) => stepper({ value: 0, min: 0, max,
    label: sharedText('death.recoveryDialog.inputAria', { track: label }), onChange: () => update() });
  const hp = track(hpLabel, recoverableHp(c));
  const stress = track(stressLabel, c.stress.on);
  const total = el('p');
  // Each track takes at most what it has marked and what the budget leaves after the other.
  const update = () => {
    hp.setLimits(0, Math.max(0, Math.min(recoverableHp(c), result.budget - stress.value)));
    stress.setLimits(0, Math.max(0, Math.min(c.stress.on, result.budget - hp.value)));
    total.textContent = sharedText('death.recoveryDialog.allocated', { amount: hp.value + stress.value, budget: result.budget });
  };
  controls.append(stepperField(hpLabel, hp), stepperField(stressLabel, stress));
  update();
  const failed = result.outcome === 'fear' && !result.converted;
  const critical = result.outcome === 'crit';
  const undying = undyingTexts(roll);
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const apply = el('button', { type: 'button', class: 'primary' }, failed ? undying.confirm : sharedText(critical ? 'death.recoveryDialog.clearAll' : 'death.recoveryDialog.apply'));
  const close = () => dialog?.close();
  cancel.addEventListener('click', close);
  apply.addEventListener('click', async () => {
    if (apply.disabled) return;
    if (result.claimed || (failed && (!result.undying || result.converted))) { error.textContent = sharedText('death.recoveryDialog.noLonger'); return; }
    const h = critical ? recoverableHp(c) : hp.value;
    const s = critical ? c.stress.on : stress.value;
    if (!failed && (!Number.isInteger(h) || !Number.isInteger(s) || h < 0 || s < 0 || h > recoverableHp(c) || s > c.stress.on || (!critical && h + s > result.budget))) {
      error.textContent = sharedText('death.recoveryDialog.invalid'); return;
    }
    apply.disabled = cancel.disabled = true;
    try { await submit(failed ? { undying: true } : { hp: h, stress: s }); close(); }
    catch (e) { error.textContent = (e as Error).message; apply.disabled = cancel.disabled = false; }
  });
  dialog = openDialog({ class: 'dh dh-rolldlg', ariaLabel: sharedText('death.recoveryDialog.ariaLabel'), heading: 'h4',
    title: failed ? undying.title : sharedText('death.recoveryDialog.title'), owner: root.ownerDocument,
    body: [failed ? el('p', {}, formatText(undying.description, { before: c.permanentHp ?? 0, after: (c.permanentHp ?? 0) + 1 }))
      : critical ? el('p', {}, sharedText('death.recoveryDialog.critical')) : el('div', {}, controls, total), error],
    actions: [cancel, apply], cancel, primary: apply, onClose });
}

export function openScarsDialog(root: HTMLElement, c: CharacterSheet, changed: () => void): void {
  let dialog: HTMLDialogElement | undefined;
  const amount = stepper({ value: c.scars ?? 0, min: 0, max: c.hope.total, label: sharedText('scarsDialog.ariaLabel') });
  const error = el('p', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  cancel.addEventListener('click', () => dialog?.close());
  const save = el('button', { type: 'button', class: 'primary' }, sharedText('scarsDialog.save'));
  save.addEventListener('click', () => {
    const n = amount.value;
    if (!Number.isInteger(n) || n < 0 || n > c.hope.total) { error.textContent = sharedText('scarsDialog.range', { max: c.hope.total }); return; }
    c.scars = n;
    dialog?.close();
    changed();
  });
  dialog = openDialog({ class: 'dh dh-rolldlg', ariaLabel: sharedText('scarsDialog.ariaLabel'), heading: 'h4', title: sharedText('scarsDialog.title'),
    owner: root.ownerDocument, body: [el('p', {}, sharedText('scarsDialog.text')), el('p', {}, sharedText('scarsDialog.heal')),
      stepperField(sharedText('scarsDialog.label'), amount), error],
    actions: [cancel, save], cancel, primary: save });
}
