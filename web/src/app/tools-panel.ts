import { el } from '../core/dom';
import { iconButton } from '../icons';
import type { EffectTexture, Overlay } from '../protocol';
import type { MapView } from '../map/map-view';
import type { Store } from '../store';
import type { DrawMode } from '../tools';

type ToolId = 'navigate' | 'ping' | 'ink' | 'effects' | 'measure';
type DrawingCategory = 'ink' | 'effects';

/** What the map tools need from the App shell. */
export interface ToolsPanelHost {
  readonly view: MapView;
  readonly store: Store;
  /** The player's unconfirmed edit of a drawing, whose colour the picker shows. */
  readonly drawings: { pendingShape(id: string): Overlay | undefined };
}

const FLYOUT_TOOLS: readonly string[] = ['ink', 'effects', 'measure'];

/**
 * The left tool rail and its flyout: navigate, ping, ink and effect drawing with their style controls, the measuring
 * tools, and the selection controls. The colour pickers start with the account colour and keep the player's own choice.
 */
export class ToolsPanel {
  readonly toolButtons = new Map<string, HTMLButtonElement>();
  readonly flyout = el('aside', { class: 'tool-flyout hidden', id: 'tool-flyout' });
  private drawingOptions = el('div', { class: 'tool-options' });
  private measuringOptions = el('div', { class: 'tool-options hidden' });
  private distanceRulerButton?: HTMLButtonElement;
  private toolTitle = el('h2', {}, 'Drawing');
  private textureSelect = el('select', { id: 'effect-texture' });
  private colorInput = el('input', { type: 'color', id: 'drawing-color', value: '#55aa33' });
  private drawingColor = '#55aa33';
  private measureColorInput = el('input', { type: 'color', id: 'measurement-color', value: '#80d8ff', title: 'Color for new measurements' });
  private accountColorKey = '';
  private colorEditing = false;
  private colorSelection: string | null = null;
  private colorTimer: number | null = null;
  private lastColorSent = -Infinity;
  private sizeInput = el('input', { type: 'range', id: 'drawing-size', min: '0.1', max: '20', step: '0.1', value: '2' });
  private alphaInput = el('input', { type: 'range', id: 'drawing-opacity', min: '0', max: '1', step: '0.05', value: '1' });
  private borderInput = el('input', { type: 'checkbox' });
  private emitsInput = el('input', { type: 'checkbox' });
  private aboveInput = el('input', { type: 'checkbox', checked: true });
  private lastInkMode: DrawMode = 'pen';
  private lastEffectMode: DrawMode = 'brush';
  private selectionHint = el('p', { class: 'tool-hint' }, 'Select controlled tokens, drawings or measurements by clicking or dragging a box.');
  private deleteButton = iconButton('delete', 'Delete selected drawing or measurement', () => this.host.view.deleteSelection());

  constructor(private readonly host: ToolsPanelHost) {}

  /** The rail with the Quick Access star, the selection controls and the effects overlay below it. */
  build(quickAccessButton: HTMLButtonElement, effectsEl: HTMLElement): HTMLElement {
    const rail = el('nav', { class: 'tool-rail' });
    rail.setAttribute('aria-label', 'Map tools');
    for (const [id, label] of [['navigate', 'Navigate / select'], ['ping', 'Ping (P)'], ['ink', 'Ink'],
      ['effects', 'Areas & effects'], ['measure', 'Measure (R: distance ruler)']] as const) {
      if (id === 'ink' || id === 'measure') rail.append(el('div', { class: 'tool-divider', role: 'separator' }));
      const button = iconButton(id === 'ink' ? 'pen' : id === 'effects' ? 'draw' : id, label, () => this.toolClicked(id));
      button.setAttribute('aria-pressed', String(id === 'navigate'));
      if (id !== 'navigate') button.disabled = true;
      if (FLYOUT_TOOLS.includes(id)) {
        button.setAttribute('aria-controls', 'tool-flyout');
        button.setAttribute('aria-expanded', 'false');
      }
      this.toolButtons.set(id, button); rail.append(button);
    }
    quickAccessButton.classList.add('rail-quick-access');
    quickAccessButton.disabled = true;
    quickAccessButton.setAttribute('aria-expanded', 'false');
    rail.append(quickAccessButton);
    this.buildDrawingOptions();
    this.buildMeasuringOptions();
    this.flyout.append(el('header', { class: 'panel-heading' }, this.toolTitle, iconButton('close', 'Close tool options', () => this.closeTools())),
      this.drawingOptions, this.measuringOptions);
    const selected = el('div', { class: 'selection-controls' }, this.selectionHint, this.deleteButton);
    effectsEl.setAttribute('aria-label', 'Active effects');
    return el('div', { class: 'left-tools' }, rail, selected, effectsEl);
  }

  /** Enables the tools once the host accepted the login. */
  enable(): void {
    this.toolButtons.forEach(button => button.disabled = false);
  }

  clickPing(): void {
    this.toolButtons.get('ping')!.click();
  }

  /** Opens the measure options with the Distance ruler; false when measuring is unavailable. */
  activateDistanceRuler(): boolean {
    const measure = this.toolButtons.get('measure');
    if (!measure || measure.disabled || !this.distanceRulerButton || this.host.view.paused) return false;
    if (this.host.view.tool !== 'measure' || this.flyout.classList.contains('hidden')) measure.click();
    this.distanceRulerButton.click();
    return true;
  }

  closeTools(): void {
    this.flyout.classList.add('hidden');
    this.toolButtons.forEach((button, id) => {
      if (FLYOUT_TOOLS.includes(id)) button.setAttribute('aria-expanded', 'false');
    });
  }

  /** Marks Navigate as the active tool, after the map switched to it. */
  selectTool(): void {
    this.toolButtons.forEach((b, id) => {
      b.setAttribute('aria-pressed', String(id === 'navigate'));
      if (FLYOUT_TOOLS.includes(id)) b.setAttribute('aria-expanded', 'false');
    });
  }

  /** Lists the effect textures of the state, keeping the chosen one. */
  setTextures(textures: readonly EffectTexture[] | undefined): void {
    const previous = this.textureSelect.value || 'none';
    this.textureSelect.replaceChildren(...(textures ?? []).map(t => el('option', { value: t.id }, t.label)));
    this.textureSelect.value = previous;
  }

  /** Uses the account colour for new drawings and measurements, once per campaign, player and colour. */
  setAccountColor(campaignId: string, playerId: string, color?: string): void {
    if (!color || !/^#[0-9a-f]{6}$/i.test(color)) return;
    const key = `${campaignId}:${playerId}:${color}`;
    if (this.accountColorKey === key) return;
    this.accountColorKey = key;
    this.drawingColor = color;
    if (!this.colorSelection) {
      this.colorInput.value = color;
      this.readStyle();
    }
    this.measureColorInput.value = color;
    this.host.view.measurementColor = color;
    this.host.view.invalidate();
  }

  selectionChanged(shape: Overlay | null, measurement: boolean, count = 0): void {
    const deselected = this.colorSelection !== null && shape === null;
    if (this.colorSelection !== (shape?.id ?? null)) {
      if (this.colorTimer !== null) clearTimeout(this.colorTimer);
      this.colorTimer = null;
      this.colorEditing = false;
      this.colorSelection = shape?.id ?? null;
    }
    if (deselected) {
      this.colorInput.value = this.drawingColor;
      this.readStyle();
    }
    this.deleteButton.disabled = !shape && !measurement;
    this.selectionHint.textContent = count ? `${count} owned object${count === 1 ? '' : 's'} selected. Drag to move; arrows move tokens by half a tile. Drag a token handle to rotate. Delete removes drawings and measurements, not tokens.`
      : shape ? 'Your drawing selected. Drag to move; corner handle to resize. Open Areas & effects to change style.'
      : measurement ? 'Your measurement selected. Drag to move or delete.' : 'Select your controlled tokens, drawings or measurements.';
    if (shape) this.showShapeStyle(shape);
  }

  dispose(): void {
    if (this.colorTimer !== null) clearTimeout(this.colorTimer);
  }

  private toolClicked(id: ToolId): void {
    const view = this.host.view;
    if (id === 'ping') {
      view.setTool('ping');
      this.toolButtons.forEach((b, key) => b.setAttribute('aria-pressed', String(key === id)));
      this.closeTools();
      return;
    }
    if (id === 'navigate') {
      view.setTool('navigate');
      this.selectTool();
      this.closeTools();
      return;
    }
    const active = id === 'ink' || id === 'effects'
      ? view.tool === 'draw' && this.drawingCategory(view.drawMode) === id
      : view.tool === id;
    if (active && !this.flyout.classList.contains('hidden')) {
      this.closeTools(); return;
    }
    if (id === 'ink' || id === 'effects') {
      this.activateDrawingMode(id === 'ink' ? this.lastInkMode : this.lastEffectMode);
      return;
    }
    view.setTool(id);
    this.toolButtons.forEach((b, key) => {
      b.setAttribute('aria-pressed', String(key === id));
      if (FLYOUT_TOOLS.includes(key)) b.setAttribute('aria-expanded', String(key === id));
    });
    this.flyout.classList.remove('hidden');
    this.drawingOptions.classList.add('hidden');
    this.measuringOptions.classList.remove('hidden');
    this.toolTitle.textContent = 'Measure';
  }

  private buildDrawingOptions(): void {
    const sizeValue = el('output', { id: 'drawing-size-value' }, '2 tiles');
    this.sizeInput.addEventListener('input', () => { sizeValue.textContent = `${this.sizeInput.value} tiles`; this.readStyle(); });
    this.alphaInput.addEventListener('input', () => this.readStyle());
    this.listenToColor();
    for (const input of [this.sizeInput, this.alphaInput, this.borderInput, this.emitsInput, this.aboveInput]) {
      input.addEventListener('change', () => { this.readStyle(); this.host.view.editStyle(); });
    }
    this.textureSelect.addEventListener('change', () => {
      const texture = this.host.store.state?.effectTextures?.find(t => t.id === this.textureSelect.value);
      if (texture?.color) this.colorInput.value = texture.color;
      this.emitsInput.checked = texture?.emits ?? false;
      this.aboveInput.checked = texture?.above ?? true;
      this.readStyle(); this.host.view.editStyle();
      if (this.host.view.tool !== 'draw' || this.drawingCategory(this.host.view.drawMode) !== 'effects')
        this.activateDrawingMode(this.lastEffectMode);
    });
    this.deleteButton.disabled = true;
    const inkModes = this.drawingModeButtons('ink', [['pen', 'pen', 'Pen'], ['line', 'line', 'Line']]);
    const effectModes = this.drawingModeButtons('effects', [['brush', 'draw', 'Freehand brush'], ['circle', 'circle', 'Circle'],
      ['rect', 'rect', 'Rectangle']]);
    const inkOptions = el('div', { class: 'drawing-group' }, toolField('Ink tool', inkModes));
    inkOptions.dataset.drawingCategory = 'ink';
    const sizeOptions = el('div', { class: 'drawing-size' }, toolField('Size / thickness', this.sizeInput), sizeValue);
    const effectsOptions = el('div', { class: 'drawing-group hidden' }, toolField('Shape', effectModes),
      toolField('Effect texture', this.textureSelect), sizeOptions,
      el('label', { class: 'setting-check' }, this.borderInput, ' Border'),
      el('label', { class: 'setting-check' }, this.emitsInput, ' Emits light'),
      el('label', { class: 'setting-check' }, this.aboveInput, ' Above tokens'));
    effectsOptions.dataset.drawingCategory = 'effects';
    this.drawingOptions.append(inkOptions, effectsOptions, toolField('Color', this.colorInput),
      toolField('Opacity', this.alphaInput));
  }

  /** Recolours the selected drawing while the picker moves, at most every 100 ms, and once more when it closes. */
  private listenToColor(): void {
    this.colorInput.addEventListener('focus', () => { this.colorEditing = true; });
    this.colorInput.addEventListener('pointerdown', () => { this.colorEditing = true; });
    this.colorInput.addEventListener('input', () => {
      this.colorEditing = true;
      this.readStyle();
      if (this.colorTimer === null) {
        const wait = Math.max(0, 100 - (performance.now() - this.lastColorSent));
        if (wait === 0) this.sendColorEdit();
        else this.colorTimer = window.setTimeout(() => this.sendColorEdit(), wait);
      }
    });
    const finishColor = () => {
      if (this.colorEditing) {
        this.readStyle();
        this.sendColorEdit();
        this.colorEditing = false;
      }
    };
    this.colorInput.addEventListener('change', () => {
      this.readStyle();
      this.sendColorEdit();
      this.colorEditing = false;
    });
    this.colorInput.addEventListener('blur', finishColor);
  }

  private drawingModeButtons(category: DrawingCategory, modes: readonly [DrawMode, string, string][]): HTMLElement {
    const buttons = el('div', { class: 'mode-buttons' });
    for (const [mode, icon, label] of modes) {
      const button = iconButton(icon, label, () => this.activateDrawingMode(mode));
      button.dataset.drawMode = mode;
      button.setAttribute('aria-pressed', String(mode === (category === 'ink' ? this.lastInkMode : this.lastEffectMode)));
      buttons.append(button);
    }
    return buttons;
  }

  private buildMeasuringOptions(): void {
    const measureModes = el('div', { class: 'mode-buttons' });
    const measureHint = el('p', { class: 'tool-hint' }, 'Drag to measure a distance in grid tiles.');
    for (const [id, icon, label] of [['distance', 'measure', 'Distance ruler (R)'], ['radius', 'radius', 'Circle radius'],
      ['cone', 'cone', 'Cone (60 degrees)'], ['rect', 'rect', 'Rectangle']] as const) {
      const button = iconButton(icon, label, () => {
        this.host.view.setTool('measure');
        this.toolButtons.forEach((b, key) => b.setAttribute('aria-pressed', String(key === 'measure')));
        this.host.view.measureMode = id;
        measureModes.querySelectorAll('button').forEach(b => b.setAttribute('aria-pressed', String(b === button)));
        measureHint.textContent = `${label}: drag on the map. Units: grid tiles.`;
      });
      if (id === 'distance') this.distanceRulerButton = button;
      button.setAttribute('aria-pressed', String(id === 'distance')); measureModes.append(button);
    }
    this.measureColorInput.addEventListener('input', () => {
      this.host.view.measurementColor = this.measureColorInput.value;
      this.host.view.invalidate();
    });
    this.measuringOptions.append(toolField('Measuring tool', measureModes), toolField('Color', this.measureColorInput), measureHint,
      el('p', { class: 'tool-hint' }, 'Shared with everyone. Remains after release; Navigate to move or delete your measurements. Cleared on map changes or restart.'));
  }

  private drawingCategory(mode: DrawMode): DrawingCategory {
    return mode === 'pen' || mode === 'line' ? 'ink' : 'effects';
  }

  private activateDrawingMode(mode: DrawMode): void {
    const category = this.drawingCategory(mode);
    if (category === 'ink') this.lastInkMode = mode;
    else this.lastEffectMode = mode;
    this.host.view.setTool('draw');
    this.host.view.drawMode = mode;
    this.toolButtons.forEach((button, id) => {
      button.setAttribute('aria-pressed', String(id === category));
      if (FLYOUT_TOOLS.includes(id)) button.setAttribute('aria-expanded', String(id === category));
    });
    this.flyout.classList.remove('hidden');
    this.drawingOptions.classList.remove('hidden');
    this.measuringOptions.classList.add('hidden');
    this.toolTitle.textContent = category === 'ink' ? 'Ink' : 'Areas & effects';
    this.drawingOptions.querySelectorAll<HTMLElement>('[data-drawing-category]')
      .forEach(group => group.classList.toggle('hidden', group.dataset.drawingCategory !== category));
    this.drawingOptions.querySelectorAll<HTMLButtonElement>('[data-draw-mode]')
      .forEach(button => button.setAttribute('aria-pressed', String(button.dataset.drawMode === mode)));
    this.updateDrawingMode(mode);
  }

  /** Ink is drawn at a fixed width, so its size control is hidden. */
  updateDrawingMode(mode: string): void {
    const ink = mode === 'pen' || mode === 'line';
    this.sizeInput.disabled = ink;
    this.sizeInput.closest('.drawing-size')?.classList.toggle('hidden', ink);
  }

  private readStyle(): void {
    if (!this.colorSelection) this.drawingColor = this.colorInput.value;
    this.host.view.style = { color: this.colorInput.value, alpha: Number(this.alphaInput.value), size: Number(this.sizeInput.value),
      texture: this.textureSelect.value || 'none', border: this.borderInput.checked, emits: this.emitsInput.checked, above: this.aboveInput.checked };
    this.host.view.invalidate();
  }

  private sendColorEdit(): void {
    if (this.colorTimer !== null) clearTimeout(this.colorTimer);
    this.colorTimer = null;
    this.lastColorSent = performance.now();
    this.host.view.editStyle();
  }

  /** Shows the style of the selected drawing in the drawing controls. */
  private showShapeStyle(shape: Overlay): void {
    const color = this.host.drawings.pendingShape(shape.id)?.color ?? shape.color;
    if (!this.colorEditing) this.colorInput.value = color;
    this.alphaInput.value = String(shape.alpha);
    this.textureSelect.value = shape.texture; this.borderInput.checked = shape.border;
    this.emitsInput.checked = !!shape.emits; this.aboveInput.checked = shape.above !== false;
    this.sizeInput.value = String(shape.strokeWidth / (this.host.store.state?.grid.pixelsPerCell || 70));
    const sizeValue = document.getElementById('drawing-size-value');
    if (sizeValue) sizeValue.textContent = `${Number(this.sizeInput.value).toFixed(1)} tiles`;
    this.updateDrawingMode(shape.type);
    this.readStyle();
  }
}

/** A labelled tool control; a group of buttons gets a group role named by the label. */
function toolField(name: string, control: HTMLElement): HTMLElement {
  if (control instanceof HTMLInputElement || control instanceof HTMLSelectElement) return el('label', { class: 'tool-field' }, name, control);
  control.setAttribute('role', 'group');
  control.setAttribute('aria-label', name);
  return el('div', { class: 'tool-field' }, el('span', {}, name), control);
}
