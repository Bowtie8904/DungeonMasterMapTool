// Edit mode and its controls: the switch, text and number fields that write only in edit mode, the track slot editor,
// and the read-only state of a sheet the player cannot change.
import { el } from '../../core/dom';
import { setTrackSlots } from '../engine';
import type { SheetCtx } from './context';

export function editSwitch(ctx: SheetCtx): HTMLElement {
  const { opts } = ctx;
  const button = el('button', { type: 'button', class: 'sheet-edit-switch', role: 'switch', disabled: opts.readOnly?.() === true, ariaLabel: 'Edit mode' },
    el('span', { class: 'switch-track', ariaHidden: 'true' }, el('span', { class: 'switch-thumb' })),
    el('span', {}, ctx.canEdit() ? 'On' : 'Off'));
  button.setAttribute('aria-checked', String(ctx.canEdit()));
  button.addEventListener('click', () => {
    if (opts.readOnly?.()) return;
    ctx.state.editMode = !ctx.state.editMode;
    ctx.render(false);
  });
  return el('div', { class: 'sheet-edit-control' }, el('span', { class: ctx.canEdit() ? 'sheet-edit-label' : 'sheet-edit-label muted' }, 'Edit mode'), button);
}

export function textEdit(ctx: SheetCtx, label: string, value: string, set: (value: string) => void, commitOnBlur = false): HTMLInputElement {
  const { opts } = ctx;
  const input = el('input', { type: 'text', value, ariaLabel: label, readOnly: !ctx.canEdit() });
  let committed = value;
  input.addEventListener(commitOnBlur ? 'blur' : 'input', () => {
    if (!ctx.canEdit() || commitOnBlur && input.value === committed) return;
    set(input.value);
    committed = input.value;
    if (commitOnBlur) opts.onChange?.();
  });
  return input;
}

export function numberEdit(ctx: SheetCtx, label: string, value: number, set: (value: number) => void, limit?: number): HTMLInputElement {
  const input = el('input', { type: 'number', ...(limit === undefined ? {} : { min: String(-limit), max: String(limit) }), step: '1', value: String(value), ariaLabel: label });
  input.addEventListener('click', event => event.stopPropagation());
  input.addEventListener('change', () => {
    if (!ctx.canEdit()) return;
    if (!Number.isSafeInteger(input.valueAsNumber) || limit !== undefined && Math.abs(input.valueAsNumber) > limit) {
      input.setCustomValidity(limit === undefined ? 'Enter a whole number.' : `Enter a whole number from -${limit} to +${limit}.`);
      input.reportValidity();
      return;
    }
    input.setCustomValidity('');
    set(input.valueAsNumber);
    ctx.render();
  });
  return input;
}

export function slotEditor(ctx: SheetCtx, kind: 'hp' | 'stress' | 'armor'): ((slots: number) => void) | undefined {
  const { c } = ctx;
  return ctx.canEdit() ? slots => {
    if (!ctx.canEdit()) return;
    setTrackSlots(c, kind, slots);
    ctx.render();
  } : undefined;
}

export function applyReadOnlyControls(ctx: SheetCtx): void {
  ctx.root.querySelectorAll<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement | HTMLButtonElement>('input, textarea, select, button').forEach(control => {
    if (control.matches('.tabs [role="tab"], .loot-description-toggle, .card-view-switch button, .feature-search')) return;
    if (control instanceof HTMLInputElement && ['text', 'number', 'search'].includes(control.type) || control instanceof HTMLTextAreaElement)
      control.readOnly = true;
    else control.disabled = true;
  });
  ctx.root.querySelectorAll<HTMLElement>('[draggable="true"]').forEach(node => { node.draggable = false; });
}
