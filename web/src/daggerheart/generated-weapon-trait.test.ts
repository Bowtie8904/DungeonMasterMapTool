// The trait of a source-granted weapon (a `generatedWeapon` step whose trait is a declared state: Test Granted Weapon of the test
// ancestries) is chosen on its weapon row and committed as the granting source's declared automation state.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, openDialog, settle, type FakeElement } from '../test-support/fake-dom';
import { choiceButtons, chosenLabels, findChoice, pickChoice } from '../test-support/choice';
import { AUTOMATION_STATE_VERSION } from './automation-state';
import type { CompendiumEntry } from './compendium';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived } from './engine';
import { generatedWeaponTraitChoice } from './generated-weapon';
import { sharedText } from './text-catalog';
import { renderSheetView, SheetBus } from './view';

type Step = { type: string; id?: string; name?: string; initial?: string; trait?: { state: string } };
const FEATURE = testEntry('ancestries', 'test-generated-weapon-ancestry').features!
  .find(feature => feature.name === 'Test Granted Weapon')! as NonNullable<CompendiumEntry['features']>[number];
const STEPS = (FEATURE.automation as unknown as { rules: Array<{ steps: Step[] }> }).rules.flatMap(rule => rule.steps);
const GRANT = STEPS.find(step => step.type === 'generatedWeapon')!;
const WEAPON = GRANT.name!;
const STATE = GRANT.trait!.state;
// Until the player chooses, the weapon uses the highest trait.
const HIGHEST = 'Instinct';
/** A trait other than the highest one. */
const OTHER = 'Presence';

function granted(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.traits.find(t => t.name === HIGHEST)!.mod = 3;
  c.features = [{ ...structuredClone(FEATURE), source: 'Test' }] as CharacterSheet['features'];
  syncDerived(c);
  return c;
}

function render(c: CharacterSheet, options: { readOnly?: boolean; commit?: (request: CommitRequest) => Promise<boolean> } = {}) {
  const commit = vi.fn(options.commit ?? (async (_request: CommitRequest) => true));
  const root = renderSheetView({ character: c, bus: new SheetBus(), onRoll: () => true, onLog: () => {}, onCommit: commit,
    ...options.readOnly && { readOnly: () => true } }) as unknown as FakeElement;
  return { root, commit };
}

async function traitSelect(root: FakeElement): Promise<FakeElement> {
  await settle();
  await root.buttons(sharedText('sheet.tab.equipment'))[0].click();
  // The trait choice is the shared picker (segmented buttons of the six traits).
  return findChoice(root, `${WEAPON} trait`)!;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('trait choice of a source-granted weapon', () => {
  it('names the granting source\'s declared state', () => {
    const c = granted();
    expect(c.activeWeapons.map(weapon => weapon.name)).toEqual([WEAPON]);
    expect(generatedWeaponTraitChoice(c)).toEqual({ kind: 'v2', automation: c.features[0].automation, state: STATE });
    expect(generatedWeaponTraitChoice(emptyCharacter('Nobody'))).toBeUndefined();
  });

  it('commits the chosen trait as the source state, without a chat report, and the weapon then uses it', async () => {
    installFakeDom();
    const c = granted();
    const { root, commit } = render(c);
    const select = await traitSelect(root);
    expect([chosenLabels(select), choiceButtons(select).some(button => button.disabled)]).toEqual([[HIGHEST], false]);
    await pickChoice(select, OTHER);
    await settle();
    expect(commit).toHaveBeenCalledOnce();
    const request = commit.mock.calls[0][0];
    expect(request.runs[0].result.operations).toContainEqual(expect.objectContaining({ type: 'setState', state: STATE, value: OTHER }));
    expect(request.reports).toEqual([]);
    const key = c.features[0].instanceId!;
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: { [key]: { ...request.runs[0].result.state.sources[key] } } };
    syncDerived(c);
    expect(c.activeWeapons[0].trait).toBe(OTHER);
  });

  it('is disabled on a read-only sheet', async () => {
    installFakeDom();
    const { root } = render(granted(), { readOnly: true });
    expect(choiceButtons(await traitSelect(root)).every(button => button.disabled)).toBe(true);
  });

  it('tells the player when the granting feature changed before the choice was saved', async () => {
    const { body } = installFakeDom();
    const c = granted();
    const { root, commit } = render(c);
    const select = await traitSelect(root);
    // The feature is replaced (a new automation object) after the row was drawn.
    c.features[0] = structuredClone(c.features[0]);
    await pickChoice(select, OTHER);
    await settle();
    expect(commit).not.toHaveBeenCalled();
    expect(openDialog(body)!.text()).toContain(sharedText('v2sheet.sourceChanged'));
  });

  it('shows the error of a failed commit and redraws the row', async () => {
    const { body } = installFakeDom();
    const c = granted();
    const { root } = render(c, { commit: async () => { throw new Error('Host unavailable'); } });
    const select = await traitSelect(root);
    await pickChoice(select, OTHER);
    await settle();
    expect(openDialog(body)!.text()).toContain('Host unavailable');
  });
});
