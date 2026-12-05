import { el } from '../core/dom';
import { isAnyKey } from '../keys';
import type { Actor, GameState } from '../protocol';
import type { SheetHandle } from './sheet-host';

/** What the "My actors" section needs from the App shell. */
export interface ActorsPanelHost {
  readonly playerId: string;
  readonly sheets: {
    readonly handles: ReadonlyMap<string, SheetHandle>;
    ensureSheet(actor: Actor): Promise<SheetHandle>;
    openSheet(actor: Actor): void;
    updateQuickAccess(active: Actor | undefined): void;
  };
  readonly conditions: { syncEffects(actor: Actor, handle: SheetHandle): void };
  scheduleEffects(): void;
  scheduleRollActions(): void;
}

/**
 * The player's actors: the "My actors" sidebar list (portrait, name, class and level, opened by double-click or Enter)
 * and the sheets behind it, which are loaded for every owned actor.
 */
export class ActorsPanel {
  readonly element = el('div', { class: 'actors' });
  /** The actors this player owns, in state order. */
  mine: Actor[] = [];
  /** Repaints one actor's row from its loaded sheet. */
  private readonly rowUpdates = new Map<string, () => void>();

  constructor(private readonly host: ActorsPanelHost) {}

  /** The first enabled actor: the one the shortcuts, chat identity and Quick Access use. */
  active(): Actor | undefined {
    return this.mine.find(a => !a.disabled);
  }

  enabled(): Actor[] {
    return this.mine.filter(a => !a.disabled);
  }

  rowChanged(actorId: string): void {
    this.rowUpdates.get(actorId)?.();
  }

  render(s: Pick<GameState, 'actors'>): void {
    const { sheets } = this.host;
    const mine = s.actors.filter((a) => a.ownerId === this.host.playerId);
    const changedStatus = mine.filter(actor => this.mine.some(old => old.id === actor.id && !!old.disabled !== !!actor.disabled));
    this.mine = mine;
    sheets.updateQuickAccess(this.active());
    this.rowUpdates.clear();
    for (const actor of changedStatus) sheets.handles.get(actor.id)?.bus.notify();
    if (changedStatus.length) this.host.scheduleRollActions();
    for (const a of mine) void sheets.ensureSheet(a).then(handle => {
      if (handle.bus.artwork !== a.artwork) {
        handle.bus.artwork = a.artwork;
        handle.bus.notify(false);
      }
      this.host.conditions.syncEffects(a, handle);
      this.host.scheduleEffects();
    }).catch(() => { /* reported when the sheet is opened */ });
    this.host.scheduleEffects();
    this.element.replaceChildren(
      ...(mine.length === 0 ? [el('p', { class: 'muted' }, 'No actors assigned to you.')] : []),
      ...mine.map(a => this.row(a)),
    );
  }

  private row(a: Actor): HTMLElement {
    const { sheets } = this.host;
    const portrait = el('div', { class: 'art' });
    const name = el('span', { class: 'name', title: a.name }, a.name);
    const identity = el('div', { class: 'actor-identity' }, name,
      ...(a.disabled ? [el('span', { class: 'actor-status' }, 'Disabled')] : []),
      ...(a.testingCharacter ? [el('span', { class: 'actor-status' }, 'Testing')] : []));
    const detail = el('span', { class: 'actor-class' }, 'Loading character...');
    const level = el('strong', {}, '--');
    const row = el('div', { class: 'actor', tabIndex: 0, role: 'button',
      ariaLabel: `Open character sheet for ${a.name}${a.disabled ? ' (disabled)' : ''}${a.testingCharacter ? ' (testing)' : ''}`,
      title: 'Double-click to open character sheet' },
      portrait, el('div', { class: 'grow' }, identity, detail),
      el('div', { class: 'actor-level' }, el('span', {}, 'LVL'), level));
    const update = () => {
      const handle = sheets.handles.get(a.id);
      const artwork = handle?.bus.artwork ?? a.artwork;
      portrait.replaceChildren(artwork ? el('img', { src: artwork, alt: '' }) : a.name.slice(0, 1).toUpperCase());
      if (!handle) return;
      detail.classList.remove('error');
      detail.removeAttribute('role');
      detail.textContent = [handle.character.className, handle.character.subclass].filter(Boolean).join(' / ') || 'Character not created';
      detail.title = detail.textContent;
      level.textContent = String(handle.character.level);
      level.title = `Level ${handle.character.level}`;
    };
    this.rowUpdates.set(a.id, update);
    update();
    void sheets.ensureSheet(a).then(() => {
      if (this.rowUpdates.get(a.id) === update) update();
    }).catch((error: Error) => {
      if (this.rowUpdates.get(a.id) !== update) return;
      detail.textContent = `Cannot load character: ${error.message}`;
      detail.title = detail.textContent;
      detail.classList.add('error');
      detail.setAttribute('role', 'alert');
    });
    row.addEventListener('dblclick', () => sheets.openSheet(a));
    row.addEventListener('keydown', event => {
      if (isAnyKey(event, 'Enter', ' ')) {
        event.preventDefault();
        if (!event.repeat) sheets.openSheet(a);
      }
    });
    return row;
  }
}
