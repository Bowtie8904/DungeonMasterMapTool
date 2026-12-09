// The campaign's dice presets as the host last announced them (`dicePresets`), shared by the chat (typing and suggesting
// preset commands) and the presets section; and the host requests that change them.
import { hostFetch } from '../api';
import type { DicePreset, DicePresetList } from './model';

export class DicePresetStore {
  list: DicePreset[] = [];
  revision = -1;
  /** The file's problem (an invalid `dice-presets.json` blocks saves until it is fixed). */
  problem: string | undefined;
  private listeners = new Set<() => void>();
  /** The last list taken, to skip one that did not change. */
  private shown = '';

  /**
   * Takes the host's list. The list it already has (same revision and content) is ignored, so the DM page's polls redraw
   * nothing while nothing changed; any other list replaces it (a restarted host counts its revisions from 0 again).
   */
  accept(list: DicePresetList): void {
    if (!Array.isArray(list.presets) || typeof list.revision !== 'number') return;
    const key = JSON.stringify([list.revision, list.presets, list.problem ?? null]);
    if (key === this.shown) return;
    this.shown = key;
    this.revision = list.revision;
    this.list = [...list.presets].sort((a, b) => a.command.localeCompare(b.command));
    this.problem = list.problem;
    for (const listener of this.listeners) listener();
  }

  onChange(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }
}

async function presetRequest<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await hostFetch(`/api/dice-presets${path}`, {
    method, ...body !== undefined && { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } },
  });
  const data = await response.json().catch(() => ({})) as T & { error?: string };
  if (!response.ok) throw new Error(data.error ?? `The host answered ${response.status}.`);
  return data;
}

export const presetsApi = {
  list: () => presetRequest<DicePresetList>('GET', ''),
  /** Creates (`previous` unset) or replaces the preset with the command `previous`. */
  save: (preset: DicePreset, previous?: string) => presetRequest<DicePresetList>('POST', '', { preset, ...previous && { previous } }),
  remove: (command: string) => presetRequest<DicePresetList>('DELETE', `/${encodeURIComponent(command)}`),
  /** The names an item side may use. */
  items: () => presetRequest<{ items: Array<{ name: string; category: string }> }>('GET', '/items'),
  claim: (roll: { id: number | string; ts: number }, item: number, actorId: string) =>
    presetRequest<{ target: string }>('POST', '/claim', { id: Number(roll.id), ts: roll.ts, item, actorId }),
};
