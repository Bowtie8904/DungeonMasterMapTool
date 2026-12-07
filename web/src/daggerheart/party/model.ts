// The party inventory as one page holds it: loaded from the host, edited in place by the party view, and saved after a
// short pause with the revision it is based on. A stale save takes the host's newer state instead.
import { needsInventoryRarityCatalogs, refreshInventoryRarities } from '../compendium';
import { sharedText } from '../text-catalog';
import { getParty, PartyConflict, putParty, type PartyState } from './api';

/** How long after the last edit the party inventory is saved. */
export const PARTY_SAVE_DELAY_MS = 500;

const content = (state: PartyState) =>
  JSON.stringify([state.gold, state.inventory, state.carriedWeapons, state.carriedArmor]);

export class PartyModel {
  /** The party inventory, once loaded; the view edits it in place and calls {@link changed}. */
  state: PartyState | null = null;
  private readonly listeners = new Set<() => void>();
  private timer: ReturnType<typeof setTimeout> | undefined;
  private dirty = false;
  private saving: Promise<void> | null = null;
  /** The newest revision the host announced. */
  private announced = 0;

  /** `report` shows a problem to the player or DM (a toast). */
  constructor(private readonly report: (text: string) => void, private readonly delay = PARTY_SAVE_DELAY_MS) {}

  /** Calls `listener` whenever the state was replaced or its rarity metadata arrived; returns the unsubscribe function. */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /** Local edits are waiting to be saved or being saved. */
  get busy(): boolean {
    return this.dirty || this.saving !== null;
  }

  /** Saves pending edits, then loads the current state from the host. */
  async load(): Promise<void> {
    await this.flush();
    const state = await getParty();
    if (state && !this.busy) this.replace(state);
  }

  /** The view changed the state: it is saved after a short pause. */
  changed(): void {
    if (!this.state) return;
    this.dirty = true;
    this.schedule();
  }

  /** Saves pending edits now; rejects when the save failed (a stale save is replaced, not a failure). */
  async flush(): Promise<void> {
    this.cancelTimer();
    if (this.saving) await this.saving.catch(() => {});
    if (this.dirty) await this.save();
  }

  /** The host announced `revision` (socket message): a newer one is loaded once no local edit is pending. */
  revisionChanged(revision: number): void {
    this.announced = Math.max(this.announced, revision);
    if (this.state && revision > this.state.revision && !this.busy) void this.reload();
  }

  /** Asks the host for a newer revision (the DM page polls); nothing happens while local edits are pending. */
  async poll(): Promise<void> {
    if (!this.state || this.busy) return;
    const state = await getParty(this.state.revision);
    if (state && !this.busy) this.replace(state);
  }

  /** Takes the party state a take or put returned, unless local edits are pending (then the newer one loads later). */
  accept(state: PartyState): void {
    if (!this.busy) this.replace(state);
    else this.announced = Math.max(this.announced, state.revision);
  }

  /** Cancels a pending save without saving (the page goes away). */
  dispose(): void {
    this.cancelTimer();
    this.listeners.clear();
  }

  private async reload(): Promise<void> {
    try {
      const state = await getParty();
      if (state && !this.busy) this.replace(state);
    } catch (error) {
      this.report((error as Error).message);
    }
  }

  private replace(state: PartyState): void {
    this.state = state;
    this.notify();
    if (needsInventoryRarityCatalogs(state.inventory)) {
      void refreshInventoryRarities().catch(() => {}).finally(() => { if (this.state === state) this.notify(); });
    }
  }

  private notify(): void {
    for (const listener of [...this.listeners]) listener();
  }

  private schedule(): void {
    this.cancelTimer();
    this.timer = setTimeout(() => {
      this.timer = undefined;
      if (this.saving) return;
      void this.save().catch(() => {});
    }, this.delay);
  }

  private cancelTimer(): void {
    if (this.timer !== undefined) clearTimeout(this.timer);
    this.timer = undefined;
  }

  private save(): Promise<void> {
    const state = this.state;
    if (!state) return Promise.resolve();
    this.dirty = false;
    const sent = content(state);
    let failed = false;
    const run = async () => {
      try {
        const saved = await putParty(state);
        if (this.state !== state) return;
        // Edits made while saving stay; the next save is based on the new revision.
        if (this.dirty || content(saved) === sent) state.revision = saved.revision;
        else this.replace(saved);
      } catch (error) {
        if (error instanceof PartyConflict) {
          this.dirty = false;
          this.cancelTimer();
          this.replace(error.party);
          this.report(sharedText('party.error.stale'));
          return;
        }
        // The edits stay pending; the next edit or flush retries them.
        this.dirty = true;
        failed = true;
        this.report((error as Error).message);
        throw error;
      }
    };
    const saving = run().finally(() => {
      this.saving = null;
      if (this.dirty) { if (!failed) this.schedule(); }
      else if (this.state && this.announced > this.state.revision) void this.reload();
    });
    this.saving = saving;
    return saving;
  }
}
