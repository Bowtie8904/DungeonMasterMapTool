import { formatText } from '../core/util/text-template';
import { sharedJoin, sharedPlural, sharedText } from './text-catalog';
import { el } from '../core/dom';
import { confirmDialog } from '../dialogs';
import type { CharacterSheet } from './data';
import type { FeatureRequest } from '../api';
import { optionRowParts } from './engine';
import {
  AvailableMitigation, DamageInput, DamageType, severityText, applyDamage, availableMitigations, computeDamage, mitigationBlocker, mitigationCostText, quantityMax,
} from './damage';
import { mitigationClearsStress, mitigationScope, mitigationUses } from './damage-mitigation';
import { isKey } from '../keys';

/** The default recovery control (Hope or Stress) of a `recoveryChoice` option; a rule's `choose` declares its own. */
const v1Recovery = () => ({ prompt: sharedText('damageDialog.v1Recovery.prompt'), ariaLabel: sharedText('damageDialog.v1Recovery.ariaLabel'),
  options: [{ id: 'hope', label: sharedText('damageDialog.v1Recovery.hope') }, { id: 'stress', label: sharedText('damageDialog.v1Recovery.stress') }] });

/** Incoming-damage dialog: enter damage, pick mitigation, preview the HP to mark, then apply. */
export function openDamageDialog(host: HTMLElement, c: CharacterSheet, onDone: (summary: string, severity: number, incomingDamage: boolean) => void, initial?: { damage: number; type: DamageType; excludeCompanionIntercept?: boolean; guard?: () => string | null },
  commit?: (damage: NonNullable<FeatureRequest['incomingDamage']>, rebase?: (sheet: CharacterSheet) => NonNullable<FeatureRequest['incomingDamage']>) => Promise<void>,
  reportRoll?: (label: string, value: number) => void): void {
  const options = availableMitigations(c).filter(m => !initial?.excludeCompanionIntercept || !m.option.companionIntercept);
  const input: DamageInput = {
    damage: initial?.damage ?? 0, type: initial?.type ?? 'physical', armor: false, armorCount: 1, selected: new Set(options.filter((m) => m.option.defaultOn).map((m) => m.id)),
    quantities: {}, rolls: {},
  };
  const backdrop = el('div', { class: 'dh dh-rolldlg-backdrop' });
  const dialog = el('div', { class: 'dh-rolldlg dh-damage-dlg dh-option-rolldlg', role: 'dialog' });
  dialog.setAttribute('aria-label', sharedText('damageDialog.title'));
  const close = () => { backdrop.remove(); document.removeEventListener('keydown', onKey); };
  const onKey = (e: KeyboardEvent) => { if (isKey(e, 'Escape')) close(); };

  const amount = el('input', { type: 'number', min: '0', step: '1', value: initial ? String(initial.damage) : '' }) as HTMLInputElement;
  amount.addEventListener('input', () => { input.damage = Math.max(0, Math.floor(Number(amount.value) || 0)); draw(); });
  const typeButtons = (['physical', 'magic'] as DamageType[]).map((t) => {
    const b = el('button', { type: 'button', class: 'dh-adv-btn norm' }, sharedText(t === 'physical' ? 'damageDialog.type.physical' : 'damageDialog.type.magic'));
    b.addEventListener('click', () => { input.type = t; draw(); });
    return [t, b] as const;
  });
  const typeRow = el('div', { class: 'dh-dmg-type' }, ...typeButtons.map(([, b]) => b));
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
    for (const [t, b] of typeButtons) b.classList.toggle('on', input.type === t);
    const r = computeDamage(c, options, input);
    const free = Math.max(0, c.armorTrack.slots - c.armorTrack.on);
    body.replaceChildren();
    recoveryControls.replaceChildren();
    recoveryControls.hidden = !r.applied.some(m => m.option.recoveryChoice);
    if (r.applied.some(m => m.option.recoveryChoice)) {
      // One selection serves every applied option that offers a recovery (`input.recovery`); a rule declares its options.
      const choice = r.applied.find(m => m.option.choice)?.option.choice ?? v1Recovery();
      const recovery = el('select', { ariaLabel: choice.ariaLabel ?? choice.prompt },
        ...choice.options.map(option => el('option', { value: option.id }, option.label)));
      recovery.value = r.recovery ?? choice.options[0].id;
      recovery.addEventListener('change', () => {
        input.recovery = choice.options.some(option => option.id === recovery.value) ? recovery.value : choice.options[0].id;
        draw();
      });
      recoveryControls.append(el('label', { class: 'dh-roll-field' }, choice.prompt, recovery));
    }

    // Base Armor Slot.
    const armorBox = el('input', { type: 'checkbox' }) as HTMLInputElement;
    armorBox.checked = input.armor;
    const armorWhy = r.armorBlocked ?? (free <= 0 ? sharedText('damageDialog.noFreeArmor') : null);
    armorBox.disabled = !!armorWhy && !input.armor;
    armorBox.addEventListener('change', () => { input.armor = armorBox.checked; draw(); });
    const armorText = el('span', {}, sharedText(r.anyArmor ? 'damageDialog.markArmorSlots' : 'damageDialog.markArmorSlot'),
      el('small', { class: 'muted' }, sharedText('damageDialog.armorHint', { free, slots: c.armorTrack.slots })));
    if (armorWhy) armorText.append(el('small', { class: 'error' }, armorWhy));
    const armorRow = el('div', { class: 'dh-roll-option-row' },
      el('label', { class: 'dh-roll-option' }, armorBox, armorText));
    if (r.anyArmor && input.armor) {
      const count = el('input', { type: 'number', min: '1', max: String(Math.max(1, r.armorAllowed)), value: String(r.armorUsed || 1) }) as HTMLInputElement;
      count.addEventListener('change', () => { input.armorCount = Math.max(1, Math.floor(Number(count.value) || 1)); draw(); });
      armorRow.append(el('label', { class: 'dh-roll-option-control' }, el('span', {}, sharedText('damageDialog.armorSlotsLabel')), count));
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
        if (box.checked && faces?.length && !m.option.hiddenRoll) text.append(el('small', {}, sharedText('damageDialog.rolled', { faces: faces.join(sharedJoin('damage.facesJoin')) })));
        const why = box.checked ? r.inactive[m.id] : staticWhy;
        if (why) text.append(el('small', { class: 'error' }, why));
        const row = el('div', { class: 'dh-roll-option-row' },
          el('label', { class: 'dh-roll-option' }, box, text));
        if (m.option.quantity && box.checked) {
          const max = Math.max(1, quantityMax(c, m.option));
          const q = el('input', { type: 'number', min: '1', max: String(max), value: String(input.quantities![m.id] ?? 1) }) as HTMLInputElement;
          const prompt = m.option.quantityPrompt ?? sharedText('damageDialog.quantityPrompt');
          q.title = prompt;
          q.addEventListener('change', () => { input.quantities![m.id] = Math.min(max, Math.max(1, Math.floor(Number(q.value) || 1))); draw(); });
          row.append(el('label', { class: 'dh-roll-option-control' }, el('span', {}, prompt), q));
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
            on ? undefined : why),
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
    preview.replaceChildren(
      el('div', { class: 'muted' }, !input.damage ? sharedText('damageDialog.preview.empty') : r.damage !== r.input
        ? sharedText('damageDialog.preview.reduced', { damage: r.input, reduced: r.damage, severity }) : sharedText('damageDialog.preview.damage', { damage: r.input, severity })),
      el('div', { class: 'dh-dmg-hp' }, sharedText('damageDialog.markHp', { hp: r.hp })),
      ...(extra.length ? [el('div', { class: 'muted' }, extra.join(sharedJoin('damageDialog.extraJoin')))] : []),
    );
    error.textContent = r.error ?? '';
    apply.disabled = !!r.error || input.damage <= 0;
    apply.onclick = async () => {
      const guard = initial?.guard?.();
      if (guard) { error.textContent = guard; return; }
      const intercept = r.applied.find(m => m.option.companionIntercept);
      if (intercept && !await confirmDialog(intercept.option.interceptConfirm ?? '')) return;
      const currentGuard = initial?.guard?.();
      if (currentGuard) { error.textContent = currentGuard; return; }
      apply.disabled = cancel.disabled = true;
      try {
        const selectedInput: DamageInput = { ...input, selected: new Set(input.selected),
          quantities: { ...input.quantities }, rolls: { ...input.rolls } };
        const buildDamage = (sheet: CharacterSheet) => {
          const next = structuredClone(sheet);
          const currentResolved = computeDamage(next, availableMitigations(next), selectedInput);
          const currentSummary = applyDamage(next, currentResolved, selectedInput.type);
          if (!currentSummary || currentResolved.error) throw new Error(currentResolved.error ?? sharedText('damageDialog.error.failed'));
          return { next, resolved: currentResolved, summary: currentSummary };
        };
        const built = buildDamage(c);
        let reportResolved = built.resolved;
        const zoneDamage = built.resolved.applied.some(m => m.option.protectionZone);
        // An automation option that clears Stress is settled by the host as a `clearStress` option is.
        const hostDamage = zoneDamage || built.resolved.applied.some(m => m.option.giveFear || m.option.hiddenRoll || m.option.clearStress
          || m.v2 && mitigationClearsStress(m.v2));
        const toRequest = (sheet: CharacterSheet) => {
          const current = buildDamage(sheet);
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
        close();
      } catch (e) { error.textContent = (e as Error).message; }
      finally { apply.disabled = cancel.disabled = false; }
    };
  }

  const d = computeDamage(c, options, input);
  dialog.append(
    el('h4', {}, sharedText('damageDialog.title')),
    el('div', { class: 'muted' }, sharedText('damageDialog.thresholds', { major: d.major, severe: d.severe, massive: d.severe * 2 })),
    el('label', {}, sharedText('damageDialog.amountLabel'), amount),
    typeRow,
    recoveryControls,
    body,
    preview,
    error,
    el('div', { class: 'acts' }, cancel, apply),
  );
  backdrop.append(dialog);
  backdrop.addEventListener('click', (e) => { if (e.target === backdrop) close(); });
  document.addEventListener('keydown', onKey);
  host.append(backdrop);
  draw();
  amount.focus();
}

/** `text` with the option's cost and limits `info` in parentheses, when it has any. */
function withInfo(text: string, info: string): string {
  return info ? sharedText('damageDialog.withInfo', { text, info }) : text;
}

/** A passive option's line: applied or not, with the dice it rolled or the reason it does not apply. */
function passiveLine(on: boolean, name: string, option: string, faces: number[] | undefined, reason: string | null | undefined): string {
  let line = sharedText(on ? 'damageDialog.passive.applied' : 'damageDialog.passive.notApplied', { name, option });
  if (faces) line = sharedText('damageDialog.passive.rolled', { text: line, faces: faces.join(sharedJoin('damage.facesJoin')) });
  if (reason) line = sharedText('damageDialog.passive.reason', { text: line, reason });
  return line;
}

/** A mitigation option's text: its required `texts.option`. */
function mitigationLabel(option: { id?: string; label: string; texts?: { option?: string } }): string {
  if (!option.texts?.option) throw new Error(`Mitigation option "${option.id ?? option.label}" has no texts.option`);
  return formatText(option.texts.option, { label: option.label });
}
