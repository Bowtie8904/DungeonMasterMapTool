/**
 * The "My dice" editor of the settings panel: a live preview, the slot being edited (Hope die, Fear die, Other dice),
 * presets, the body, number and edge colours and the finish. Every change is reported as a new `DiceDesigns` object.
 */
import { el } from '../../core/dom';
import type { DiceDesigns, DieRole } from '../types';
import { DesignPreview } from './design-preview';
import { FINISHES, PRESETS, SLOTS, applyPreset, defaultEdge, isPreset, withDesign } from './look';

export interface DesignEditor { readonly element: HTMLElement; setDesigns(designs: DiceDesigns): void; dispose(): void }

let editorCount = 0;

function pressButton(label: string, onClick: () => void, props: { title?: string; ariaLabel?: string } = {}): HTMLButtonElement {
  const button = el('button', { type: 'button', ...props.title && { title: props.title } }, label);
  if (props.ariaLabel) button.setAttribute('aria-label', props.ariaLabel);
  button.setAttribute('aria-pressed', 'false');
  button.addEventListener('click', onClick);
  return button;
}

export function createDesignEditor(opts: { designs: DiceDesigns; onChange(designs: DiceDesigns): void }): DesignEditor {
  let designs = opts.designs;
  let slot: DieRole = 'hope';
  const id = `dice-design-${++editorCount}`;
  const canvas = el('canvas', { class: 'dice-design-preview' });
  canvas.setAttribute('role', 'img');
  canvas.setAttribute('aria-label', 'Preview of your Hope die, Fear die and other dice');
  const preview = new DesignPreview(canvas);

  const change = (next: DiceDesigns) => {
    designs = next;
    sync();
    opts.onChange(designs);
  };

  const slotButtons = SLOTS.map(s => ({ value: s.slot, button: pressButton(s.label, () => { slot = s.slot; sync(); }) }));
  const presetButtons = PRESETS.map(p => {
    const button = pressButton('', () => change(applyPreset(designs, slot, p)), { title: p.name, ariaLabel: `${p.name} preset` });
    button.className = 'dice-preset';
    button.append(el('b', { style: `background:${p.body};color:${p.ink}` }, '12'), el('span', {}, p.name));
    return { preset: p, button };
  });
  const colour = (key: 'body' | 'ink' | 'edge', label: string) => {
    const input = el('input', { type: 'color', id: `${id}-${key}` });
    input.addEventListener('input', () => change(withDesign(designs, slot, { [key]: input.value })));
    return { input, label: el('label', { class: 'dice-design-colour', htmlFor: input.id }, el('span', {}, label), input) };
  };
  const body = colour('body', 'Body');
  const ink = colour('ink', 'Numbers');
  const edge = colour('edge', 'Edges');
  // Without an edge colour the edges are a dark line; "Default" goes back to it.
  const edgeDefault = el('button', { type: 'button', class: 'dice-design-edge-default', title: 'Plain dark edges' }, 'Default');
  edgeDefault.addEventListener('click', () => {
    const { edge: _chosen, ...plain } = designs[slot];
    change({ ...designs, [slot]: plain });
  });
  const finishButtons = FINISHES.map(f => ({
    value: f.finish, button: pressButton(f.label, () => change(withDesign(designs, slot, { finish: f.finish }))) }));

  const group = (cls: string, label: string, buttons: HTMLButtonElement[]) => {
    const g = el('div', { class: cls }, ...buttons);
    g.setAttribute('role', 'group');
    g.setAttribute('aria-label', label);
    return g;
  };
  const element = el('div', { class: 'dice-design-editor' },
    canvas,
    group('dice-design-seg', 'Die to design', slotButtons.map(s => s.button)),
    group('dice-design-presets', 'Presets', presetButtons.map(p => p.button)),
    el('div', { class: 'dice-design-colours' }, body.label, ink.label, el('div', { class: 'dice-design-edge' }, edge.label, edgeDefault)),
    group('dice-design-seg', 'Finish', finishButtons.map(f => f.button)),
    el('p', { class: 'tool-hint' }, 'Everyone sees your dice in your design. Other dice covers d4 to d20 and damage dice.'));

  function sync(): void {
    const design = designs[slot];
    for (const s of slotButtons) s.button.setAttribute('aria-pressed', String(s.value === slot));
    for (const f of finishButtons) f.button.setAttribute('aria-pressed', String(f.value === design.finish));
    for (const p of presetButtons) p.button.setAttribute('aria-pressed', String(isPreset(design, p.preset)));
    if (body.input.value !== design.body.toLowerCase()) body.input.value = design.body;
    if (ink.input.value !== design.ink.toLowerCase()) ink.input.value = design.ink;
    const shownEdge = (design.edge ?? defaultEdge(design)).toLowerCase();
    if (edge.input.value !== shownEdge) edge.input.value = shownEdge;
    edgeDefault.disabled = !design.edge;
    preview.show(designs, slot);
  }
  sync();

  return {
    element,
    setDesigns(next) { designs = next; sync(); },
    dispose() { preview.dispose(); },
  };
}
