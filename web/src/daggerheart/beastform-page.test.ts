// The transformation page of a transformed character, driven through its real buttons: the form weapon's attack and damage, its
// features' actions and the page's chat posts work for a form. The forms are the test class "Test Shapechange Class"'s family
// (group `test-shape`, label "Test Shape"); "Test Winged Form" has a feature with an action ("Test Aerial Survey"). A form's features
// (`Effect.features`) name no `source`, which the roll dialog's option sources, the chat roll source and the page itself read; the
// batch of a feature's action is pinned in `beastform-page-batches.json`, which `AutomationBatchBeastformPageTest` applies on the
// host together with the page's chat posts.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testCatalog, testEntry } from '../test-support/test-catalogs';
import { buildRequestBatch } from './automation/batch';
import { sheetContext, sheetSources } from './automation/dispatch';
import { runRule, type Operation, type RuntimeContext } from '../automation/runtime';
import type { Effect } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom, settle, type FakeElement } from '../test-support/fake-dom';
import { catalogFormSteps } from './druid';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { activeWeapons, syncDerived, transformationLabel, type ActiveEffect } from './engine';
import { sharedText } from './text-catalog';
import { rollSourceFor } from './roll-source';
import type { SharedEntry } from '../shared-cards';
import { renderSheetView, SheetBus, type RollRequest } from './view';
import type { Automation } from '../automation/schema';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/beastform-page-batches.json', import.meta.url));

type Entry = { id: string; name: string; features?: Array<{ name: string; automation?: Automation }> };
const CLASS = testEntry<Entry>('classes', 'test-shapechange-class');
const FEATURE = 'Test Shapechange';
const shapechange = () => CLASS.features!.find(f => f.name === FEATURE)!;
/** The form with an action feature, and that feature. */
const WINGED = 'Test Winged Form';
const SURVEY = 'Test Aerial Survey';
const surveyRule = () => (catalogFormSteps(testCatalog('classes'), 'test-shape').find(form => form.name === WINGED)!.features!
  .find(feature => feature.name === SURVEY)!.automation as Automation).rules.find(rule => rule.trigger.type === 'action')!;

function shapechanger(): CharacterSheet {
  const c = emptyCharacter('Shapechanger');
  c.mancer = { done: true };
  c.className = CLASS.name;
  c.level = 10;
  c.hp.slots = 6; c.stress.slots = 6; c.stress.on = 0; c.hope.on = 5;
  c.features = [{ source: `Class feature - ${CLASS.name}`, origin: { kind: 'class', name: CLASS.name }, name: FEATURE, text: '',
    automation: structuredClone(shapechange().automation!) }];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** A character transformed into `form` with the instance the host stores for the runtime's batch. */
async function transformed(form: string): Promise<CharacterSheet> {
  const c = shapechanger();
  const { sources } = sheetSources(c);
  const ctx: RuntimeContext = { ...sheetContext(c, { sources, createId: () => 'form-1' }),
    catalogForms: group => catalogFormSteps(testCatalog('classes'), group),
    interactions: { transform: () => ({ form }) } };
  const source = sources.find(item => item.name === FEATURE)!;
  const result = await runRule(ctx, source, 'action-use');
  if (result.status !== 'completed') throw new Error(JSON.stringify(result));
  const op = result.operations.find((item: Operation) => item.type === 'applyEffect')!;
  const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
  const instance = { ...definition, id: op.id, until: duration, source: FEATURE, sourceActorId: 'ACTOR', sourceKey: source.key,
    params: op.params } as Record<string, unknown>;
  (instance.weapon as Record<string, unknown>).generated = 'effect';
  c.effects.push(instance as unknown as ActiveEffect);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

async function page(c: CharacterSheet) {
  const { body } = installFakeDom();
  const bus = new SheetBus();
  const rolls: RollRequest[] = [];
  const shared: SharedEntry[] = [];
  const commits: CommitRequest[] = [];
  const logs: string[] = [];
  const root = renderSheetView({ character: c, bus, actorId: 'ACTOR', onRoll: request => { rolls.push(request); return true; },
    onShare: entry => { shared.push(entry); }, onLog: text => { logs.push(text); },
    onCommit: async request => { commits.push(request); return true; }, commitPostsReports: true }) as unknown as FakeElement;
  await settle();
  await root.buttons().find(button => button.getAttribute('role') === 'tab' && button.text().startsWith(transformationLabel(c)!))!.click();
  await settle();
  return { c, root, body, bus, rolls, shared, commits, logs };
}

const featureNode = (root: FakeElement, name: string) => root.querySelectorAll('div.feat').find(node => node.text().includes(name))!;

afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('transformation page buttons', () => {
  it(`v2: the form weapon's Attack button opens the roll dialog and sends the attack with its source`, async () => {
    const ui = await page(await transformed('Test Swift Form'));
    await ui.root.querySelector('div.slot')!.buttons().find(button => button.text().startsWith(sharedText('sheet.equip.attack', { modifier: '' })))!.click();
    await settle();
    const dialog = ui.body.querySelector('div.dh-rolldlg-backdrop')!;
    expect(dialog).toBeTruthy();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].weapon).toBe(activeWeapons(ui.c)[0].name);
    expect(ui.rolls[0].source?.split(',')).toContain('attack');
    expect(ui.rolls[0].rollSource?.source).toBeTruthy();
  });

  it(`v2: the form weapon's Damage button opens the damage dialog and sends the damage`, async () => {
    const ui = await page(await transformed('Test Swift Form'));
    await ui.root.querySelector('div.slot')!.buttons(sharedText('sheet.equip.damage'))[0].click();
    await settle();
    const dialog = ui.body.querySelector('div.dh-rolldlg-backdrop')!;
    expect(dialog).toBeTruthy();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    expect(ui.rolls).toHaveLength(1);
    expect(ui.rolls[0].source?.split(',')).toContain('damage');
  });

  it(`v2: the form's features show the form as their source and every form feature names a chat roll source`, async () => {
    const ui = await page(await transformed(WINGED));
    const form = ui.c.effects[0];
    expect(featureNode(ui.root, SURVEY).querySelector('div.src')!.text()).toContain(form.name);
    for (const feature of form.features!) {
      const source = rollSourceFor(ui.c, `feat:${feature.name}`);
      expect(source?.name).toBe(feature.name);
      expect(typeof source?.source).toBe('string');
    }
  });

  it(`v2: the page posts the form weapon and the form's features as the sheet stores them`, async () => {
    const ui = await page(await transformed(WINGED));
    const form = ui.c.effects[0];
    await ui.root.querySelector('div.slot')!.buttons().find(button => button.ariaLabel.startsWith('Post '))!.click();
    await featureNode(ui.root, SURVEY).buttons().find(button => button.ariaLabel.startsWith('Post '))!.click();
    expect(ui.shared.map(entry => entry.category)).toEqual(['weapon', 'feature']);
    expect(ui.shared[0].item).toBe(form.weapon);
    expect(ui.shared[1].item).toBe(form.features!.find(feature => feature.name === SURVEY));
  });

  it('v2: a form feature\'s action commits a batch of its nested source with a complete chat roll source', async () => {
    const ui = await page(await transformed(WINGED));
    const form = ui.c.effects[0];
    await featureNode(ui.root, SURVEY).buttons(surveyRule().texts!.button)[0].click();
    await settle();
    expect(ui.logs.filter(line => /not|could/i.test(line))).toEqual([]);
    expect(ui.commits).toHaveLength(1);
    const batch = JSON.parse(JSON.stringify(buildRequestBatch(ui.commits[0], { self: 'ACTOR' }))) as Record<string, unknown> & {
      source: { key: string }; reports?: Array<{ rollSource?: Record<string, unknown> }> };
    delete batch.requestId;
    expect(batch.source.key).toBe(`effect:${form.id}/feature:1`);
    expect(batch.reports?.length).toBeGreaterThan(0);
    // The host requires a report's roll source to name its source (the form's name).
    for (const report of batch.reports!) expect(report.rollSource).toEqual({ name: SURVEY, text: expect.any(String), source: form.name });
    // The host test applies the batch to the sheet it was built on and posts the page's chat entries from that sheet.
    const scenarios = [{ name: `${WINGED}: ${SURVEY}`, start: await transformed(WINGED), request: batch,
      posts: [{ category: 'weapon', item: form.weapon }, { category: 'feature', item: form.features!.find(feature => feature.name === SURVEY) }] }];
    if (process.env.UPDATE_BEASTFORM_PAGE_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});
