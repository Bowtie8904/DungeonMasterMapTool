import { el } from '../core/dom';
import type { CharacterSheet } from '../daggerheart/data';
import { renderEffects } from '../effects';
import type { Actor } from '../protocol';
import { settings } from '../settings';
import { tokenResourcesOf, type TokenResources } from '../token-resources';
import type { SheetHandle } from './sheet-host';

/** What the effects overlay needs from the App shell. */
export interface EffectsOverlayHost {
  readonly view: { setTokenResources(show: boolean, values: Map<string, TokenResources>): void };
  readonly actors: { readonly mine: readonly Actor[] };
  readonly sheets: { readonly handles: ReadonlyMap<string, SheetHandle> };
  readonly conditions: { sendMissingEffects(actorId: string, character: CharacterSheet): Promise<void> };
}

/**
 * The active effects of the player's enabled actors below the tool rail, and the resource bars on their tokens. Both come
 * from the loaded sheets, never from the host snapshot. Removing an effect here saves the sheet.
 */
export class EffectsOverlay {
  readonly element = el('aside', { class: 'effects-overlay' });
  private readonly expanded = new Set<string>();
  private timer: number | null = null;

  constructor(private readonly host: EffectsOverlayHost) {}

  /** Repaints once after the current task, however often it is asked. */
  schedule(): void {
    if (this.timer !== null) return;
    this.timer = window.setTimeout(() => { this.timer = null; this.render(); }, 0);
  }

  render(): void {
    this.refreshTokenResources();
    const handles = this.host.sheets.handles;
    const groups = this.host.actors.mine.filter(a => !a.disabled).flatMap((a) => {
      const handle = handles.get(a.id);
      return handle ? [{ actorId: a.id, name: a.name, character: handle.character }] : [];
    });
    renderEffects(this.element, groups, this.expanded, (group, effect) => {
      const list = group.character.effects;
      const i = list.indexOf(effect);
      if (i >= 0) list.splice(i, 1);
      void this.host.conditions.sendMissingEffects(group.actorId, group.character);
      handles.get(group.actorId)?.save();
      handles.get(group.actorId)?.bus.notify();
    }, () => this.render());
  }

  /** Feeds the map the player's own HP, Stress, Armor and Hope from their loaded sheets. */
  refreshTokenResources(): void {
    const values = new Map<string, TokenResources>();
    if (settings.tokenResources) {
      for (const actor of this.host.actors.mine) {
        const handle = actor.disabled ? undefined : this.host.sheets.handles.get(actor.id);
        const resources = handle && tokenResourcesOf(handle.character);
        if (resources) values.set(actor.id, resources);
      }
    }
    this.host.view.setTokenResources(settings.tokenResources, values);
  }
}
