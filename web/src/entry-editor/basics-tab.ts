// The Basics tab: the entry's name, its category's fields, its card text with simple bold / italic /
// list buttons, its feature or features, "More" (picture, id) and a live preview of the card. Every control writes one field of
// the entry; values the editor does not offer (an unusual domain, a custom range) are kept and shown as they are. Features
// and spells are added, moved and removed here too (parts.ts).

import { el, button } from '../core/dom';
import { isObject } from '../core/util/json';
import { markdownBlock } from '../compendium';
import { BASICS_FIELDS, CATEGORY_KIND, EDITOR_WORDS, LINK_WORDS, META_WORDS, PART_WORDS, type BasicsField, words } from './editor-words';
import type { EntryItem } from './host-api';
import { childPointer, type EntryModel } from './model';
import {
  addPart, addSingleFeature, hasSingleFeature, movePart, partLists, removable, removePart, removeSingleFeature, renamePart, savedFeature, type PartList,
} from './parts';
import { focusKey, row, select } from './ui';
import { confirmDialog } from '../dialogs';

export interface BasicsEnv {
  model: EntryModel;
  live: Array<() => void>;
  /** A category's entries for a link dropdown (undefined while not loaded; the dropdown then offers only the current link). */
  links?: (category: string) => readonly EntryItem[] | undefined;
}

const pointerOf = (path: readonly string[]) => path.reduce((pointer, key) => childPointer(pointer, key), '');

/** A text input or text area writing one field; empty removes it (unless the entry had it empty). */
function textInput(model: EntryModel, pointer: string, label: string, long: boolean, rows = 4): HTMLInputElement | HTMLTextAreaElement {
  const value = model.get(pointer);
  const input = long ? el('textarea', { rows, value: typeof value === 'string' ? value : '' }) : el('input', { type: 'text', value: typeof value === 'string' ? value : '' });
  input.setAttribute('aria-label', label);
  focusKey(input, pointer);
  input.addEventListener('input', () => {
    if (input.value === '' && model.loadedValue(pointer) !== '' && model.loadedValue(pointer) !== undefined) model.set(pointer, '');
    else if (input.value === '' && model.loadedValue(pointer) === undefined) model.set(pointer, undefined);
    else model.set(pointer, input.value);
  });
  return input;
}

/**
 * A link to an entry of another category by name ("None" and every entry; ids stay out of sight). Only picking writes, so an
 * opened entry stays as it was; the other side is written after Save (paired-links.ts).
 */
function linkControl(model: EntryModel, field: BasicsField, pointer: string, entries: readonly EntryItem[] | undefined): HTMLElement {
  const value = model.get(pointer);
  const kind = CATEGORY_KIND[field.link ?? ''] ?? field.link ?? '';
  const options = [{ value: '', label: LINK_WORDS.none },
    ...[...entries ?? []].sort((a, b) => a.name.localeCompare(b.name)).map(item => ({ value: item.id, label: item.name }))];
  if (typeof value === 'string' && !options.some(option => option.value === value))
    options.push({ value, label: words(entries ? LINK_WORDS.missingOption : LINK_WORDS.loadingOption, { kind }) });
  const control = focusKey(select(options, typeof value === 'string' ? value : '', field.label), pointer);
  control.addEventListener('change', () => model.set(pointer, control.value || undefined));
  return control;
}

function basicsControl(model: EntryModel, field: BasicsField, links?: BasicsEnv['links']): HTMLElement {
  const pointer = pointerOf(field.path);
  const value = model.get(pointer);
  switch (field.kind) {
    case 'link': return linkControl(model, field, pointer, field.link ? links?.(field.link) : undefined);
    case 'number': {
      const input = focusKey(el('input', { type: 'number', class: 'ee-number', value: typeof value === 'number' ? String(value) : '' }), pointer);
      input.setAttribute('aria-label', field.label);
      input.step = 'any';
      input.addEventListener('input', () => {
        if (input.value.trim() === '') { model.set(pointer, undefined); return; }
        const n = Number(input.value);
        input.classList.toggle('invalid', !Number.isFinite(n));
        if (Number.isFinite(n)) model.set(pointer, n);
      });
      return input;
    }
    case 'select': {
      const options = (field.options ?? []).map(([key, label]) => ({ value: key, label }));
      if (value === undefined) options.unshift({ value: '', label: EDITOR_WORDS.notSet });
      else if (typeof value === 'string' && !options.some(option => option.value === value)) options.push({ value, label: value });
      const control = focusKey(select(options, typeof value === 'string' ? value : '', field.label), pointer);
      control.addEventListener('change', () => { if (control.value) model.set(pointer, control.value); });
      return control;
    }
    case 'toggle': {
      const box = focusKey(el('input', { type: 'checkbox' }), pointer);
      box.checked = value === true;
      box.setAttribute('aria-label', field.label);
      box.addEventListener('change', () => model.set(pointer, box.checked ? true : model.loadedValue(pointer) === false ? false : undefined));
      return box;
    }
    case 'list': {
      const items = Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : [];
      const area = focusKey(el('textarea', { rows: Math.max(2, items.length), value: items.join('\n') }), pointer);
      area.setAttribute('aria-label', field.label);
      area.addEventListener('input', () => {
        const lines = area.value.split('\n').map(line => line.trim()).filter(Boolean);
        model.set(pointer, lines.length || value !== undefined ? lines : undefined);
      });
      return area;
    }
    default: return textInput(model, pointer, field.label, field.kind === 'long');
  }
}

/** Wraps the selected text in a marker (`**`, `*`), or turns the selected lines into a list. */
export function formatSelection(text: string, start: number, end: number, format: 'bold' | 'italic' | 'list'): { text: string; start: number; end: number } {
  if (format === 'list') {
    const lineStart = text.lastIndexOf('\n', start - 1) + 1;
    const nextBreak = text.indexOf('\n', Math.max(end - 1, start));
    const lineEnd = nextBreak < 0 ? text.length : nextBreak;
    const lines = text.slice(lineStart, lineEnd).split('\n');
    const allListed = lines.every(line => /^\s*[-*] /.test(line));
    const changed = lines.map(line => allListed ? line.replace(/^(\s*)[-*] /, '$1') : `- ${line}`).join('\n');
    return { text: text.slice(0, lineStart) + changed + text.slice(lineEnd), start: lineStart, end: lineStart + changed.length };
  }
  const marker = format === 'bold' ? '**' : '*';
  const inner = text.slice(start, end);
  const wrapped = `${marker}${inner}${marker}`;
  return { text: text.slice(0, start) + wrapped + text.slice(end), start: start + marker.length, end: start + marker.length + inner.length };
}

/** The card text with its bold / italic / list buttons. */
function cardText(model: EntryModel, pointer: string, label: string): HTMLElement {
  const area = textInput(model, pointer, label, true, 6) as HTMLTextAreaElement;
  const apply = (format: 'bold' | 'italic' | 'list') => {
    const result = formatSelection(area.value, area.selectionStart ?? area.value.length, area.selectionEnd ?? area.value.length, format);
    area.value = result.text;
    model.set(pointer, result.text);
    area.focus();
    area.setSelectionRange?.(result.start, result.end);
  };
  const tools = el('div', { class: 'ee-format', role: 'toolbar' });
  tools.setAttribute('aria-label', label);
  tools.append(
    button(EDITOR_WORDS.bold, () => apply('bold'), { ariaLabel: EDITOR_WORDS.boldLabel, class: 'ee-bold' }),
    button(EDITOR_WORDS.italic, () => apply('italic'), { ariaLabel: EDITOR_WORDS.italicLabel, class: 'ee-italic' }),
    button(EDITOR_WORDS.list, () => apply('list'), { ariaLabel: EDITOR_WORDS.listLabel }));
  return el('div', { class: 'ee-card-text' }, tools, area);
}

/** "Blade · Level 4 · Recall 1", "Tier 2". */
export function metaLine(category: string, entry: Record<string, unknown>): string {
  const parts: string[] = [];
  if (typeof entry.domain === 'string') parts.push(entry.domain);
  if (typeof entry.cardType === 'string') parts.push(entry.cardType);
  if (typeof entry.level === 'number') parts.push(words(META_WORDS.level, { n: entry.level }));
  if (typeof entry.recall === 'number' && category === 'domain-cards') parts.push(words(META_WORDS.recall, { n: entry.recall }));
  if (typeof entry.tier === 'number') parts.push(words(META_WORDS.tier, { n: entry.tier }));
  if (typeof entry.rarity === 'string') parts.push(entry.rarity);
  return parts.join(META_WORDS.separator);
}

function preview(model: EntryModel): HTMLElement {
  const box = el('aside', { class: 'ee-preview' });
  box.setAttribute('aria-label', EDITOR_WORDS.preview);
  const body = el('div', { class: 'ee-preview-card' });
  const draw = () => {
    const entry = model.entry;
    body.replaceChildren(el('h3', {}, typeof entry.name === 'string' ? entry.name : ''), el('div', { class: 'ee-muted' }, metaLine(model.category, entry)));
    if (typeof entry.text === 'string') body.append(markdownBlock(entry.text));
    const feature = entry.feature;
    if (isObject(feature)) body.append(el('div', { class: 'feat' }, el('strong', {}, typeof feature.name === 'string' ? feature.name : ''),
      markdownBlock(typeof feature.text === 'string' ? feature.text : '')));
    for (const key of ['features', 'spells']) {
      const list = entry[key];
      if (Array.isArray(list)) for (const item of list) if (isObject(item))
        body.append(el('div', { class: 'feat' }, el('strong', {}, typeof item.name === 'string' ? item.name : ''),
          markdownBlock(typeof item.text === 'string' ? item.text : '')));
    }
  };
  draw();
  box.append(el('h4', {}, EDITOR_WORDS.preview), body, el('small', { class: 'ee-help' }, EDITOR_WORDS.previewHelp));
  return Object.assign(box, { draw });
}

/** A part's name or text: always written as text (a part needs both), never removed while the GM types. */
function partInput(model: EntryModel, pointer: string, label: string, write: (value: string) => void): HTMLInputElement {
  const value = model.get(pointer);
  const input = focusKey(el('input', { type: 'text', value: typeof value === 'string' ? value : '' }), pointer);
  input.setAttribute('aria-label', label);
  input.addEventListener('input', () => write(input.value));
  return input;
}

/** A button that moves the focus key along with what it changes, so the redrawn screen focuses the same part. */
function partButton(text: string, label: string, focus: string, next: () => string, run: () => unknown, disabled = false): HTMLButtonElement {
  const item = focusKey(button(text, () => { item.dataset.focus = next(); return run(); }, { ariaLabel: label, disabled }), focus);
  return item;
}

const partName = (item: Record<string, unknown>, fallback: string) => typeof item.name === 'string' && item.name.trim() ? item.name : fallback;

/** The features or spells of an entry: each one's name and text, moving and removing them, and adding one at the end. */
function partGroup(model: EntryModel, key: PartList): HTMLElement | undefined {
  const allowed = partLists(model.category, model.entry).includes(key);
  const list = model.entry[key];
  const items = Array.isArray(list) ? list : [];
  if (!allowed && !items.length) return undefined;
  const features = key === 'features';
  const box = el('fieldset', { class: 'ee-group' }, el('legend', {}, features ? EDITOR_WORDS.features : EDITOR_WORDS.spells));
  const classKind = features && model.category === 'classes' && model.entry.kind === 'class';
  items.forEach((item, i) => {
    if (!isObject(item)) return;
    const at = `/${key}/${i}`;
    const name = partName(item, words(features ? PART_WORDS.featureNumber : PART_WORDS.spellNumber, { n: i + 1 }));
    const tools = el('div', { class: 'ee-part-tools' },
      partButton(EDITOR_WORDS.moveUp, words(PART_WORDS.moveUpLabel, { name }), `${at}#up`, () => i - 1 > 0 ? `/${key}/${i - 1}#up` : `/${key}/${i - 1}#down`,
        () => movePart(model, key, i, -1), i === 0),
      partButton(EDITOR_WORDS.moveDown, words(PART_WORDS.moveDownLabel, { name }), `${at}#down`,
        () => i + 2 < items.length ? `/${key}/${i + 1}#down` : `/${key}/${i + 1}#up`, () => movePart(model, key, i, 1), i === items.length - 1));
    if (removable(model, key, i)) {
      tools.append(partButton(EDITOR_WORDS.remove, words(PART_WORDS.removeLabel, { name }), `${at}#remove`, () => `/${key}#add`, async () => {
        const consequence = !features ? PART_WORDS.removeSpell
          : savedFeature(model, i) ? words(PART_WORDS.removeSaved, { name }) : PART_WORDS.removeNew;
        if (await confirmDialog(consequence, words(PART_WORDS.removeTitle, { name }), PART_WORDS.removeYes, { danger: true, cancelLabel: PART_WORDS.removeNo }))
          removePart(model, key, i);
      }));
    }
    const part = el('div', { class: 'ee-part' }, el('div', { class: 'ee-part-head' }, el('strong', {}, name), tools),
      row(EDITOR_WORDS.partName, partInput(model, `${at}/name`, `${EDITOR_WORDS.partName}: ${name}`, value => renamePart(model, key, i, value))));
    if (classKind) part.append(row(PART_WORDS.kind, kindSelect(model, at, name)));
    part.append(row(EDITOR_WORDS.partText, cardText(model, `${at}/text`, `${EDITOR_WORDS.partText}: ${name}`)));
    box.append(part);
  });
  if (allowed) {
    const add = partButton(features ? PART_WORDS.addFeature : PART_WORDS.addSpell, features ? PART_WORDS.addFeature : PART_WORDS.addSpell,
      `/${key}#add`, () => `/${key}/${items.length}/name`, () => addPart(model, key));
    box.append(el('div', { class: 'ee-part-add' }, add, el('small', { class: 'ee-help' }, PART_WORDS.newHelp)));
  }
  return box;
}

/** A class feature's kind: a Hope feature or a class feature (a value the editor does not offer is kept and shown). */
function kindSelect(model: EntryModel, at: string, name: string): HTMLSelectElement {
  const pointer = `${at}/type`;
  const value = model.get(pointer);
  const options: Array<{ value: string; label: string }> = [{ value: 'hope', label: PART_WORDS.hopeFeature }, { value: 'class', label: PART_WORDS.classFeature }];
  if (value === undefined) options.unshift({ value: '', label: EDITOR_WORDS.notSet });
  else if (typeof value === 'string' && !options.some(option => option.value === value))
    options.push({ value, label: value === 'subclass' ? PART_WORDS.subclassFeature : value });
  const control = focusKey(select(options, typeof value === 'string' ? value : '', `${PART_WORDS.kind}: ${name}`), pointer);
  control.addEventListener('change', () => { if (control.value) model.set(pointer, control.value); });
  return control;
}

/** An armor's or weapon's feature: its name and text, removing it, or adding one when it has none. */
function singleFeature(model: EntryModel): HTMLElement | undefined {
  const feature = model.entry.feature;
  const allowed = hasSingleFeature(model.category);
  if (!isObject(feature)) {
    if (!allowed) return undefined;
    const add = partButton(PART_WORDS.addFeature, PART_WORDS.addFeature, '/feature#add', () => '/feature/name', () => addSingleFeature(model));
    return el('fieldset', { class: 'ee-group' }, el('legend', {}, EDITOR_WORDS.feature),
      el('div', { class: 'ee-part-add' }, add, el('small', { class: 'ee-help' }, PART_WORDS.newHelp)));
  }
  const name = partName(feature, EDITOR_WORDS.feature);
  const box = el('fieldset', { class: 'ee-group' }, el('legend', {}, EDITOR_WORDS.feature));
  if (allowed) {
    const kind = CATEGORY_KIND[model.category] ?? model.category;
    box.append(el('div', { class: 'ee-part-tools' }, partButton(EDITOR_WORDS.remove, words(PART_WORDS.removeLabel, { name }), '/feature#remove',
      () => '/feature#add', async () => {
        if (await confirmDialog(words(PART_WORDS.removeSingle, { kind }), words(PART_WORDS.removeTitle, { name }), PART_WORDS.removeYes,
          { danger: true, cancelLabel: PART_WORDS.removeNo }))
          removeSingleFeature(model);
      })));
  }
  box.append(row(EDITOR_WORDS.featureName, partInput(model, '/feature/name', EDITOR_WORDS.featureName, value => model.set('/feature/name', value))),
    row(EDITOR_WORDS.featureText, cardText(model, '/feature/text', EDITOR_WORDS.featureText)));
  return box;
}

/** The Basics tab. */
export function basicsTab(env: BasicsEnv): HTMLElement {
  const model = env.model;
  const entry = model.entry;
  const form = el('div', { class: 'ee-basics-form' });
  form.append(row(EDITOR_WORDS.name, textInput(model, '/name', EDITOR_WORDS.name, false)));
  const fields = BASICS_FIELDS[model.category] ?? [];
  const grid = el('div', { class: 'ee-basics-grid' });
  for (const field of fields) {
    // A category field the entry does not have and that is not about the whole category (a subclass's parent) is still offered.
    grid.append(row(field.label, basicsControl(model, field, env.links), field.help));
  }
  if (fields.length) form.append(grid);
  if (typeof entry.text === 'string' || !Array.isArray(entry.features))
    form.append(row(EDITOR_WORDS.cardText, cardText(model, '/text', EDITOR_WORDS.cardText), EDITOR_WORDS.cardTextHelp));
  const single = singleFeature(model);
  if (single) form.append(single);
  for (const key of ['features', 'spells'] as const) {
    const box = partGroup(model, key);
    if (box) form.append(box);
  }
  const more = el('details', { class: 'ee-more' }, el('summary', {}, EDITOR_WORDS.more), el('p', { class: 'ee-help' }, EDITOR_WORDS.moreHelp),
    row(EDITOR_WORDS.image, textInput(model, '/image', EDITOR_WORDS.image, false), EDITOR_WORDS.imageHelp),
    row(EDITOR_WORDS.id, el('code', {}, model.id)));
  form.append(more, el('p', { class: 'ee-help' }, EDITOR_WORDS.saveHelp));
  const side = preview(model) as HTMLElement & { draw(): void };
  env.live.push(() => side.draw());
  return el('div', { class: 'ee-basics' }, form, side);
}
