// The host's Unloaded effect of a reloading weapon is an effect instance (OnlineSessionServer.unloadedEffect). The
// weapon row offers its Reload action beside Attack and Damage, the attack stays blocked while it is
// held, and the Reload batch (1 Stress, the effect removed) is pinned in `unloaded-effect.json`, which
// `ReloadingUnloadedEffectTest` compares with the host's effect and applies on the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildRequestBatch } from './automation/batch';
import { sheetSources } from './automation/dispatch';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, weaponAttackBlocker, type ActiveEffect } from './engine';
import { renderSheetView, SheetBus } from './view';
import { sharedPlural, sharedText } from './text-catalog';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/unloaded-effect.json', import.meta.url));
const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8')) as { effect: ActiveEffect; request?: unknown };
// The test weapon's name; the fixture's effect holds the host's Unloaded effect for it, with the test texts.
const WEAPON = 'Test Reloading Weapon';

function gunner(): CharacterSheet {
  const c = emptyCharacter('Gunner');
  c.mancer = { done: true };
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 2;
  c.activeWeapons = [{ name: WEAPON, slot: 'Primary', trait: 'Finesse', range: 'Close', damage: 'd8+6', damageType: 'phys', hands: 2, tier: 2 }];
  c.effects = [structuredClone(fixture.effect)];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('the Unloaded effect of a reloading weapon', () => {
  it('is a valid v2 instance that blocks the weapon\'s attack', () => {
    const c = gunner();
    expect(sheetSources(c).problems).toEqual([]);
    expect(weaponAttackBlocker(c, c.activeWeapons[0])).toBe(sharedText('blocked.unloaded', { weapon: WEAPON }));
  });

  it('offers Reload beside the weapon\'s attack; it marks a Stress and ends the effect', async () => {
    const c = gunner();
    installFakeDom();
    const commits: CommitRequest[] = [];
    const logs: string[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), actorId: 'gunner', onRoll: () => true, onLog: text => { logs.push(text); },
      onCommit: async request => { commits.push(request); return true; }, commitPostsReports: true }) as unknown as FakeElement;
    await settle();
    await root.buttons(sharedText('sheet.tab.equipment'))[0].click();
    await settle();
    const slot = root.querySelectorAll('div.slot').find(node => node.text().includes(WEAPON))!;
    expect(slot.buttons().find(button => button.text().startsWith(sharedText('sheet.equip.attack', { modifier: '' })))!.disabled).toBe(true);
    const reload = slot.buttons().find(button => button.text().includes(sharedText('effect.unloaded.reload')))!;
    expect(reload.text()).toContain(sharedText('cost.part', { amount: 1, resource: sharedPlural('track.stress', 1) }));
    await reload.click();
    await settle();
    expect(logs.filter(line => /not|could/i.test(line))).toEqual([]);
    expect(commits).toHaveLength(1);
    const batch = JSON.parse(JSON.stringify(buildRequestBatch(commits[0], { self: 'gunner' }))) as Record<string, unknown> & {
      source: { key: string }; operations: Array<{ type: string }> };
    delete batch.requestId;
    expect(batch.source.key).toBe(`effect:${fixture.effect.id}`);
    expect(batch.operations.map(op => op.type)).toEqual(['spend', 'removeEffect']);
    if (process.env.UPDATE_UNLOADED_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify({ effect: fixture.effect, request: batch }, null, 2)}\n`);
    expect(fixture.request).toEqual(batch);
  });
});
