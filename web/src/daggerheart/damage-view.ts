import { formatText } from '../core/util/text-template';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import { closeDialog, el, hideDialog, openDialog, showDialog } from '../core/dom';
import { choiceField } from '../core/choice';
import { stepper, stepperField } from '../core/stepper';
import { damageTypeChoice, gameChoice } from './game-choice';
import { confirmDialog } from '../dialogs';
import type { CharacterSheet } from './data';
import type { FeatureRequest } from '../api';
import { optionRowParts, type DiceRoll } from './engine';
import {
  AvailableMitigation, DamageInput, DamageType, severityText, applyDamage, availableMitigations, computeDamage, mitigationBlocker, mitigationCostText, quantityMax,
} from './damage';
import { mitigationClearsStress, mitigationScope, mitigationUses } from './damage-mitigation';
import { previewRolls, replayRolls, rollPhysically, type RecordedRoll } from './physical-dice';

/** The default recovery control (Hope or Stress) of a `recoveryChoice` option; a rule's `choose` declares its own. */
const v1Recovery = () => ({ prompt: sharedText('damageDialog.v1Recovery.prompt'), ariaLabel: sharedText('damageDialog.v1Recovery.ariaLabel'),
  options: [{ id: 'hope', label: sharedText('damageDialog.v1Recovery.hope') }, { id: 'stress', label: sharedText('damageDialog.v1Recovery.stress') }] });

/** Incoming-damage dialog: enter damage, pick mitigation, preview the HP to mark, then apply. */
export function openDamageDialog(host: HTMLElement, c: CharacterSheet, onDone: (summary: string, severity: number, incomingDamage: boolean) => void, initial?: { damage: number; type: DamageType; excludeCompanionIntercept?: boolean; guard?: () => string | null; direct?: true },
  commit?: (damage: NonNullable<FeatureRequest['incomingDamage']>, rebase?: (sheet: CharacterSheet) => NonNullable<FeatureRequest['incomingDamage']>) => Promise<void>,
  reportRoll?: (label: string, value: number) => void): void {
  const options = availableMitigations(c).filter(m => !initial?.excludeCompanionIntercept || !m.option.companionIntercept);
  const input: DamageInput = {
    damage: initial?.damage ?? 0, type: initial?.type ?? 'physical', armor: false, armorCount: 1, selected: new Set(options.filter((m) => m.option.defaultOn).map((m) => m.id)),
    quantities: {}, rolls: {},
  };
  let dialog: HTMLDialogElement | undefined;
  const close = () => closeDialog(dialog);
  /** Applying: the dice are rolling or the damage is being committed, so Apply ignores another click. */
  let busy = false;
  /** The dice of the applied damage's consequences thrown by an earlier attempt (one that failed), which a retry uses again. */
  let consequenceRolls: RecordedRoll[] = [];
  /**
   * The damage as the dialog shows it: the mitigation dice already thrown (`input.rolls`, kept for the dialog), and a stand-in
   * for those not thrown yet, which roll when the damage is applied (`pending`, by option ID). Showing it never throws dice.
   */
  const previewDamage = () => {
    const rolls = structuredClone(input.rolls ?? {});
    const preview = previewRolls();
    const r = computeDamage(c, options, { ...input, rolls }, preview.roll);
    const pending = new Set(Object.keys(rolls).filter(id => (r.used[id]?.length ?? 0) > (input.rolls?.[id]?.length ?? 0)));
    return { r, pending, unknown: preview.pending };
  };

  const amount = stepper({ value: input.damage, min: 0, max: Infinity, label: sharedText('damageDialog.amountLabel'), live: true,
    onChange: value => { input.damage = value; draw(); } });
  const type = choiceField(sharedText('damageDialog.typeLabel'),
    damageTypeChoice(sharedText('damageDialog.typeLabel'), input.type, value => { input.type = value; draw(); }));
  const recoveryControls = el('div');
  const body = el('div', { class: 'dh-dmg-body dh-roll-options' });
  const preview = el('div', { class: 'dh-dmg-preview' });
  preview.setAttribute('aria-live', 'polite');
  const error = el('div', { class: 'error', role: 'alert' });
  const apply = el('button', { class: 'primary', type: 'button' }, sharedText('dialog.apply')) as HTMLButtonElement;
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  cancel.addEventListener('click', close);

  const meta = (m: AvailableMitigation, withLimits = false): string => {
    const bits: string[] = [];
    const cost = mitigationCostText(m.option.cost ?? {}, c);
    if (cost) bits.push(!m.option.quantity ? cost : m.option.quantityCostSuffix !== undefined ? `${cost}${m.option.quantityCostSuffix}`
      : sharedText('damageDialog.quantityCost', { cost }));
    const armorCost = mitigationCostText(m.option.armorCost ?? {}, c);
    if (armorCost) bits.push(sharedText('damageDialog.armorCost', { cost: armorCost }));
    if (withLimits) bits.push(...limits(m));
    return bits.join(sharedJoin('damageDialog.partsJoin'));
  };
  const limits = (m: AvailableMitigation): string[] => {
    const bits: string[] = [];
    // An automation option's uses are the counters its rule spends (`N/M left`).
    if (m.v2?.source && !m.v2.problem) {
      try {
        for (const use of mitigationUses(mitigationScope(c), m.v2)) bits.push(sharedText('damageDialog.usesLeft', { left: Math.max(0, use.max - use.used), max: use.max }));
      } catch { /* the option's blocker reports the problem */ }
    }
    if (m.option.consumeItem && m.item) bits.push(sharedText('damageDialog.owned', { qty: m.item.qty }));
    return bits;
  };

  function draw(): void {
    const { r, pending, unknown } = previewDamage();
    const free = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
    body.replaceChildren();
    recoveryControls.replaceChildren();
    recoveryControls.hidden = !r.applied.some(m => m.option.recoveryChoice);
    if (r.applied.some(m => m.option.recoveryChoice)) {
      // One selection serves every applied option that offers a recovery (`input.recovery`); a rule declares its options.
      const choice = r.applied.find(m => m.option.choice)?.option.choice ?? v1Recovery();
      const recovery = gameChoice({ label: choice.ariaLabel ?? choice.prompt, options: choice.options.map(option => ({ id: option.id, label: option.label })),
        value: [r.recovery ?? choice.options[0].id], onChange: ([id]) => {
          input.recovery = choice.options.some(option => option.id === id) ? id : choice.options[0].id;
          draw();
        } });
      recoveryControls.append(choiceField(choice.prompt, recovery, 'dh-roll-field'));
    }

    // Base Armor Slot.
    const armorBox = el('input', { type: 'checkbox' }) as HTMLInputElement;
    armorBox.checked = input.armor;
    // Direct damage (a thrown potion's) cannot be reduced by marking Armor Slots.
    const armorWhy = initial?.direct ? sharedText('damageDialog.directDamage')
      : r.armorBlocked ?? (free <= 0 ? sharedText('damageDialog.noFreeArmor') : null);
    armorBox.disabled = !!armorWhy && !input.armor;
    armorBox.addEventListener('change', () => { input.armor = armorBox.checked; draw(); });
    const armorText = el('span', {}, sharedText(r.anyArmor ? 'damageDialog.markArmorSlots' : 'damageDialog.markArmorSlot'),
      el('small', { class: 'muted' }, sharedText('damageDialog.armorHint', { free, slots: c.armorTrack.slots })));
    if (armorWhy) armorText.append(el('small', { class: 'error' }, armorWhy));
    const armorRow = el('div', { class: 'dh-roll-option-row' },
      el('label', { class: 'dh-roll-option' }, armorBox, armorText));
    if (r.anyArmor && input.armor) {
      const count = stepper({ value: r.armorUsed || 1, min: 1, max: Math.max(1, r.armorAllowed), label: sharedText('damageDialog.armorSlotsLabel'),
        onChange: value => { input.armorCount = value; draw(); } });
      armorRow.append(el('div', { class: 'dh-roll-option-control' }, el('span', {}, sharedText('damageDialog.armorSlotsLabel')), count.element));
    }
    body.append(armorRow);

    const choices = options.filter((m) => !m.option.passive);
    const passives = options.filter((m) => m.option.passive);
    if (choices.length) {
      const set = el('fieldset', {}, el('legend', {}, sharedText('damageDialog.mitigationLegend')));
      for (const m of choices) {
        const box = el('input', { type: 'checkbox' }) as HTMLInputElement;
        const staticWhy = mitigationBlocker(c, m, input.type, input.damage);
        box.checked = input.selected.has(m.id);
        box.disabled = !!staticWhy && !box.checked;
        box.addEventListener('change', () => {
          if (box.checked) {
            if (m.option.companionIntercept) for (const other of choices.filter(o => o.option.companionIntercept)) input.selected.delete(other.id);
            input.selected.add(m.id);
          } else input.selected.delete(m.id);
          draw();
        });
        const info = meta(m);
        const parts = optionRowParts(m);
        const text = el('span', {}, el('b', {}, parts.name), el('span', { class: 'muted' }, sharedText('damageDialog.choiceOption', { option: withInfo(mitigationLabel(m.option), info) })));
        const detail = [m.option.description, limits(m).length ? sharedText('damageDialog.limits', { limits: limits(m).join(sharedJoin('damageDialog.partsJoin')) }) : ''].filter(Boolean).join(' ');
        if (detail) text.append(el('small', { class: 'muted' }, detail));
        const faces = r.used[m.id];
        if (box.checked && faces?.length && !m.option.hiddenRoll) text.append(el('small', {}, pending.has(m.id) ? sharedText('damageDialog.rollsOnApply')
          : sharedText('damageDialog.rolled', { faces: faces.join(sharedJoin('damage.facesJoin')) })));
        const why = box.checked ? r.inactive[m.id] : staticWhy;
        if (why) text.append(el('small', { class: 'error' }, why));
        const row = el('div', { class: 'dh-roll-option-row' },
          el('label', { class: 'dh-roll-option' }, box, text));
        if (m.option.quantity && box.checked) {
          const max = Math.max(1, quantityMax(c, m.option));
          const prompt = m.option.quantityPrompt ?? sharedText('damageDialog.quantityPrompt');
          const q = stepper({ value: input.quantities![m.id] ?? 1, min: 1, max, label: prompt,
            onChange: value => { input.quantities![m.id] = value; draw(); } });
          row.append(el('div', { class: 'dh-roll-option-control' }, el('span', {}, prompt), q.element));
        }
        set.append(row);
      }
      body.append(set);
    }
    if (passives.length) {
      const list = el('div', { class: 'dh-dmg-passive' }, el('div', { class: 'muted' }, sharedText('damageDialog.passive.title')));
      for (const m of passives) {
        const on = r.applied.some((a) => a.id === m.id);
        const why = r.inactive[m.id];
        const info = meta(m, true);
        const faces = r.used[m.id];
        list.append(el(
          'div', { class: on ? 'on' : 'muted' },
          passiveLine(on, optionRowParts(m).name, withInfo(mitigationLabel(m.option), info), on && faces?.length && !m.option.hiddenRoll ? faces : undefined,
            on ? undefined : why, pending.has(m.id)),
        ));
      }
      body.append(list);
    }

    // Live preview.
    const severity = severityText(r);
    const extra: string[] = [];
    if (r.armorUsed) {
      const marked = sharedPlural('damageDialog.armorMarked', r.armorMarked, { count: r.armorMarked });
      extra.push(r.armorMarked !== r.armorUsed ? sharedText('damageDialog.armorSaved', { text: marked, saved: r.armorUsed - r.armorMarked }) : marked);
    }
    const cost = mitigationCostText(r.costs, c);
    if (cost) extra.push(sharedText('damageDialog.pay', { cost }));
    if (r.hpBeforeReplace !== r.hp && r.hp === 0) extra.push(sharedText('damageDialog.insteadOf', { hp: r.hpBeforeReplace }));
    preview.replaceChildren(...unknown && input.damage ? [
      // Dice that roll on Apply decide the result: it is not shown before they stopped.
      el('div', { class: 'muted' }, sharedText('damageDialog.preview.pending', { damage: r.input })),
      el('div', { class: 'dh-dmg-hp' }, sharedText('damageDialog.markHpPending')),
    ] : [
      el('div', { class: 'muted' }, !input.damage ? sharedText('damageDialog.preview.empty') : r.damage !== r.input
        ? sharedText('damageDialog.preview.reduced', { damage: r.input, reduced: r.damage, severity }) : sharedText('damageDialog.preview.damage', { damage: r.input, severity })),
      el('div', { class: 'dh-dmg-hp' }, sharedText('damageDialog.markHp', { hp: r.hp })),
      ...(extra.length ? [el('div', { class: 'muted' }, extra.join(sharedJoin('damageDialog.extraJoin')))] : []),
    ]);
    error.textContent = r.error ?? '';
    apply.disabled = busy || !!r.error || input.damage <= 0;
    apply.onclick = async () => {
      if (busy) return;
      busy = true;
      apply.disabled = true;
      let failure: string | undefined;
      try {
        const guard = initial?.guard?.();
        if (guard) { failure = guard; return; }
        const intercept = r.applied.find(m => m.option.companionIntercept);
        if (intercept && !await confirmDialog(intercept.option.interceptConfirm ?? '')) return;
        const currentGuard = initial?.guard?.();
        if (currentGuard) { failure = currentGuard; return; }
        cancel.disabled = true;
        // The dialog gets out of the way while the dice roll and the damage commits; a failure brings it back with the error.
        hideDialog(dialog);
        await applyRolled();
        close();
      } catch (e) { failure = (e as Error).message; }
      finally {
        if (failure !== undefined) showDialog(dialog);
        busy = false;
        cancel.disabled = false;
        // The dialog shows the faces thrown so far; a failure stays shown.
        draw();
        if (failure !== undefined) error.textContent = failure;
      }
    };
  }

  /**
   * Applies the damage with dice thrown physically: first the mitigation dice the resolution rolls (one throw, kept in
   * `input.rolls`, so the dialog shows their faces and a retry uses them), then the dice of the applied damage's consequences
   * (rolled steps, a companion's rescue), whose need depends on the first. A rebase on the host's newer sheet replays both.
   */
  async function applyRolled(): Promise<void> {
    const selected = { ...input, selected: new Set(input.selected), quantities: { ...input.quantities } };
    input.rolls = (await rollPhysically(roll => {
      const rolls = structuredClone(input.rolls ?? {});
      computeDamage(c, options, { ...selected, rolls }, roll);
      return rolls;
    })).value;
    const selectedInput: DamageInput = { ...selected, rolls: structuredClone(input.rolls) };
    const buildDamage = (sheet: CharacterSheet, roll: DiceRoll) => {
      const next = structuredClone(sheet);
      const currentResolved = computeDamage(next, availableMitigations(next), { ...selectedInput, rolls: structuredClone(selectedInput.rolls) }, roll);
      const currentSummary = applyDamage(next, currentResolved, selectedInput.type, roll);
      if (!currentSummary || currentResolved.error) throw new Error(currentResolved.error ?? sharedText('damageDialog.error.failed'));
      return { next, resolved: currentResolved, summary: currentSummary };
    };
    const thrown = await rollPhysically(roll => buildDamage(c, roll), consequenceRolls);
    consequenceRolls = thrown.rolls;
    const replayed = (sheet: CharacterSheet) =>
      buildDamage(sheet, replayRolls(consequenceRolls, () => new Error(sharedText('damageDialog.error.changed'))).roll);
    const built = thrown.value;
    let reportResolved = built.resolved;
    const zoneDamage = built.resolved.applied.some(m => m.option.protectionZone);
    // An automation option that clears Stress is settled by the host as a `clearStress` option is.
    const hostDamage = zoneDamage || built.resolved.applied.some(m => m.option.giveFear || m.option.hiddenRoll || m.option.clearStress
      || m.v2 && mitigationClearsStress(m.v2));
    const toRequest = (sheet: CharacterSheet) => {
      const current = replayed(sheet);
      reportResolved = current.resolved;
      return { sheet: current.next, input: { ...selectedInput, selected: [...selectedInput.selected] },
        result: { armorUsed: current.resolved.armorUsed, armorMarked: current.resolved.armorMarked, hp: current.resolved.hp,
          hpBeforeReplace: current.resolved.hpBeforeReplace, final: current.resolved.final,
          applied: current.resolved.applied.map(m => ({ key: m.key, id: m.option.id })) }, report: current.summary };
    };
    if (commit && hostDamage) await commit(toRequest(c), sheet => toRequest(sheet));
    else if (zoneDamage) throw new Error(sharedText('damageDialog.error.hostZone'));
    else if (built.resolved.applied.some(m => m.option.giveFear)) throw new Error(sharedText('damageDialog.error.hostFear'));
    else { Object.assign(c, built.next); onDone(built.summary, built.resolved.negated ? 0 : built.resolved.final, built.resolved.damage > 0 && !built.resolved.negated); }
    for (const m of reportResolved.applied.filter(m => m.option.reportRoll))
      reportRoll?.(m.option.label, (reportResolved.used[m.id] ?? []).reduce((sum, value) => sum + value, 0));
  }

  const d = previewDamage().r;
  dialog = openDialog({ class: 'dh dh-rolldlg dh-damage-dlg dh-option-rolldlg', title: sharedText('damageDialog.title'), heading: 'h4',
    owner: host.ownerDocument, cancel, primary: apply, actions: [cancel, apply], body: [
    el('div', { class: 'muted' }, sharedText('damageDialog.thresholds', { major: d.major, severe: d.severe, massive: d.severe * 2 })),
    stepperField(sharedText('damageDialog.amountLabel'), amount),
    type,
    recoveryControls,
    body,
    preview,
    error,
  ] });
  draw();
  amount.focus();
}

/** `text` with the option's cost and limits `info` in parentheses, when it has any. */
function withInfo(text: string, info: string): string {
  return info ? sharedText('damageDialog.withInfo', { text, info }) : text;
}

/** A passive option's line: applied or not, with the dice it rolled or the reason it does not apply. */
function passiveLine(on: boolean, name: string, option: string, faces: number[] | undefined, reason: string | null | undefined, pending = false): string {
  let line = sharedText(on ? 'damageDialog.passive.applied' : 'damageDialog.passive.notApplied', { name, option });
  if (faces) line = pending ? sharedText('damageDialog.passive.rollsOnApply', { text: line })
    : sharedText('damageDialog.passive.rolled', { text: line, faces: faces.join(sharedJoin('damage.facesJoin')) });
  if (reason) line = sharedText('damageDialog.passive.reason', { text: line, reason });
  return line;
}

/** A mitigation option's text: its required `texts.option`. */
function mitigationLabel(option: { id?: string; label: string; texts?: { option?: string } }): string {
  if (!option.texts?.option) throw new Error(`Mitigation option "${option.id ?? option.label}" has no texts.option`);
  return formatText(option.texts.option, { label: option.label });
}
