// The trait of a source-granted weapon (the Brawler's "I Am The Weapon" from the live classes catalog) is chosen on its weapon row
// and committed as the granting source's declared v2 state.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { AUTOMATION_STATE_VERSION } from './automation-state';
import type { CompendiumFile } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { generatedWeaponTraitChoice } from './generated-weapon';
import { renderSheetView, SheetBus } from './view';

const WEAPON = "Brawler's Strike";

function brawler(): CharacterSheet {
  const catalog = liveCatalog<CompendiumFile>('classes');
  const c = emptyCharacter('Brawler');
  c.mancer = { done: true };
  c.className = 'Brawler';
  c.traits.find(t => t.name === 'Instinct')!.mod = 3;
  const feature = catalog.entries.find(e => e.id === 'brawler')!.features!.find(f => f.name === 'I Am The Weapon')!;
  c.features = [{ ...structuredClone(feature), source: 'Class feature - Brawler' }] as CharacterSheet['features'];
  syncDerived(c);
  return c;
}

function render(c: CharacterSheet, options: { readOnly?: boolean; commit?: (request: V2CommitRequest) => Promise<boolean> } = {}) {
  const commit = vi.fn(options.commit ?? (async (_request: V2CommitRequest) => true));
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {}, onV2Commit: commit,
    ...options.readOnly && { readOnly: () => true } }) as unknown as FakeElement;
  return { root, commit };
}

async function traitSelect(root: FakeElement): Promise<FakeElement> {
  await settle();
  await root.buttons('Equipment')[0].click();
  return root.querySelectorAll('select').find(item => item.ariaLabel === `${WEAPON} trait`)!;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('trait choice of a source-granted weapon', () => {
  it('names the granting source\'s declared state', () => {
    const c = brawler();
    expect(c.activeWeapons.map(weapon => weapon.name)).toEqual([WEAPON]);
    expect(generatedWeaponTraitChoice(c)).toEqual({ kind: 'v2', automation: c.features[0].automation, state: 'unarmedTrait' });
    expect(generatedWeaponTraitChoice(emptyCharacter('Nobody'))).toBeUndefined();
  });

  it('commits the chosen trait as the source state, without a chat report, and the weapon then uses it', async () => {
    installFakeDom();
    const c = brawler();
    const { root, commit } = render(c);
    const select = await traitSelect(root);
    expect([select.value, select.disabled]).toEqual(['Instinct', false]);
    select.value = 'Presence';
    await select.dispatch('change');
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    expect(request.runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: 'unarmedTrait', value: 'Presence' }));
    expect(request.reports).toEqual([]);
    const key = c.features[0].instanceId!;
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: { [key]: { ...request.runs[0].result.state.sources[key] } } };
    syncDerived(c);
    expect(c.activeWeapons[0].trait).toBe('Presence');
  });

  it('is disabled on a read-only sheet', async () => {
    installFakeDom();
    const { root } = render(brawler(), { readOnly: true });
    expect((await traitSelect(root)).disabled).toBe(true);
  });

  it('tells the player when the granting feature changed before the choice was saved', async () => {
    const { body } = installFakeDom();
    const c = brawler();
    const { root, commit } = render(c);
    const select = await traitSelect(root);
    // The feature is replaced (a new automation object) after the row was drawn.
    c.features[0] = structuredClone(c.features[0]);
    select.value = 'Agility';
    await select.dispatch('change');
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(openDialog(body)!.text()).toContain('changed');
  });

  it('shows the error of a failed commit and redraws the row', async () => {
    const { body } = installFakeDom();
    const c = brawler();
    const { root } = render(c, { commit: async () => { throw new Error('Host unavailable'); } });
    const select = await traitSelect(root);
    select.value = 'Agility';
    await select.dispatch('change');
    await settle();
    expect(openDialog(body)!.text()).toContain('Host unavailable');
  });
});
