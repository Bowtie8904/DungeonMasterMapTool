// Task CE5: the "Test it" tab. The sample characters build from the maintained catalogs with valid automation; every maintained
// entry can be placed on a sample and drawn as the player sees it; the action buttons, roll options and chat buttons of a broad
// sample of entries run in the sandbox with first answers and fixed dice, completing or saying in words why they stopped; the chat
// preview is the chat's own card; the trace names no ids and shows no JSON; and the tab always tries the editor's working copy.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../catalog-fixtures';
import { renderLogEntry, type LogEntry } from '../chat';
import { sheetSources } from '../automation-v2/dispatch';
import { isSheetAction } from '../automation-v2/surfaces';
import { installFakeDom, settle, type FakeDom, type FakeElement } from '../automation-v2/test-dom';
import { SITUATIONS, TEST_WORDS, type SituationId } from './editor-words';
import { EntryEditor } from './entry-editor';
import type { EditorHttp, HttpResult } from './host-api';
import { EntryModel } from './model';
import { catalogFiles, type CatalogFile } from './test-catalog';
import {
  afterRollViews, buildSandbox, defaultSettings, loadTestCatalogs, makeRoll, playerView, rollSituation, runAction, runAfterRoll,
  type RunResult, type Sandbox, type TestCatalogs, type TestSettings, type TraceEntry,
} from './test-run';
import { SAMPLE_CHARACTERS } from './test-samples';
import { shortSubclass } from '../daggerheart/rules';

const compendium: EditorHttp = async (_method, url) => {
  const match = /^\/api\/compendium\/([^/]+)$/.exec(url);
  return match ? { status: 200, body: liveCatalog(decodeURIComponent(match[1])) } : { status: 404, body: { error: 'Not found' } };
};

let catalogs: TestCatalogs;
beforeAll(async () => { catalogs = await loadTestCatalogs(compendium); }, 60_000);

const fixed = (settings: Partial<TestSettings> = {}): TestSettings => ({ ...defaultSettings(), dice: '6 5 4 3 2 1 6 5 4 3 2 1', ...settings });
const byName = (name: string): CatalogFile => catalogFiles().find(file => file.entry.name === name)!;
const text = (entries: readonly TraceEntry[]) => entries.map(entry => entry.text).join('\n');

/** Ids of the sandbox (source keys, rule ids, entry ids, effect keys) that the plain trace must never show. */
function idsOf(box: Sandbox): string[] {
  const ids = new Set<string>([box.entry.id, ...box.sources.map(source => source.key)]);
  for (const own of box.own) for (const rule of own.source.automation.rules) ids.add(rule.id);
  const visit = (value: unknown): void => {
    if (Array.isArray(value)) value.forEach(visit);
    else if (value && typeof value === 'object') {
      const item = value as Record<string, unknown>;
      if (typeof item.key === 'string') ids.add(item.key);
      if (typeof item.id === 'string') ids.add(item.id);
      Object.values(item).forEach(visit);
    }
  };
  for (const own of box.own) visit(own.source.automation);
  // Only id-shaped ones: a one-word id ("hp") could be a plain word of a label.
  return [...ids].filter(id => /[-_:/.]|\d/.test(id) && id.length > 3);
}

function expectPlain(entries: readonly TraceEntry[], ids: readonly string[], where: string): void {
  for (const entry of entries) {
    expect(entry.text, where).not.toMatch(/[{}[\]"]|undefined|NaN|\[object/);
    for (const id of ids) expect(entry.text.includes(id) && !/\s/.test(id) ? `${where}: "${entry.text}" names ${id}` : '').toBe('');
  }
}

/** A finished try either completed, or its last line says in words why it stopped. */
function expectExplained(result: RunResult, where: string): void {
  expect(result.trace.length, where).toBeGreaterThan(0);
  if (result.status !== 'completed') {
    const last = result.trace.at(-1)!;
    expect(last.tone, `${where}: ${text(result.trace)}`).toBe('stop');
    expect(last.text.length, where).toBeGreaterThan(10);
  }
}

describe('sample characters', () => {
  it.each(SAMPLE_CHARACTERS.map(sample => [sample.name, sample] as const))('%s builds from the catalogs with valid automation', (_name, sample) => {
    const entry = byName('Adjust Reality');
    const box = buildSandbox(catalogs, 'weapons', byName(sample.weapon).entry, fixed({ sample: sample.id, level: sample.level }));
    const c = box.character;
    expect(c.className).toBe(sample.className);
    expect(c.subclass).toBe(shortSubclass(sample.subclass));
    expect(c.level).toBe(sample.level);
    expect(c.ancestry).toBe(sample.ancestry);
    expect(c.community).toBe(sample.community);
    expect(c.activeWeapons.map(weapon => weapon.name)).toEqual([sample.weapon]);
    expect(c.activeArmor?.name).toBe(sample.armor);
    expect(c.hope.on).toBe(3);
    expect(c.features.length).toBeGreaterThan(0);
    expect(c.heritage.length).toBeGreaterThan(0);
    // Every automation of the sample validates and runs: no source is reported as unable to run.
    expect(sheetSources(c).problems).toEqual([]);
    expect(sheetSources(box.without).problems).toEqual([]);
    // A card goes into the (otherwise empty) loadout, of a class that has its domain.
    const card = buildSandbox(catalogs, 'domain-cards', entry.entry, fixed({ sample: sample.id, level: sample.level }));
    expect(card.character.loadout.map(item => item.name)).toEqual(['Adjust Reality']);
    expect(card.own).toHaveLength(1);
  });

  it('puts each kind of entry where it belongs', () => {
    const placed = (name: string, settings: Partial<TestSettings> = {}) => {
      const file = byName(name);
      return buildSandbox(catalogs, file.category, file.entry, fixed(settings));
    };
    expect(placed('Minor Health Potion').character.inventory.find(item => item.name === 'Minor Health Potion')?.qty).toBe(2);
    expect(placed('Chainmail Armor', { sample: 'orrin', level: 7 }).character.activeArmor?.name).toBe('Chainmail Armor');
    const subclass = catalogFiles().find(file => file.category === 'classes' && file.entry.kind === 'subclass' && file.entry.stage === 'mastery')!;
    const box = buildSandbox(catalogs, 'classes', subclass.entry, fixed());
    expect(box.character.subclass).toBe(shortSubclass(String(subclass.entry.name)));
    expect(box.character.className).toBe(subclass.entry.parent);
    expect(placed('Elf').character.ancestry).toBe('Elf');
    expect(placed('Shapeshifter').character.transformation).toBe('Shapeshifter');
  });
});

describe('the sandbox on maintained entries', () => {
  it('places every maintained entry on a sample and draws the player view without throwing', async () => {
    const counts: Record<string, number> = {};
    for (const file of catalogFiles()) {
      const where = `${file.category}/${file.stem}`;
      const box = buildSandbox(catalogs, file.category, file.entry, fixed());
      expect(box.missing, where).toEqual([]);
      expect(box.problems, where).toEqual([]);
      const view = await playerView(box);
      expect(view.rows.filter(row => row.problem), where).toEqual([]);
      for (const note of view.notes) expect(note.text, where).not.toMatch(/[{}"]|undefined/);
      counts[file.category] = (counts[file.category] ?? 0) + 1;
    }
    console.log(`CE5 player view: ${Object.values(counts).reduce((a, b) => a + b, 0)} maintained entries placed and drawn`, counts);
    // Every category is covered.
    expect(Object.keys(counts).sort()).toEqual(['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items',
      'transformations', 'weapons']);
  }, 120_000);

  it('runs every action button, roll option and chat button of a broad sample: completed or stopped with a reason in words', async () => {
    installFakeDom();
    const statuses: Record<string, number> = {};
    const count = (key: string) => { statuses[key] = (statuses[key] ?? 0) + 1; };
    // Every third entry with automation, in every category.
    const files = catalogFiles().filter(file => JSON.stringify(file.entry).includes('"rules"')).filter((_, i) => i % 3 === 0);
    for (const file of files) {
      const where = `${file.category}/${file.stem}`;
      const box = buildSandbox(catalogs, file.category, file.entry, fixed());
      const ids = idsOf(box);
      const check = (result: RunResult, kind: string) => {
        count(`${kind}:${result.status}`);
        expectExplained(result, `${where} ${kind}`);
        expectPlain(result.trace, ids, `${where} ${kind}`);
        // The chat preview is the chat's own card.
        for (const entry of result.chat) expect((renderLogEntry(entry, 'sample') as unknown as FakeElement).text(), where).toContain(box.character.name);
      };
      for (const own of box.own) for (const rule of own.source.automation.rules.filter(isSheetAction)) check(await runAction(box, own, rule), 'action');
      for (const id of Object.keys(SITUATIONS) as SituationId[]) {
        const situation = await rollSituation(box, id);
        const reacts = box.own.some(own => own.source.automation.rules.some(rule => rule.trigger.type === 'roll' && rule.trigger.phase === 'after'));
        if (!situation.views.length && !reacts) continue;
        const result = await makeRoll(box, situation, situation.views.map(view => ({ view, checked: true })), id);
        check(result, 'roll');
        if (!result.posted) continue;
        for (const view of await afterRollViews(box, result.posted))
          if (view.activation !== 'automatic') check(await runAfterRoll(box, result.posted, view), 'after');
      }
    }
    console.log(`CE5 sandbox runs over ${files.length} entries:`, statuses);
    expect(statuses['action:completed']).toBeGreaterThan(100);
    expect(statuses['roll:completed']).toBeGreaterThan(50);
    expect(statuses['after:completed']).toBeGreaterThan(5);
    expect(statuses['action:failed'] ?? 0).toBe(0);
  }, 300_000);
});

/** A test card: one button that spends Hope and reports. */
const card = (amount = 1) => ({
  id: 'test-card', name: 'Test Card', cardType: 'Ability', domain: 'Blade', level: 1, recall: 0, text: 'Spend Hope.',
  automation: { rules: [{
    id: 'r1', label: 'Test Card', trigger: { type: 'action' }, texts: { button: 'Strike', reportTitle: 'Test Card strikes' },
    steps: [{ type: 'spend', resource: { track: 'hope' }, amount }, { type: 'report', text: 'The card hums.' }],
  }] },
});

describe('runs in plain words', () => {
  it('pays, reports to the chat preview and keeps what it spent until the test starts over', async () => {
    installFakeDom();
    const box = buildSandbox(catalogs, 'domain-cards', card(), fixed());
    const [own] = box.own;
    const first = await runAction(box, own, own.source.automation.rules[0]);
    expect(first.status).toBe('completed');
    expect(text(first.trace)).toContain('Paid 1 Hope (3 → 2).');
    expect(text(first.trace)).toContain('Told the player: “The card hums.”');
    const [report] = first.chat;
    const shown = (renderLogEntry(report, 'sample') as unknown as FakeElement).text();
    expect(shown).toContain('Test Card strikes');
    expect(shown).toContain('The card hums.');
    // The sandbox keeps the Hope it spent: the next press starts from 2.
    const second = await runAction(box, own, own.source.automation.rules[0]);
    expect(text(second.trace)).toContain('Paid 1 Hope (2 → 1).');
    expect((await playerView(box)).rows[0].view!.actions[0].text).toContain('Strike');
  });

  it('stops at the step that fails, names it in words and points to it', async () => {
    const entry = card();
    entry.automation.rules[0].steps = [
      { type: 'choose', prompt: 'Which one', as: 'pick', min: 1, max: 1, options: [{ id: 'a', label: 'The first' }] },
      { type: 'spend', resource: { track: 'hope' }, amount: 9 },
    ] as never;
    const box = buildSandbox(catalogs, 'domain-cards', entry, fixed());
    const result = await runAction(box, box.own[0], box.own[0].source.automation.rules[0]);
    expect(result.status).toBe('failed');
    expect(text(result.trace)).toContain('Asked the player “Which one”: The first.');
    const last = result.trace.at(-1)!;
    expect(last.text).toBe('Stopped at step 2 (Spend 9 Hope): there is not enough to pay for it.');
    expect(last.place).toEqual({ source: '/automation', rule: '/automation/rules/0', step: '/automation/rules/0/steps/1' });
    expect(last.technical).toContain('unpayable');
  });

  it('makes a roll with the entry\'s option, folds it into the roll card and offers its chat buttons', async () => {
    installFakeDom();
    const box = buildSandbox(catalogs, 'domain-cards', byName('Cruel Precision').entry, fixed({ dice: '6' }));
    const situation = await rollSituation(box, 'weaponDamage');
    expect(situation.views.map(view => view.name)).toEqual(['Cruel Precision']);
    // The option's inline choice starts at its own default (the higher trait).
    const result = await makeRoll(box, situation, [{ view: situation.views[0], checked: true }], 'weaponDamage');
    expect(result.status).toBe('completed');
    expect(text(result.trace)).toContain('Asked the player “Damage bonus trait”: Agility.');
    expect(text(result.trace)).toContain('Added +2 to the roll.');
    expect(text(result.trace)).toContain('Rolled a d8: 6 (your fixed die).');
    const roll = result.chat.find(entry => entry.kind === 'roll') as Extract<LogEntry, { kind: 'roll' }>;
    expect(roll.m.total).toBe(8);
    // The breakdown names the option by its own applied text.
    expect(roll.m.breakdown?.map(detail => detail.label)).toContain('Cruel Precision');
    expect((renderLogEntry(roll, 'sample') as unknown as FakeElement).text()).toContain('Cruel Precision+2');
    // Unticked, the option adds nothing.
    const plain = await makeRoll(box, situation, [{ view: situation.views[0], checked: false }], 'weaponDamage');
    expect(text(plain.trace)).toContain('“Cruel Precision” was not ticked.');
    expect((plain.chat[0] as Extract<LogEntry, { kind: 'roll' }>).m.breakdown?.map(detail => detail.label)).not.toContain('Cruel Precision');
  });

  it('says in words what only happens during play', async () => {
    const file = catalogFiles().find(item => JSON.stringify(item.entry).includes('"damage.before"'))!;
    const box = buildSandbox(catalogs, file.category, file.entry, fixed());
    const view = await playerView(box);
    expect(view.notes.some(note => note.text.includes('during play'))).toBe(true);
  });
});

// --------------------------------------------------------------------------------------------------------- the tab in the editor

function host(stored: () => Record<string, unknown>): EditorHttp {
  return async (method, url): Promise<HttpResult> => {
    if (url === '/api/compendium') return { status: 200, body: { categories: [{ category: 'domain-cards', label: 'Domain cards', count: 1 }] } };
    if (method === 'GET' && url === '/api/dm/catalog/domain-cards/entries/test-card') return { status: 200, body: { id: 'test-card', revision: 'rev-1', entry: stored() } };
    return compendium(method, url);
  };
}

describe('the Test it tab', () => {
  let dom: FakeDom;
  beforeEach(() => { dom = installFakeDom(); });
  afterEach(() => { vi.unstubAllGlobals(); });

  async function testTab() {
    const editor = new EntryEditor(host(() => card()));
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    editor.useModel(new EntryModel('domain-cards', 'test-card', 'rev-1', card()));
    await root.querySelectorAll('button').find(button => button.dataset.tab === 'test')!.click();
    await editor.testReady;
    const tab = () => root.querySelector('div.ee-test')!;
    return { editor, root, tab };
  }

  it('shows the sample, the entry\'s button and runs the working copy, unsaved changes included', async () => {
    const { editor, tab } = await testTab();
    expect(tab().text()).toContain(TEST_WORDS.sampleHeading);
    expect(tab().text()).toContain('Brenna');
    const press = async () => {
      await tab().querySelectorAll('button').find(button => button.text().startsWith('Strike'))!.click();
      await editor.testReady;
      await settle();
    };
    await press();
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain('Paid 1 Hope (3 → 2).');
    expect(tab().querySelector('div.ee-test-chat')!.text()).toContain('Test Card strikes');
    // An unsaved edit: the next try uses it (and starts from a fresh sample).
    editor.current!.set('/automation/rules/0/steps/0/amount', 2);
    await editor.testReady;
    expect(tab().text()).toContain(TEST_WORDS.outdated);
    await press();
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain('Paid 2 Hope (3 → 1).');
    expect(editor.current!.dirty()).toBe(true);
  });

  it('refuses to run an entry with problems and goes to the problem', async () => {
    const { editor, root, tab } = await testTab();
    editor.current!.set('/automation/rules/0/texts/button', '');
    await editor.testReady;
    expect(tab().text()).toContain(TEST_WORDS.problemsTitle);
    expect(tab().buttons().some(button => button.text().startsWith('Strike'))).toBe(false);
    await tab().buttons(TEST_WORDS.goToProblem)[0].click();
    expect(root.querySelectorAll('button').find(button => button.dataset.tab === 'automation')!.className).toContain('active');
  });

  it('changes the sample and rebuilds it', async () => {
    const { editor, tab } = await testTab();
    const pick = tab().all().find(node => node.dataset.focus === 'test#sample')!;
    pick.value = 'orrin';
    await pick.dispatch('change');
    await editor.testReady;
    expect(tab().text()).toContain('Orrin');
    const hope = tab().all().find(node => node.dataset.focus === 'test#hope')!;
    hope.value = '5';
    await hope.dispatch('change');
    await editor.testReady;
    await tab().querySelectorAll('button').find(button => button.text().startsWith('Strike'))!.click();
    await editor.testReady;
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain('Paid 1 Hope (5 → 4).');
  });
});
