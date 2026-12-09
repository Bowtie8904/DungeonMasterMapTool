// The dice presets list: the player's sidebar section and the DM's flyout page. Everyone sees every preset; a player edits
// and deletes their own, the DM all of them. Roll rolls a preset with its defaults (typing it in chat passes arguments).
import { el } from '../core/dom';
import { openMenu } from '../core/menu';
import { confirmDialog } from '../dialogs';
import { icon, iconButton } from '../icons';
import { editPreset } from './editor';
import { mayChange, presetUsage, rowSummary, type DicePreset } from './model';
import { presetsApi, type DicePresetStore } from './store';

export interface PresetPanelHost {
  /** The player's id, or `dm` on the DM's page. */
  viewer(): string;
  readonly store: DicePresetStore;
  /** Rolls a preset with its default arguments; no Roll buttons without it. */
  roll?(preset: DicePreset): void;
  report(text: string): void;
}

export class PresetPanel {
  readonly element: HTMLElement;
  private readonly search = el('input', { type: 'search', placeholder: 'Search commands and names', ariaLabel: 'Search dice presets' });
  private readonly problem = el('p', { class: 'preset-problem hidden', role: 'alert' });
  private readonly list = el('div', { class: 'preset-list' });

  constructor(private readonly host: PresetPanelHost) {
    const create = el('button', { type: 'button', class: 'primary preset-new', title: 'Create a dice preset' }, icon('add'), 'New');
    create.addEventListener('click', () => { void this.edit(); });
    this.search.addEventListener('input', () => this.render());
    this.element = el('div', { class: 'dice-presets' }, el('div', { class: 'preset-tools' }, this.search, create), this.problem, this.list);
    host.store.onChange(() => this.render());
    this.render();
  }

  render(): void {
    const { store } = this.host;
    const viewer = this.host.viewer();
    this.problem.textContent = store.problem ?? '';
    this.problem.classList.toggle('hidden', !store.problem || viewer !== 'dm');
    const query = this.search.value.trim().toLowerCase();
    const shown = store.list.filter(p => !query || p.command.includes(query.replace(/^\//, '')) || p.name.toLowerCase().includes(query));
    const mine = shown.filter(p => p.owner === viewer);
    const others = shown.filter(p => p.owner !== viewer);
    const group = (title: string, presets: DicePreset[]) => presets.length
      ? [el('div', { class: 'preset-group' }, title), ...presets.map(p => this.card(p))] : [];
    this.list.replaceChildren(...group('Mine', mine), ...group(viewer === 'dm' ? 'Players' : 'Everyone else', others),
      ...shown.length ? [] : [el('p', { class: 'tool-hint' }, store.list.length ? 'No preset matches.' : 'No dice presets yet.')]);
  }

  private card(preset: DicePreset): HTMLElement {
    const top = el('div', { class: 'preset-top' }, el('span', { class: 'preset-command' }, `/${preset.command}`),
      el('span', { class: 'preset-name', title: preset.name }, preset.name));
    if (this.host.roll) {
      const roll = el('button', { type: 'button', class: 'primary preset-roll-button', title: `Roll ${presetUsage(preset)} with its defaults` },
        icon('dicePresets'), 'Roll');
      roll.addEventListener('click', () => this.host.roll?.(preset));
      top.append(roll);
    }
    if (mayChange(preset, this.host.viewer())) {
      top.append(iconButton('pen', 'Edit', () => { void this.edit(preset); }));
      const more = iconButton('more', 'More actions', () => openMenu(more, [
        { label: 'Duplicate', choose: () => { void this.edit(preset, true); } },
        { label: 'Delete…', danger: true, choose: () => { void this.remove(preset); } },
      ], { ariaLabel: `/${preset.command} actions` }));
      top.append(more);
    } else {
      top.append(iconButton('copy', 'Duplicate as your own preset', () => { void this.edit(preset, true); }));
    }
    const card = el('div', { class: 'preset-card' }, top, el('div', { class: 'preset-usage' }, presetUsage(preset)),
      el('div', { class: 'preset-chips' }, ...preset.dice.map(row =>
        el('span', { class: `preset-chip${row.faces ? ' labelled' : ''}` }, rowSummary(row)))));
    if (preset.owner !== this.host.viewer()) card.append(el('div', { class: 'preset-owner' }, preset.ownerName ?? preset.owner));
    return card;
  }

  /** Opens the editor: for `preset` (its owner's copy), a duplicate of it (`copy`), or a new preset. */
  private async edit(preset?: DicePreset, copy = false): Promise<void> {
    const start: DicePreset | undefined = preset && copy
      ? { ...preset, command: uniqueCommand(preset.command, this.host.store.list), owner: this.host.viewer(), ownerName: undefined }
      : preset;
    await editPreset({ preset: start, previous: copy ? undefined : preset?.command, viewer: this.host.viewer(), store: this.host.store,
      ownerName: preset && !copy && preset.owner !== this.host.viewer() ? preset.ownerName : undefined });
  }

  private async remove(preset: DicePreset): Promise<void> {
    if (!await confirmDialog(`Delete /${preset.command} "${preset.name}" for everyone? This can't be undone.`, 'Delete preset', 'Delete',
      { danger: true })) return;
    try {
      this.host.store.accept(await presetsApi.remove(preset.command));
    } catch (error) {
      this.host.report((error as Error).message);
    }
  }
}

/** `forage2`, `forage3`, ...: the first free command for a duplicate. */
function uniqueCommand(command: string, presets: readonly DicePreset[]): string {
  for (let n = 2; ; n++) {
    const candidate = `${command.slice(0, 24 - String(n).length)}${n}`;
    if (!presets.some(p => p.command === candidate)) return candidate;
  }
}
