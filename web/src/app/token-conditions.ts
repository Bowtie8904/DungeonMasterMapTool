import { BUILT_IN_CONDITIONS, CUSTOM_CONDITION_ICON_IDS, DEFAULT_CUSTOM_CONDITION_ICON, conditionIconId, conditionIconUrl } from '../conditions';
import { CANCEL_LABEL, el, openDialog } from '../core/dom';
import type { CharacterSheet } from '../daggerheart/data';
import type { SheetConditions } from '../daggerheart/sheet/options';
import { isKey } from '../keys';
import type { Actor, Token } from '../protocol';
import type { Store } from '../store';
import type { SheetHandle } from './sheet-host';
import { cssViewport, toCssPx } from '../ui-scale';

/** A condition as the `setTokenCondition` command carries it; `id` is unset for a new custom condition. */
type TokenCondition = { id?: string; type: string; name: string; iconId?: string };

const CONDITION_TEXTS: ReadonlyMap<string, string> = new Map([
  ['hidden', 'Any rolls against a Hidden creature have disadvantage. After an adversary moves to where they would see you, you move into their line of sight, or you make an attack, you are no longer Hidden.'],
  ['restrained', 'Restrained characters can’t move, but you can still take actions from their current position.'],
  ['vulnerable', 'When a creature is Vulnerable, all rolls targeting them have advantage.'],
]);

/** What token conditions need from the App shell. */
export interface TokenConditionsHost {
  readonly store: Store;
  readonly sheets: { readonly handles: ReadonlyMap<string, SheetHandle> };
  /** Sends a map command; false (after telling the player) when not connected. */
  sendTool(command: Record<string, unknown>): boolean;
  toast(text: string): void;
  scheduleEffects(): void;
}

/**
 * Conditions on the player's tokens. The token context menu toggles the built-in conditions and adds custom ones. Each
 * condition of an actor's token is mirrored as an effect on the actor's sheet (`onlineCondition`); deleting that effect
 * on the sheet removes the condition from the token. The sheet's Effects tab toggles the same conditions on the actor's
 * tokens through `forActor`, so token and sheet follow one command.
 */
export class TokenConditions {
  readonly menu = el('div', { class: 'condition-menu hidden', role: 'menu', ariaLabel: 'Token conditions' });
  /** Token conditions (`tokenId:conditionId`) whose removal was sent and is not in the state yet. */
  private readonly pendingRemovals = new Set<string>();
  /** The conditions each actor's sheet was last synchronised with. */
  private readonly signatures = new Map<string, string>();

  constructor(private readonly host: TokenConditionsHost) {}

  private menuDismiss = (event: PointerEvent): void => {
    if (!this.menu.contains(event.target as Node)) this.closeMenu();
  };

  private menuKeydown = (event: KeyboardEvent): void => {
    if (isKey(event, 'Escape')) this.closeMenu();
  };

  showMenu(token: Token, x: number, y: number): void {
    const active = token.conditions ?? [];
    const items: HTMLElement[] = [];
    for (const [type, name] of BUILT_IN_CONDITIONS) {
      const selected = active.some(condition => condition.type === type);
      items.push(this.menuItem(name, selected, () => {
        this.sendCondition(token.id, { id: type, type, name, iconId: conditionIconId(type) }, !selected);
      }));
    }
    const custom = active.filter(condition => condition.type === 'custom');
    if (custom.length) {
      items.push(el('div', { class: 'condition-menu-divider', role: 'separator' }));
      for (const condition of custom) {
        items.push(this.menuItem(condition.name, true, () => {
          this.sendCondition(token.id, condition, false);
        }));
      }
    }
    items.push(el('div', { class: 'condition-menu-divider', role: 'separator' }));
    const add = el('button', { type: 'button', role: 'menuitem', class: 'condition-menu-add' }, 'Custom...');
    add.addEventListener('click', () => {
      this.closeMenu();
      this.showCustomDialog([token.id]);
    });
    items.push(add);
    this.menu.replaceChildren(...items);
    this.menu.classList.remove('hidden');
    // The pointer is in viewport pixels, the menu's left and top in CSS pixels of the zoomed page (ui-scale.ts).
    const view = cssViewport();
    const left = Math.max(8, Math.min(toCssPx(x), view.width - 220));
    const top = Math.max(8, Math.min(toCssPx(y), view.height - Math.min(300, items.length * 38 + 16)));
    this.menu.style.left = `${left}px`;
    this.menu.style.top = `${top}px`;
    window.setTimeout(() => document.addEventListener('pointerdown', this.menuDismiss), 0);
    document.addEventListener('keydown', this.menuKeydown);
  }

  closeMenu(): void {
    this.menu.classList.add('hidden');
    document.removeEventListener('pointerdown', this.menuDismiss);
    document.removeEventListener('keydown', this.menuKeydown);
  }

  sendCondition(tokenId: string, condition: TokenCondition, enabled: boolean): boolean {
    const state = this.host.store.state;
    if (!state) return false;
    return this.host.sendTool({ type: 'command', kind: 'setTokenCondition', tokenId,
      condition: { ...condition, ...(condition.id ? { id: condition.id } : {}) },
      enabled, mapId: state.mapId, levelId: state.levelId });
  }

  /**
   * The condition toggles of an actor's sheet: they act on the actor's tokens on the current map with the same command as
   * the token menu. Without such a token there is nothing to set a condition on (the mirror links each effect to a token).
   */
  forActor(actorId: string): SheetConditions {
    const tokens = () => (this.host.store.state?.tokens ?? []).filter(token => token.actorId === actorId);
    return {
      hasToken: () => tokens().length > 0,
      active: type => tokens().some(token => token.conditions?.some(condition => condition.type === type)),
      toggle: (type, enabled) => {
        const name = BUILT_IN_CONDITIONS.find(([builtIn]) => builtIn === type)?.[1];
        if (!name) return;
        for (const token of tokens()) {
          if (token.conditions?.some(condition => condition.type === type) === enabled) continue;
          this.sendCondition(token.id, { id: type, type, name, iconId: conditionIconId(type) }, enabled);
        }
      },
      addCustom: () => {
        const ids = tokens().map(token => token.id);
        if (ids.length) this.showCustomDialog(ids);
      },
    };
  }

  /**
   * Brings the actor's condition effects in line with its tokens, after reloading the sheet when conditions are involved.
   * A change of the actor's tokens on the map repaints the sheet, whose condition toggles depend on them.
   */
  syncEffects(actor: Actor, handle: SheetHandle): void {
    const conditions = this.actorConditions(actor);
    const tokenIds = (this.host.store.state?.tokens ?? []).filter(token => token.actorId === actor.id).map(token => token.id);
    const signature = JSON.stringify({ tokenIds, conditions });
    const previous = this.signatures.get(actor.id);
    if (previous === signature) return;
    this.signatures.set(actor.id, signature);
    if (conditions.length || handle.character.effects.some(effect => !!effect.onlineCondition)) {
      void handle.save.refresh().then(() => this.applyEffects(actor, handle))
        .catch((error: Error) => this.host.toast(error.message));
      return;
    }
    this.applyEffects(actor, handle);
    if (previous !== undefined) handle.bus.notify(false);
  }

  /**
   * Adds an effect for each condition of the actor's tokens that has none and updates the kind and icon of existing ones.
   * Effects are never removed here: a token on another map, or one without conditions, leaves the saved effects alone.
   */
  applyEffects(actor: Pick<Actor, 'id'>, handle: SheetHandle): void {
    const tokens = this.host.store.state?.tokens ?? [];
    const conditions = this.actorConditions(actor);
    handle.character.effects ??= [];
    const expected = new Map(conditions.map(({ tokenId, condition }) =>
      [`${tokenId}:${condition.id}`, { tokenId, condition }]));
    const active = new Set(tokens.flatMap(token =>
      (token.conditions ?? []).map(condition => `${token.id}:${condition.id}`)));
    for (const key of this.pendingRemovals) {
      if (!active.has(key)) this.pendingRemovals.delete(key);
    }
    let changed = false;
    for (const [key, { tokenId, condition }] of expected) {
      if (this.pendingRemovals.has(key)) continue;
      const kind = condition.type === 'hidden' ? 'buff' : 'debuff';
      const existing = handle.character.effects.find(effect => effect.onlineCondition
          && effect.onlineCondition.id === condition.id);
      if (existing) {
        // A DM effect with a token icon keeps the kind the DM chose.
        if (!existing.dmManaged && existing.kind !== kind) {
          existing.kind = kind;
          changed = true;
        }
        const iconId = conditionIconId(condition.type, condition.iconId);
        const link = existing.onlineCondition;
        if (link && link.iconId !== iconId) {
          link.iconId = iconId;
          changed = true;
        }
        continue;
      }
      handle.character.effects.push({
        id: `online-condition:${tokenId}:${condition.id}`,
        name: condition.name,
        kind,
        text: CONDITION_TEXTS.get(condition.type) ?? '',
        onlineCondition: { tokenId, id: condition.id, iconId: conditionIconId(condition.type, condition.iconId) },
      });
      changed = true;
    }
    if (changed) {
      handle.save();
      handle.bus.notify();
      this.host.scheduleEffects();
    }
  }

  /** Removes the conditions of the actor's tokens whose effects the player deleted, once the sheet is saved. */
  async sendMissingEffects(actorId: string, character: CharacterSheet): Promise<void> {
    const state = this.host.store.state;
    const handle = this.host.sheets.handles.get(actorId);
    if (!state || !handle) return;
    const { mapId, levelId } = state;
    const removals = [];
    for (const token of state.tokens.filter(candidate => candidate.actorId === actorId)) {
      for (const condition of token.conditions ?? []) {
        const key = `${token.id}:${condition.id}`;
        if (hasConditionEffect(character, condition.id) || this.pendingRemovals.has(key)) continue;
        this.pendingRemovals.add(key);
        removals.push({ key, tokenId: token.id, condition });
      }
    }
    if (!removals.length) return;
    try {
      // The condition command also writes the sheet; save the removed effects first.
      await handle.save.flush();
    } catch {
      // Autosave reports the failure and reloads conflicts. Do not send a competing write.
      for (const { key } of removals) this.pendingRemovals.delete(key);
      handle.bus.notify();
      this.host.scheduleEffects();
      return;
    }
    for (const { key, tokenId, condition } of removals) {
      const current = this.host.store.state;
      if (!current || current.mapId !== mapId || current.levelId !== levelId
          || hasConditionEffect(character, condition.id)
          || !current.tokens.some(token => token.id === tokenId
            && token.conditions?.some(active => active.id === condition.id))
          || !this.sendCondition(tokenId, condition, false)) {
        this.pendingRemovals.delete(key);
      }
    }
  }

  private actorConditions(actor: Pick<Actor, 'id'>) {
    return (this.host.store.state?.tokens ?? [])
      .filter(token => token.actorId === actor.id)
      .flatMap(token => (token.conditions ?? []).map(condition => ({ tokenId: token.id, condition })));
  }

  private menuItem(name: string, selected: boolean, action: () => void): HTMLButtonElement {
    const button = el('button', { type: 'button', role: 'menuitemcheckbox' },
      el('span', { class: 'condition-menu-check' }, selected ? '✓' : ''), name);
    button.setAttribute('aria-checked', String(selected));
    button.addEventListener('click', () => {
      this.closeMenu();
      action();
    });
    return button;
  }

  /** Asks for a custom condition's name and icon and adds it to each of the tokens. */
  private showCustomDialog(tokenIds: readonly string[]): void {
    const input = el('input', { type: 'text', maxLength: 80, autocomplete: 'off', required: true });
    const error = el('p', { class: 'condition-dialog-error', role: 'alert' });
    const cancel = el('button', { type: 'button' }, CANCEL_LABEL);
    const add = el('button', { type: 'submit', class: 'primary' }, 'Add condition');
    let selectedIconId = DEFAULT_CUSTOM_CONDITION_ICON;
    const iconChoices: HTMLButtonElement[] = CUSTOM_CONDITION_ICON_IDS.map(iconId => {
      const choice = el('button', { type: 'button', class: 'condition-icon-choice',
        ariaLabel: iconId, ariaPressed: String(iconId === selectedIconId) },
      el('img', { src: conditionIconUrl(iconId), alt: '' }));
      if (iconId === selectedIconId) choice.classList.add('selected');
      choice.addEventListener('click', () => {
        selectedIconId = iconId;
        iconChoices.forEach(button => {
          const selected = button === choice;
          button.classList.toggle('selected', selected);
          button.setAttribute('aria-pressed', String(selected));
        });
      });
      return choice;
    });
    const form = el('form', { method: 'dialog' },
      el('h2', {}, 'Custom condition'),
      el('label', {}, 'Condition name', input),
      el('div', { class: 'condition-icon-options', role: 'group', ariaLabel: 'Condition icon' }, ...iconChoices),
      error,
      el('div', { class: 'acts' }, cancel, add));
    const dialog = openDialog({ class: 'condition-dialog', ariaLabel: 'Add custom condition', body: [form], cancel });
    cancel.addEventListener('click', () => dialog.close());
    form.addEventListener('submit', event => {
      event.preventDefault();
      const name = input.value.trim();
      if (!name || name.length > 80 || /[\u0000-\u001f\u007f]/.test(name)) {
        error.textContent = 'Enter a condition name of 1-80 characters without control characters.';
        input.focus();
        return;
      }
      dialog.close();
      for (const tokenId of tokenIds) this.sendCondition(tokenId, { type: 'custom', name, iconId: selectedIconId }, true);
    });
    input.focus();
  }
}

function hasConditionEffect(character: CharacterSheet, conditionId: string): boolean {
  return character.effects.some(effect => effect.onlineCondition && effect.onlineCondition.id === conditionId);
}
