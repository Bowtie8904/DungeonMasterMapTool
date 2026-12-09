// The dice preset editor dialog: command and name, numbered arguments with defaults, die rows (count or an argument,
// size, numbers or side texts, sides that are items) and the report text. Problems show live under the form with the host's
// texts and keep Save disabled; the host checks the same when saving.
import { CANCEL_LABEL, button, el, openDialog } from '../core/dom';
import { openMenu } from '../core/menu';
import { stepper } from '../core/stepper';
import { closeButton, icon, iconButton } from '../icons';
import {
  MAX_DICE, PRESET_SIDES, argumentNumber, faceText, isItemFace, normalizedPreset, presetProblem, presetUsage,
  type DicePreset, type PresetFace, type PresetRow,
} from './model';
import { pickItem, type PresetItemChoice } from './item-picker';
import { presetsApi, type DicePresetStore } from './store';

export interface EditPresetOptions {
  /** The preset to edit or start from; a new one when unset. */
  preset?: DicePreset;
  /** The command of the preset being replaced (unset: a new preset). */
  previous?: string;
  viewer: string;
  store: DicePresetStore;
  /** The owner's name when the DM edits a player's preset. */
  ownerName?: string;
}

/** The item names an item side may use (lower case → spelling), read once per page. */
let itemNames: Promise<Map<string, PresetItemChoice>> | undefined;

function loadItems(): Promise<Map<string, PresetItemChoice>> {
  itemNames ??= presetsApi.items().then(result => new Map(result.items.map(item => [item.name.toLowerCase(), item])))
    .catch(error => { itemNames = undefined; throw error; });
  return itemNames;
}

function blankPreset(viewer: string): DicePreset {
  return { command: '', name: '', owner: viewer, arguments: [], dice: [{ name: 'Result', count: 1, sides: 6 }] };
}

function clone(preset: DicePreset): DicePreset {
  return JSON.parse(JSON.stringify(preset)) as DicePreset;
}

/** Opens the editor; resolves once it closed (saved or not). */
export function editPreset(options: EditPresetOptions): Promise<void> {
  const draft = clone(options.preset ?? blankPreset(options.viewer));
  return new Promise(resolve => new PresetEditor(draft, options, resolve).open());
}

class PresetEditor {
  private readonly problemLine = el('p', { class: 'preset-editor-problem', role: 'status' });
  private readonly usageLine = el('span', { class: 'preset-usage' });
  private readonly argumentsBox = el('div', { class: 'preset-arguments' });
  private readonly diceBox = el('div', { class: 'preset-rows' });
  private readonly reportInput = el('textarea', { rows: 2, maxLength: 300, placeholder: 'In the {1} you find {portions} portions of {quality} {find}.' });
  private readonly reportInsert = el('div', { class: 'preset-insert' });
  private readonly save = button('Save', () => { void this.submit(); }, { class: 'primary' });
  private readonly cancel = button(CANCEL_LABEL, () => this.dialog?.close());
  private dialog?: HTMLDialogElement;
  private known?: Map<string, PresetItemChoice>;
  /** The last focused side or report field, where a reference chip inserts its placeholder. */
  private target?: HTMLInputElement | HTMLTextAreaElement;

  constructor(private draft: DicePreset, private readonly options: EditPresetOptions, private readonly done: () => void) {}

  open(): void {
    const command = el('input', { type: 'text', value: this.draft.command, maxLength: 24, ariaLabel: 'Command' });
    command.addEventListener('input', () => { this.draft.command = command.value; this.check(); });
    const name = el('input', { type: 'text', value: this.draft.name, maxLength: 40, ariaLabel: 'Name' });
    name.addEventListener('input', () => { this.draft.name = name.value; this.check(); });
    this.reportInput.value = this.draft.report ?? '';
    this.reportInput.addEventListener('input', () => { this.draft.report = this.reportInput.value; this.check(); });
    this.reportInput.addEventListener('focus', () => { this.target = this.reportInput; });
    const addArgument = el('button', { type: 'button', class: 'ghost' }, icon('add'), 'Add argument');
    addArgument.addEventListener('click', () => { this.draft.arguments.push({ name: '', default: '' }); this.renderAll(); });
    const addDie = el('button', { type: 'button', class: 'preset-add-die' }, '+ Add die');
    addDie.addEventListener('click', () => {
      this.draft.dice.push({ name: `Die ${this.draft.dice.length + 1}`, count: 1, sides: 6 });
      this.renderAll();
    });
    const title = this.options.ownerName ? `Edit ${this.options.ownerName}'s preset`
      : this.options.previous ? 'Edit dice preset' : 'New dice preset';
    // Laid out like the Settings window: a header with the title and the close button, the form scrolling between, and the
    // problem line with Cancel and Save in a footer that stays in view.
    const close = closeButton(() => this.cancel.click());
    const head = el('header', { class: 'preset-editor-head' }, el('h3', {}, title),
      el('span', { class: 'tool-hint' }, el('kbd', {}, 'Esc'), ' closes'), close);
    const main = el('div', { class: 'preset-editor-main' },
      el('div', { class: 'preset-editor-two' },
        el('label', { class: 'field' }, el('span', {}, 'Command'), el('span', { class: 'preset-command-box' }, el('span', {}, '/'), command)),
        el('label', { class: 'field' }, el('span', {}, 'Name (shown on the roll card)'), name)),
      el('div', { class: 'field' }, el('div', { class: 'preset-sub' }, el('h4', {}, 'Arguments'), addArgument), this.argumentsBox, this.usageLine),
      el('div', { class: 'field' }, el('div', { class: 'preset-sub' }, el('h4', {}, 'Dice'), el('span', { class: 'muted' }, 'at most 20 dice')),
        this.diceBox, addDie),
      el('div', { class: 'field' }, el('div', { class: 'preset-sub' }, el('h4', {}, 'Report text'), el('span', { class: 'muted' }, 'optional')),
        this.reportInput, this.reportInsert,
        el('span', { class: 'muted' }, 'Arguments as {1}, {2}; die rows by name, like {find}. Without a report text the card lists the rolled values.')),
    );
    const foot = el('footer', { class: 'preset-editor-foot' }, this.problemLine, this.cancel, this.save);
    this.dialog = openDialog({
      class: 'preset-editor', ariaLabel: title, cancel: this.cancel, primary: this.save, restoreFocus: true, onClose: this.done,
      body: [el('div', { class: 'preset-editor-body' }, head, main, foot)],
    });
    this.renderAll();
    command.focus();
    void loadItems().then(known => {
      this.known = known;
      this.check();
    }, () => {});
  }

  private renderAll(): void {
    this.renderArguments();
    this.diceBox.replaceChildren(...this.draft.dice.map((row, index) => this.rowElement(row, index)));
    this.reportInsert.replaceChildren(el('span', { class: 'muted' }, 'Insert:'), ...this.references(true));
    this.check();
  }

  /** Reference chips: the arguments, and with `rows` the die rows; a click inserts the placeholder into the last focused field. */
  private references(rows: boolean): HTMLElement[] {
    const chips = this.draft.arguments.map((argument, i) => this.chip(`{${i + 1}}`, argument.name));
    if (rows) chips.push(...this.draft.dice.filter(row => row.name.trim()).map(row => this.chip(`{${row.name.trim().toLowerCase()}}`)));
    return chips;
  }

  private chip(placeholder: string, label?: string): HTMLElement {
    const chip = el('button', { type: 'button', class: 'preset-ref', title: `Insert ${placeholder}` }, label ? `${placeholder} ${label}` : placeholder);
    chip.addEventListener('mousedown', event => event.preventDefault());
    chip.addEventListener('click', () => {
      const field = this.target;
      if (!field?.isConnected) return;
      const start = field.selectionStart ?? field.value.length, end = field.selectionEnd ?? start;
      field.value = field.value.slice(0, start) + placeholder + field.value.slice(end);
      field.setSelectionRange(start + placeholder.length, start + placeholder.length);
      field.dispatchEvent(new Event('input'));
      field.focus();
    });
    return chip;
  }

  private renderArguments(): void {
    this.argumentsBox.replaceChildren(...this.draft.arguments.map((argument, index) => {
      const name = el('input', { type: 'text', value: argument.name, maxLength: 24, placeholder: 'Name (for the hint)', ariaLabel: `Argument ${index + 1} name` });
      name.addEventListener('input', () => { argument.name = name.value; this.check(); });
      name.addEventListener('change', () => this.renderAll());
      const fallback = el('input', { type: 'text', value: argument.default, maxLength: 48, placeholder: 'Default when not given', ariaLabel: `Argument ${index + 1} default` });
      fallback.addEventListener('input', () => { argument.default = fallback.value; this.check(); });
      const remove = iconButton('delete', 'Remove argument', () => {
        this.draft.arguments.splice(index, 1);
        // Later arguments move up: their placeholders follow, and a count that used this one returns to 1.
        const renumber = (text: string) => text.replace(/\{\s*([1-9])\s*\}/g, (match, n) =>
          Number(n) === index + 1 ? match : Number(n) > index + 1 ? `{${Number(n) - 1}}` : match);
        for (const row of this.draft.dice) {
          if (typeof row.count === 'string') row.count = argumentNumber(row.count) === index + 1 ? 1 : renumber(row.count);
          row.faces = row.faces?.map(face => isItemFace(face) ? face : renumber(face));
        }
        if (this.draft.report) this.reportInput.value = this.draft.report = renumber(this.draft.report);
        this.renderAll();
      });
      return el('div', { class: 'preset-argument' }, el('span', { class: 'preset-ref static' }, `{${index + 1}}`), name, fallback, remove);
    }));
  }

  private rowElement(row: PresetRow, index: number): HTMLElement {
    const name = el('input', { type: 'text', value: row.name, maxLength: 24, class: 'preset-row-name', ariaLabel: 'Die row name' });
    name.addEventListener('input', () => { row.name = name.value; this.check(); });
    name.addEventListener('change', () => this.renderAll());
    const sizes = segmented(PRESET_SIDES.map(sides => [`d${sides}`, sides === row.sides, () => this.resize(row, sides)]));
    const mode = segmented([['Numbers', !row.faces, () => { delete row.faces; this.renderAll(); }],
      ['Labels', !!row.faces, () => { row.faces ??= Array.from({ length: row.sides }, () => ''); this.renderAll(); }]]);
    const remove = iconButton('delete', 'Remove die row', () => { this.draft.dice.splice(index, 1); this.renderAll(); });
    const head = el('div', { class: 'preset-row-head' }, name, el('span', { class: 'preset-ref static' }, `{${row.name.trim().toLowerCase()}}`),
      el('span', { class: 'muted' }, 'count'), this.countControl(row), sizes, mode, remove);
    const box = el('div', { class: 'preset-row' }, head);
    if (row.faces) {
      box.append(el('div', { class: 'preset-faces' }, ...row.faces.map((face, side) => this.faceElement(row, side, face))));
      if (this.draft.arguments.length) box.append(el('div', { class: 'preset-insert' }, el('span', { class: 'muted' }, 'Insert:'), ...this.references(false)));
    }
    return box;
  }

  /** A count: a stepper, or the argument it comes from (a chip whose x returns to a number). */
  private countControl(row: PresetRow): HTMLElement {
    if (typeof row.count === 'string') {
      const n = argumentNumber(row.count);
      const clear = iconButton('close', 'Use a fixed count', () => { row.count = 1; this.renderAll(); });
      return el('span', { class: 'preset-ref count' }, `${row.count.trim()} ${n ? this.draft.arguments[n - 1]?.name ?? '' : ''}`, clear);
    }
    const count = stepper({ value: row.count, min: 1, max: MAX_DICE, label: 'Dice in this row', onChange: value => { row.count = value; this.check(); } });
    const fromArgument = el('button', { type: 'button', class: 'preset-from-argument', title: 'Use an argument as the count' }, '{n}');
    fromArgument.disabled = !this.draft.arguments.length;
    fromArgument.addEventListener('click', () => openMenu(fromArgument, this.draft.arguments.map((argument, i) => ({
      label: `{${i + 1}} ${argument.name}`, choose: () => { row.count = `{${i + 1}}`; this.renderAll(); },
    })), { ariaLabel: 'Count from argument' }));
    return el('span', { class: 'preset-count' }, count.element, fromArgument);
  }

  /**
   * A side's field and its chest button. A label side is typed; its chest opens the item search, and the chosen item makes it
   * an item side. An item side's field is read-only (clicking it searches again); its chest makes it a label again.
   */
  private faceElement(row: PresetRow, side: number, face: PresetFace): HTMLElement {
    const item = isItemFace(face);
    const input = el('input', { type: 'text', value: faceText(face), maxLength: 48, ariaLabel: `Side ${side + 1}`,
      placeholder: String(side + 1), class: item ? 'item' : '', readOnly: item,
      ...item && { title: 'An item side: click to choose another item, or use the chest to type a label instead' } });
    if (item) input.addEventListener('click', () => { void this.chooseItem(row, side); });
    input.addEventListener('focus', () => { if (!item) this.target = input; });
    input.addEventListener('input', () => {
      if (item) return;
      row.faces![side] = input.value;
      this.check();
    });
    const toggle = iconButton('chest', item ? 'Make this side a normal label again' : 'Make this side an item: search weapons, armor, items and consumables', () => {
      if (!item) { void this.chooseItem(row, side); return; }
      row.faces![side] = faceText(row.faces![side]);
      this.renderAll();
    });
    toggle.classList.toggle('active', item);
    toggle.setAttribute('aria-pressed', String(item));
    return el('div', { class: 'preset-face-edit' }, el('span', { class: 'preset-side' }, String(side + 1)), input, toggle);
  }

  /** Opens the item search for a side; the added item replaces the side (Cancel leaves it as it was). */
  private async chooseItem(row: PresetRow, side: number): Promise<void> {
    let known: Map<string, PresetItemChoice>;
    try {
      known = await loadItems();
    } catch (error) {
      this.problemLine.textContent = (error as Error).message;
      return;
    }
    this.known = known;
    const name = await pickItem([...known.values()], faceText(row.faces?.[side]));
    if (name === null || !row.faces) return;
    row.faces[side] = { item: name };
    this.renderAll();
  }

  private resize(row: PresetRow, sides: number): void {
    row.sides = sides;
    if (row.faces) row.faces = Array.from({ length: sides }, (_, i) => row.faces![i] ?? '');
    this.renderAll();
  }

  /** The first problem under the form; Save stays disabled while there is one (its reason in the tooltip). */
  private check(): string | null {
    const others = this.options.store.list;
    const problem = presetProblem(this.draft, others, this.options.previous, this.known ? new Set(this.known.keys()) : undefined);
    this.problemLine.textContent = problem ?? '';
    // The footer keeps the line's space (empty without a problem), so Cancel and Save stay put.
    this.save.disabled = !!problem;
    this.save.title = problem ?? '';
    this.usageLine.textContent = `Usage: ${presetUsage(normalizedPreset(this.draft))}. Arguments are separated by spaces; put a phrase in quotes.`;
    return problem;
  }

  private async submit(): Promise<void> {
    if (this.check()) return;
    const preset = normalizedPreset(this.draft);
    // Item sides take the compendium's spelling.
    for (const row of preset.dice) row.faces = row.faces?.map(face => isItemFace(face) ? { item: this.known?.get(face.item.toLowerCase())?.name ?? face.item } : face);
    this.save.disabled = this.cancel.disabled = true;
    try {
      this.options.store.accept(await presetsApi.save(preset, this.options.previous));
      this.dialog?.close();
    } catch (error) {
      this.problemLine.textContent = (error as Error).message;
      this.problemLine.classList.remove('hidden');
    } finally {
      this.cancel.disabled = false;
      this.save.disabled = !!presetProblem(this.draft, this.options.store.list, this.options.previous);
    }
  }
}

/** A pill-shaped segmented choice; each option is a label, whether it is chosen, and what choosing it does. */
function segmented(options: Array<[string, boolean, () => void]>): HTMLElement {
  return el('span', { class: 'seg' }, ...options.map(([label, on, choose]) => {
    const option = button(label, choose, { class: on ? 'on' : '' });
    option.setAttribute('aria-pressed', String(on));
    return option;
  }));
}
