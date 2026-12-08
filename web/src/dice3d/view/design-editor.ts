/**
 * The "My dice" editor of the Settings window: a wide live preview stage (click a die to edit it), the slot being edited
 * (Hope die, Fear die, Other dice), and below it two boxes side by side: "Look" (presets and generated body textures) and
 * "Colours and finish" (body, number, pattern and edge colours, the finish, the number font, the texture's strength and
 * variation, and Randomise). Every change is reported as a new `DiceDesigns` object.
 */
import { el } from '../../core/dom';
import { MAX_TEXTURE_SEED, type DiceDesigns, type DieDesign, type DieRole } from '../types';
import { DesignPreview } from './design-preview';
import { NUMBER_FONTS, fontStyle, loadFont } from './fonts';
import {
  FINISHES, MIN_NUMBER_CONTRAST, PRESETS, SLOTS, TEXTURES, applyPreset, defaultEdge, isPreset, numberContrast, patchDesign,
  randomDesign, type Preset,
} from './look';
import { hexRgb, patternColour, textureColour } from './texture';
import type { Vec3 } from '../geometry';

export interface DesignEditor { readonly element: HTMLElement; setDesigns(designs: DiceDesigns): void; dispose(): void }

let editorCount = 0;

function pressButton(label: string, onClick: () => void, props: { title?: string; ariaLabel?: string; className?: string } = {}): HTMLButtonElement {
  const button = el('button', { type: 'button', ...props.title && { title: props.title } }, label);
  if (props.ariaLabel) button.setAttribute('aria-label', props.ariaLabel);
  if (props.className) button.className = props.className;
  button.setAttribute('aria-pressed', 'false');
  button.addEventListener('click', onClick);
  return button;
}

function group(cls: string, label: string, children: HTMLElement[]): HTMLElement {
  const g = el('div', { class: cls }, ...children);
  g.setAttribute('role', 'group');
  g.setAttribute('aria-label', label);
  return g;
}

/** A small swatch of a design's body: its texture seen on a flat cut through the die, or its solid colour. */
function paintSwatch(canvas: HTMLCanvasElement, design: DieDesign): void {
  const ctx = canvas.getContext?.('2d');
  if (!ctx) return;
  const n = canvas.width;
  if (!design.texture) { ctx.fillStyle = design.body; ctx.fillRect(0, 0, n, n); return; }
  const image = ctx.createImageData(n, n);
  const body = hexRgb(design.body), pattern = hexRgb(patternColour(design));
  const strength = design.strength ?? 1;
  for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) {
    const p: Vec3 = [(i / n) * 1.6 - 0.8, 0.8 - (j / n) * 1.6, 0.35];
    const c = textureColour(design.texture, p, body, pattern, design.seed ?? 0);
    const k = (j * n + i) * 4;
    for (let ch = 0; ch < 3; ch++) image.data[k + ch] = body[ch] + (c[ch] - body[ch]) * strength;
    image.data[k + 3] = 255;
  }
  ctx.putImageData(image, 0, 0);
}

function swatch(size: number): HTMLCanvasElement {
  const canvas = el('canvas', { class: 'dice-swatch' });
  canvas.width = canvas.height = size;
  return canvas;
}

export function createDesignEditor(opts: { designs: DiceDesigns; onChange(designs: DiceDesigns): void }): DesignEditor {
  let designs = opts.designs;
  let slot: DieRole = 'hope';
  const id = `dice-design-${++editorCount}`;
  const canvas = el('canvas', { class: 'dice-design-preview' });
  canvas.setAttribute('role', 'img');
  canvas.setAttribute('aria-label', 'Preview of your Hope die, Fear die and other dice');
  const preview = new DesignPreview(canvas);
  const current = () => designs[slot];
  // The font buttons are written in their fonts, so every number font loads with the editor.
  for (const f of NUMBER_FONTS) void loadFont(f.font);

  /** `draft`: a control is being dragged; the preview draws the edited die with small textures until the change commits. */
  const change = (next: DiceDesigns, draft = false) => {
    designs = next;
    sync(draft);
    opts.onChange(designs);
  };
  const patch = (fields: Partial<DieDesign>, draft = false) => change({ ...designs, [slot]: patchDesign(current(), fields) }, draft);

  // Colour pickers and the strength slider send a stream of input events while dragged: they are applied at most once per
  // frame as drafts, and once more in full when the control reports the final value (its change event).
  let dragFrame = 0;
  let dragging = false;
  const dragged = (input: HTMLInputElement, fields: () => Partial<DieDesign>) => {
    input.addEventListener('input', () => {
      dragging = true;
      if (dragFrame) return;
      dragFrame = requestAnimationFrame(() => { dragFrame = 0; patch(fields(), true); });
    });
    input.addEventListener('change', () => {
      cancelAnimationFrame(dragFrame);
      dragFrame = 0;
      dragging = false;
      patch(fields());
    });
  };
  const select = (next: DieRole) => { slot = next; sync(); };

  // The stage: the three dice, each with its name under it; clicking a die (or its name) edits it.
  const stageLabels = SLOTS.map(s => {
    const label = el('button', { type: 'button', class: 'dice-stage-label', tabIndex: -1 }, s.label);
    label.addEventListener('click', () => select(s.slot));
    return { value: s.slot, label };
  });
  canvas.addEventListener('click', event => {
    const width = canvas.clientWidth || 1;
    select(SLOTS[Math.max(0, Math.min(2, Math.floor((event.offsetX / width) * 3)))].slot);
  });
  const stage = el('div', { class: 'dice-design-stage' }, canvas, el('div', { class: 'dice-stage-labels' }, ...stageLabels.map(s => s.label)));

  const slotButtons = SLOTS.map(s => ({ value: s.slot, button: pressButton(s.label, () => select(s.slot)) }));

  const presetButtons = PRESETS.map(p => {
    const button = pressButton('', () => change(applyPreset(designs, slot, p)), { title: p.name, ariaLabel: `${p.name} preset`, className: 'dice-preset' });
    const face = swatch(26);
    paintSwatch(face, p);
    button.append(el('span', { class: 'dice-preset-chip', style: `color:${p.ink}` }, face, el('b', {}, '12')), el('span', {}, p.name));
    return { preset: p as Preset, button };
  });

  const textureButtons = TEXTURES.map(t => {
    const face = swatch(30);
    const button = pressButton('', () => patch({ texture: t.texture, ...!t.texture && { strength: undefined, seed: undefined } }),
      { ariaLabel: `${t.label} texture`, title: t.label, className: 'dice-texture' });
    button.append(face, el('span', {}, t.label));
    return { value: t.texture, button, face };
  });

  const colour = (key: 'body' | 'ink' | 'edge' | 'pattern', label: string) => {
    const input = el('input', { type: 'color', id: `${id}-${key}` });
    dragged(input, () => ({ [key]: input.value }));
    return { input, label: el('label', { class: 'dice-design-colour', htmlFor: input.id }, el('span', {}, label), input) };
  };
  const body = colour('body', 'Body');
  const ink = colour('ink', 'Numbers');
  const pattern = colour('pattern', 'Pattern');
  const edge = colour('edge', 'Edges');
  // Without an edge colour the edges are a dark line; "Default" goes back to it.
  const edgeDefault = el('button', { type: 'button', class: 'dice-design-edge-default', title: 'Plain dark edges' }, 'Default');
  edgeDefault.addEventListener('click', () => patch({ edge: undefined }));
  const finishButtons = FINISHES.map(f => ({ value: f.finish, button: pressButton(f.label, () => patch({ finish: f.finish })) }));
  const fontButtons = NUMBER_FONTS.map(f => {
    const button = pressButton(f.label, () => { void loadFont(f.font); patch({ font: f.font }); }, { title: `${f.label} numbers` });
    const style = fontStyle(f.font);
    button.style.fontFamily = style.family;
    button.style.fontWeight = String(style.weight);
    button.style.fontSize = `${Math.round(14 * style.scale)}px`;
    return { value: f.font, button };
  });
  const contrastWarning = el('p', { class: 'tool-hint dice-design-warning hidden' },
    'The numbers are hard to read on this die. Pick a lighter or darker number colour.');

  const strength = el('input', { type: 'range', min: '0.1', max: '1', step: '0.05', title: 'Pattern strength' });
  strength.setAttribute('aria-label', 'Pattern strength');
  dragged(strength, () => ({ strength: Number(strength.value) }));
  const newPattern = el('button', { type: 'button', title: 'Another variation of this texture' }, 'New pattern');
  newPattern.addEventListener('click', () => patch({ seed: ((current().seed ?? 0) + 1 + Math.floor(Math.random() * 997)) % (MAX_TEXTURE_SEED + 1) }));
  const randomise = el('button', { type: 'button', class: 'dice-design-randomise', title: 'A random design that reads well' }, 'Randomise');
  randomise.addEventListener('click', () => change({ ...designs, [slot]: randomDesign(current()) }));

  const look = el('section', { class: 'dice-design-box' },
    el('h5', {}, 'Look'),
    group('dice-design-presets', 'Presets', presetButtons.map(p => p.button)),
    el('p', { class: 'dice-design-sub' }, 'Texture'),
    group('dice-design-textures', 'Texture', textureButtons.map(t => t.button)));
  const patternRow = el('div', { class: 'dice-design-pattern' },
    el('label', { class: 'dice-design-strength' }, el('span', {}, 'Strength'), strength), newPattern);
  const colours = el('section', { class: 'dice-design-box' },
    el('h5', {}, 'Colours and finish'),
    el('div', { class: 'dice-design-colours' }, body.label, ink.label, pattern.label,
      el('div', { class: 'dice-design-edge' }, edge.label, edgeDefault)),
    contrastWarning,
    group('dice-design-seg', 'Finish', finishButtons.map(f => f.button)),
    el('p', { class: 'dice-design-sub' }, 'Numbers'),
    group('dice-design-fonts', 'Number font', fontButtons.map(f => f.button)),
    el('p', { class: 'dice-design-sub' }, 'Pattern'),
    patternRow,
    randomise);

  const element = el('div', { class: 'dice-design-editor' },
    stage,
    group('dice-design-seg', 'Die to design', slotButtons.map(s => s.button)),
    el('div', { class: 'dice-design-columns' }, look, colours),
    el('p', { class: 'tool-hint' }, 'Everyone sees your dice in your design. Other dice covers d4 to d20 and damage dice. Click a die to edit it.'));

  let swatchKey = '';
  function sync(draft = false): void {
    const design = current();
    for (const s of slotButtons) s.button.setAttribute('aria-pressed', String(s.value === slot));
    for (const s of stageLabels) s.label.classList.toggle('selected', s.value === slot);
    for (const f of finishButtons) f.button.setAttribute('aria-pressed', String(f.value === design.finish));
    for (const f of fontButtons) f.button.setAttribute('aria-pressed', String(f.value === design.font));
    for (const p of presetButtons) p.button.setAttribute('aria-pressed', String(isPreset(design, p.preset)));
    for (const t of textureButtons) t.button.setAttribute('aria-pressed', String(t.value === design.texture));
    // The texture swatches show the edited die's colours; repainted only when those change.
    const key = [design.body, patternColour(design), design.seed ?? 0].join('|');
    if (key !== swatchKey && !draft) {
      swatchKey = key;
      for (const t of textureButtons) paintSwatch(t.face, patchDesign(design, { texture: t.value, strength: undefined }));
    }
    const setColour = (input: HTMLInputElement, value: string) => { if (input.value !== value.toLowerCase()) input.value = value; };
    setColour(body.input, design.body);
    setColour(ink.input, design.ink);
    setColour(pattern.input, patternColour(design));
    setColour(edge.input, design.edge ?? defaultEdge(design));
    edgeDefault.disabled = !design.edge;
    const textured = !!design.texture;
    pattern.input.disabled = strength.disabled = newPattern.disabled = !textured;
    pattern.label.classList.toggle('disabled', !textured);
    patternRow.classList.toggle('disabled', !textured);
    if (!dragging) strength.value = String(design.strength ?? 1);
    contrastWarning.classList.toggle('hidden', numberContrast(design) >= MIN_NUMBER_CONTRAST);
    preview.show(designs, slot, draft);
  }
  sync();

  return {
    element,
    setDesigns(next) { designs = next; sync(); },
    dispose() { cancelAnimationFrame(dragFrame); preview.dispose(); },
  };
}
