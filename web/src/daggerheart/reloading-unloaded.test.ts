// Task M2: the host's Unloaded effect of a reloading weapon is a v2 effect instance (OnlineSessionServer.unloadedEffect). The
// weapon row offers its Reload action beside Attack and Damage (as v1's Reload button), the attack stays blocked while it is
// held, and the Reload batch (1 Stress, the effect removed) is pinned in `unloaded-effect.json`, which
// `ReloadingUnloadedEffectTest` compares with the host's effect and applies on the host.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { buildRequestBatch } from '../automation-v2/batch';
import { convertV1EffectInstance } from '../automation-v2/convert-v1';
import { sheetSources } from '../automation-v2/dispatch';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { syncDerived, weaponAttackBlocker, type ActiveEffect } from './engine';
import { renderSheetView, SheetBus } from './view';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/unloaded-effect.json', import.meta.url));
const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8')) as { effect: ActiveEffect; request?: unknown };

function gunner(): CharacterSheet {
  const c = emptyCharacter('Gunner');
  c.mancer = { done: true };
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 2;
  c.activeWeapons = [{ name: 'Blunderbuss', slot: 'Primary', trait: 'Finesse', range: 'Close', damage: 'd8+6', damageType: 'phys', hands: 2, tier: 2 }];
  c.effects = [structuredClone(fixture.effect)];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('the Unloaded effect of a reloading weapon (task M2)', () => {
  it('is a valid v2 instance that blocks the weapon\'s attack', () => {
    const c = gunner();
    expect(sheetSources(c).problems).toEqual([]);
    expect(weaponAttackBlocker(c, c.activeWeapons[0])).toMatch(/Blunderbuss is unloaded/);
  });

  it('converts from the v1 effect the host wrote before (the one-time migration), keeping the weapon it blocks', () => {
    const v1 = { id: 'reload-1', name: 'Blunderbuss: Unloaded', kind: 'debuff', until: 'manual', unloadedWeapon: 'Blunderbuss',
      sourceKey: 'weapon:Blunderbuss', source: 'Blunderbuss', text: fixture.effect.text,
      actions: [{ id: 'reload', label: 'Reload', endEffect: 'Blunderbuss: Unloaded', cost: { stress: 1 } }] };
    const converted = convertV1EffectInstance(v1, { sourceKey: key => key === 'weapon:Blunderbuss' ? 'w1' : undefined }) as unknown as Record<string, unknown>;
    expect(converted).toMatchObject({ id: 'reload-1', key: 'Blunderbuss: Unloaded', unloadedWeapon: 'Blunderbuss', until: 'manual' });
    expect(JSON.stringify(converted.automation)).toContain('"track":"stress"');
  });

  it('offers Reload beside the weapon\'s attack; it marks a Stress and ends the effect', async () => {
    const c = gunner();
    installFakeDom();
    const commits: V2CommitRequest[] = [];
    const logs: string[] = [];
    const root = renderSheetView({ character: c, bus: new SheetBus(), actorId: 'gunner', onRoll: () => true, onLog: text => { logs.push(text); },
      onV2Commit: async request => { commits.push(request); return true; }, v2CommitReports: true }) as unknown as FakeElement;
    await settle();
    await root.buttons('Equipment')[0].click();
    await settle();
    const slot = root.querySelectorAll('div.slot').find(node => node.text().includes('Blunderbuss'))!;
    expect(slot.buttons().find(button => button.text().startsWith('Attack '))!.disabled).toBe(true);
    const reload = slot.buttons().find(button => button.text().startsWith('Reload'))!;
    expect(reload.text()).toContain('1 Stress');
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
