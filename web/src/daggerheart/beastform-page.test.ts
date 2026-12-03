// The Beastform page of a transformed Druid, driven through its real buttons (user report after G3x released the v2 Druid): the form
// weapon's attack and damage, its features' actions and the page's chat posts work for a v2 form as for v1's. A v2 form's features
// (`Effect.features`) name no `source`, which the roll dialog's option sources, the chat roll source and the page itself read; the
// batch of a feature's action is pinned in `beastform-page-batches.json`, which `AutomationBatchBeastformPageTest` applies on the
// host together with the page's chat posts.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalogText, v1Catalog } from '../catalog-fixtures';
import { buildRequestBatch } from '../automation-v2/batch';
import { sheetContext, sheetSources } from '../automation-v2/dispatch';
import { runRule, type Operation, type RuntimeContext } from '../automation-v2/runtime';
import type { Effect } from '../automation-v2/schema';
import type { V2CommitRequest } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeElement } from '../automation-v2/test-dom';
import { catalogFormSteps, transformBeastform, type BeastformChoice } from './druid';
import type { CompendiumFile } from './compendium';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { activeWeapons, syncDerived, type ActionDef, type ActiveEffect, type Automation } from './engine';
import { rollSourceFor } from './roll-source';
import type { SharedEntry } from '../shared-cards';
import { renderSheetView, SheetBus, type RollRequest } from './view';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/beastform-page-batches.json', import.meta.url));

type Entry = { id: string; features?: Array<{ name: string; automation?: Automation }> };
/** v1: the archived v1 class catalog; v2: the class catalog as it is served (the released v2 Druid). */
const catalogs = { 1: v1Catalog<{ entries: Entry[] }>('classes'), 2: JSON.parse(liveCatalogText('classes')) as { entries: Entry[] } };
const beastform = (version: 1 | 2) => catalogs[version].entries.find(entry => entry.id === 'druid')!.features!.find(f => f.name === 'Beastform')!;

function druid(version: 1 | 2): CharacterSheet {
  const c = emptyCharacter('Druid');
  c.mancer = { done: true };
  c.className = 'Druid';
  c.level = 10;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 5;
  c.features = [{ source: 'Class feature - Druid', name: 'Beastform', text: '', automation: structuredClone(beastform(version).automation!) }];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** A Druid transformed into `form`: v1 through its real transform, v2 with the instance the host stores for the runtime's batch. */
async function transformed(version: 1 | 2, form: string): Promise<CharacterSheet> {
  const c = druid(version);
  if (version === 1) {
    const automation = c.features[0].automation!;
    transformBeastform(c, 'feat:Beastform', automation, automation.actions![0] as ActionDef, { form } as BeastformChoice);
  } else {
    const { sources } = sheetSources(c);
    const ctx: RuntimeContext = { ...sheetContext(c, { sources, createId: () => 'form-1' }),
      catalogForms: group => catalogFormSteps(catalogs[2] as unknown as CompendiumFile, group),
      interactions: { transform: () => ({ form }) } };
    const source = sources.find(item => item.name === 'Beastform')!;
    const result = await runRule(ctx, source, 'action-use');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    const op = result.operations.find((item: Operation) => item.type === 'applyEffect')!;
    const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
    const instance = { ...definition, id: op.id, until: duration, source: 'Beastform', sourceActorId: 'ACTOR', sourceKey: source.key,
      params: op.params } as Record<string, unknown>;
    (instance.weapon as Record<string, unknown>).generated = 'effect';
    c.effects.push(instance as unknown as ActiveEffect);
  }
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

async function page(c: CharacterSheet) {
  const { body } = installFakeDom();
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const shared: SharedEntry[] = [];
  const commits: V2CommitRequest[] = [];
  const logs: string[] = [];
  const root = renderSheetView({ character: c, bus, actorId: 'ACTOR', onRoll: request => { rolls.push(request); return true; },
    onShare: entry => { shared.push(entry); }, onLog: text => { logs.push(text); },
    onV2Commit: async request => { commits.push(request); return true; }, v2CommitReports: true,
    supportsDruidAutomation: () => true, supportsDomainCardAutomation: () => true }) as unknown as FakeElement;
  await settle();
  await root.buttons().find(button => button.text().startsWith('Beastform'))!.click();
  await settle();
  return { c, root, body, bus, rolls, shared, commits, logs };
}

const featureNode = (root: FakeElement, name: string) => root.querySelectorAll('div.feat').find(node => node.text().includes(name))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('Beastform page buttons', () => {
  for (const version of [1, 2] as const) {
    it(`v${version}: the form weapon's Attack button opens the roll dialog and sends the attack with its source`, async () => {
      const ui = await page(await transformed(version, 'Agile Scout'));
      await ui.root.buttons().find(button => button.text().startsWith('Attack '))!.click();
      await settle();
      const dialog = ui.body.querySelector('div.dh-rolldlg-backdrop')!;
      expect(dialog).toBeTruthy();
      await dialog.buttons('Roll to chat')[0].click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      expect(ui.rolls[0].weapon).toBe(activeWeapons(ui.c)[0].name);
      expect(ui.rolls[0].source?.split(',')).toContain('attack');
      expect(ui.rolls[0].rollSource?.source).toBeTruthy();
    });

    it(`v${version}: the form weapon's Damage button opens the damage dialog and sends the damage`, async () => {
      const ui = await page(await transformed(version, 'Agile Scout'));
      await ui.root.buttons('Damage')[0].click();
      await settle();
      const dialog = ui.body.querySelector('div.dh-rolldlg-backdrop')!;
      expect(dialog).toBeTruthy();
      await dialog.buttons().find(button => /Roll/.test(button.text()))!.click();
      await settle();
      expect(ui.rolls).toHaveLength(1);
      expect(ui.rolls[0].source?.split(',')).toContain('damage');
    });

    it(`v${version}: the form's features show the form as their source and every form feature names a chat roll source`, async () => {
      const ui = await page(await transformed(version, 'Winged Beast'));
      const form = ui.c.effects[0];
      expect(featureNode(ui.root, "Bird's-Eye View").querySelector('div.src')!.text()).toContain(form.name);
      for (const feature of form.features!) {
        const source = rollSourceFor(ui.c, `feat:${feature.name}`);
        expect(source?.name).toBe(feature.name);
        expect(typeof source?.source).toBe('string');
      }
    });

    it(`v${version}: the page posts the form weapon and the form's features as the sheet stores them`, async () => {
      const ui = await page(await transformed(version, 'Winged Beast'));
      const form = ui.c.effects[0];
      await ui.root.querySelector('div.slot')!.buttons().find(button => button.ariaLabel.startsWith('Post '))!.click();
      await featureNode(ui.root, "Bird's-Eye View").buttons().find(button => button.ariaLabel.startsWith('Post '))!.click();
      expect(ui.shared.map(entry => entry.category)).toEqual(['weapon', 'feature']);
      expect(ui.shared[0].item).toBe(form.weapon);
      expect(ui.shared[1].item).toBe(form.features!.find(feature => feature.name === "Bird's-Eye View"));
    });
  }

  it('v2: a form feature\'s action commits a batch of its nested source with a complete chat roll source', async () => {
    const ui = await page(await transformed(2, 'Winged Beast'));
    const form = ui.c.effects[0];
    await featureNode(ui.root, "Bird's-Eye View").buttons().find(button => button.text().startsWith('Ask the GM'))!.click();
    await settle();
    expect(ui.logs.filter(line => /not|could/i.test(line))).toEqual([]);
    expect(ui.commits).toHaveLength(1);
    const batch = JSON.parse(JSON.stringify(buildRequestBatch(ui.commits[0], { self: 'ACTOR' }))) as Record<string, unknown> & {
      source: { key: string }; reports?: Array<{ rollSource?: Record<string, unknown> }> };
    delete batch.requestId;
    expect(batch.source.key).toBe(`effect:${form.id}/feature:1`);
    expect(batch.reports?.length).toBeGreaterThan(0);
    // The host requires a report's roll source to name its source (v1's form features carry their form's name).
    for (const report of batch.reports!) expect(report.rollSource).toEqual({ name: "Bird's-Eye View", text: expect.any(String), source: form.name });
    // The host test applies the batch to the sheet it was built on and posts the page's chat entries from that sheet.
    const scenarios = [{ name: 'Winged Beast: Bird\'s-Eye View', start: await transformed(2, 'Winged Beast'), request: batch,
      posts: [{ category: 'weapon', item: form.weapon }, { category: 'feature', item: form.features![1] }] }];
    if (process.env.UPDATE_BEASTFORM_PAGE_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
