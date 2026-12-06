// The "Test it" tab, over the test catalogs. The sample characters build from the catalogs with valid automation; every catalog
// entry can be placed on a sample and drawn as the player sees it; the action buttons, roll options and chat buttons of every
// entry run in the sandbox with first answers and fixed dice, completing or saying in words why they stopped; the chat
// preview is the chat's own card; the trace names no ids and shows no JSON; and the tab always tries the editor's working copy.
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { renderLogEntry, type LogEntry } from '../chat';
import { sheetSources } from '../daggerheart/automation/dispatch';
import { isSheetAction } from '../daggerheart/automation/surfaces';
import { installFakeDom, settle, type FakeDom, type FakeElement } from '../test-support/fake-dom';
import { SITUATIONS, TEST_WORDS, type SituationId } from './editor-words';
import { EntryEditor } from './entry-editor';
import type { EditorHttp, HttpResult } from './host-api';
import { EntryModel } from './model';
import { rulesOf, type EntryFile as CatalogFile } from '../test-support/catalog-rules';
import { testCatalog, testCatalogFiles as catalogFiles } from '../test-support/test-catalogs';
import { isObject } from '../core/util/json';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';
import { afterRollViews, playerView, type RunResult, type TraceEntry } from './test-results';
import { makeRoll, rollSituation, runAction, runAfterRoll } from './test-run';
import {
  buildSandbox, defaultSettings, loadTestCatalogs, rollerOf, sandboxContext, type Sandbox, type TestCatalogs, type TestSettings,
} from './test-sandbox';
import { SAMPLE_CHARACTERS } from './test-samples';
import { shortSubclass } from '../daggerheart/rules';

const compendium: EditorHttp = async (_method, url) => {
  const match = /^\/api\/compendium\/([^/]+)$/.exec(url);
  return match ? { status: 200, body: testCatalog(decodeURIComponent(match[1])) } : { status: 404, body: { error: 'Not found' } };
};

let catalogs: TestCatalogs;
beforeAll(async () => { catalogs = await loadTestCatalogs(compendium); }, 60_000);

const fixed = (settings: Partial<TestSettings> = {}): TestSettings => ({ ...defaultSettings(), dice: '6 5 4 3 2 1 6 5 4 3 2 1', ...settings });
const byId = (category: string, id: string): CatalogFile => catalogFiles().find(file => file.category === category && file.stem === id)!;
const catalogNames = (category: string) => testCatalog(category).entries.map(entry => entry.name);
/** The trace line of a Hope payment (the track's name is a shared text). */
const paid = (amount: number, from: number, to: number) => `Paid ${amount} ${sharedPlural('track.hope', amount)} (${from} → ${to}).`;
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
  // The samples name their class, subclass, ancestry, community, weapon and armor (test-samples.ts); a catalog without those
  // names, as the test catalogs, gets the first fitting entry of each, and the sample still builds with valid automation.
  it.each(SAMPLE_CHARACTERS.map(sample => [sample.name, sample] as const))('%s builds from the catalogs with valid automation', (_name, sample) => {
    const entry = byId('domain-cards', 'test-pool-card');
    const weapon = byId('weapons', 'test-blade');
    const box = buildSandbox(catalogs, 'weapons', weapon.entry, fixed({ sample: sample.id, level: sample.level }));
    const c = box.character;
    expect(catalogNames('classes')).toContain(c.className);
    expect(catalogNames('classes').map(name => shortSubclass(name))).toContain(c.subclass);
    expect(c.level).toBe(sample.level);
    expect(catalogNames('ancestries')).toContain(c.ancestry);
    expect(catalogNames('communities')).toContain(c.community);
    expect(c.activeWeapons.map(item => item.name)).toEqual([weapon.entry.name]);
    expect(catalogNames('armor')).toContain(c.activeArmor?.name);
    expect(c.hope.on).toBe(3);
    expect(c.features.length).toBeGreaterThan(0);
    expect(c.heritage.length).toBeGreaterThan(0);
    // Every automation of the sample validates and runs: no source is reported as unable to run.
    expect(sheetSources(c).problems).toEqual([]);
    expect(sheetSources(box.without).problems).toEqual([]);
    // A card goes into the (otherwise empty) loadout, of a class that has its domain.
    const card = buildSandbox(catalogs, 'domain-cards', entry.entry, fixed({ sample: sample.id, level: sample.level }));
    expect(card.character.loadout.map(item => item.name)).toEqual([entry.entry.name]);
    expect(card.own).toHaveLength(1);
  });

  it('puts each kind of entry where it belongs', () => {
    const placed = (category: string, id: string, settings: Partial<TestSettings> = {}) => {
      const file = byId(category, id);
      return buildSandbox(catalogs, file.category, file.entry, fixed(settings));
    };
    expect(placed('consumables', 'test-healing-draught').character.inventory.find(item => item.name === 'Test Healing Draught')?.qty).toBe(2);
    expect(placed('armor', 'test-armor', { sample: 'orrin', level: 7 }).character.activeArmor?.name).toBe('Test Armor');
    const subclass = catalogFiles().find(file => file.category === 'classes' && file.entry.kind === 'subclass' && file.entry.stage === 'mastery')!;
    const box = buildSandbox(catalogs, 'classes', subclass.entry, fixed());
    expect(box.character.subclass).toBe(shortSubclass(String(subclass.entry.name)));
    expect(box.character.className).toBe(subclass.entry.parent);
    expect(placed('ancestries', 'test-other-ancestry').character.ancestry).toBe('Test Other Ancestry');
    expect(placed('transformations', 'test-transformation').character.transformation).toBe('Test Transformation');
  });
});

describe('the sandbox on catalog entries', () => {
  it('places every test catalog entry on a sample and draws the player view without throwing', async () => {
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
    // Every category is covered.
    expect(Object.keys(counts).sort()).toEqual(['ancestries', 'armor', 'classes', 'communities', 'consumables', 'domain-cards', 'items',
      'transformations', 'weapons']);
  }, 120_000);

  it('runs every action button, roll option and chat button of every entry: completed or stopped with a reason in words', async () => {
    installFakeDom();
    const statuses: Record<string, number> = {};
    const count = (key: string) => { statuses[key] = (statuses[key] ?? 0) + 1; };
    // Every entry with automation, in every category. The step zoo is left out: its steps hold the editor's new-step defaults,
    // not something a player presses (it is placed and drawn above).
    const files = catalogFiles().filter(file => JSON.stringify(file.entry).includes('"rules"') && !file.stem.startsWith('test-step-zoo-'));
    for (const file of files) {
      const where = `${file.category}/${file.stem}`;
      const box = buildSandbox(catalogs, file.category, file.entry, fixed());
      const ids = idsOf(box);
      // A source that binds a pool another source declares has nothing to spend on a sample without that source: its runs stop
      // with the reason in words, but are not counted as failures of the sandbox.
      const borrowsPool = JSON.stringify(file.entry).includes('"bindPool"');
      const check = (result: RunResult, kind: string) => {
        count(`${kind}:${result.status}${borrowsPool && result.status === 'failed' ? ' (pool of another source)' : ''}`);
        expectExplained(result, `${where} ${kind}`);
        expectPlain(result.trace, ids, `${where} ${kind}`);
        // The chat preview is the chat's own card.
        // (A roll of the ally, for an entry that reacts to other characters' rolls, is the ally's card.)
        for (const entry of result.chat) expect((renderLogEntry(entry, 'sample') as unknown as FakeElement).text(), where)
          .toContain(entry.kind === 'roll' && entry.m.actorId === 'ally' ? box.ally.name : box.character.name);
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
    expect(statuses['action:completed']).toBeGreaterThan(0);
    expect(statuses['roll:completed']).toBeGreaterThan(0);
    expect(statuses['after:completed']).toBeGreaterThan(0);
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
    expect(text(first.trace)).toContain(paid(1, 3, 2));
    expect(text(first.trace)).toContain('Told the player: “The card hums.”');
    const [report] = first.chat;
    const shown = (renderLogEntry(report, 'sample') as unknown as FakeElement).text();
    expect(shown).toContain('Test Card strikes');
    expect(shown).toContain('The card hums.');
    // The sandbox keeps the Hope it spent: the next press starts from 2.
    const second = await runAction(box, own, own.source.automation.rules[0]);
    expect(text(second.trace)).toContain(paid(1, 2, 1));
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
    const box = buildSandbox(catalogs, 'domain-cards', byId('domain-cards', 'test-picked-trait-card').entry, fixed({ dice: '6' }));
    const situation = await rollSituation(box, 'weaponDamage');
    expect(situation.views.map(view => view.name)).toEqual(['Test Picked Trait']);
    // The option's inline choice starts at its own default (the higher trait).
    const traits = Object.fromEntries(box.character.traits.map(trait => [trait.name, trait.mod]));
    const trait = traits.Finesse >= traits.Agility ? 'Finesse' : 'Agility';
    const bonus = traits[trait];
    const weapon = box.character.activeWeapons[0];
    const result = await makeRoll(box, situation, [{ view: situation.views[0], checked: true }], 'weaponDamage');
    expect(result.status).toBe('completed');
    expect(text(result.trace)).toContain(`Asked the player “Damage bonus trait”: ${trait}.`);
    expect(text(result.trace)).toContain(`Added +${bonus} to the roll.`);
    expect(text(result.trace)).toMatch(/Rolled an? d\d+: 6 \(your fixed die\)\./);
    const roll = result.chat.find(entry => entry.kind === 'roll') as Extract<LogEntry, { kind: 'roll' }>;
    // The fixed die, the option's bonus and the weapon's own flat bonus ("d8+1").
    expect(roll.m.total).toBe(6 + bonus + Number(/([+-]\d+)\s*$/.exec(weapon.damage)?.[1] ?? 0));
    // The breakdown names the option by its own applied text.
    expect(roll.m.breakdown?.map(detail => detail.label)).toContain('Test Picked Trait');
    // The breakdown opens on a click on the roll.
    vi.stubGlobal('window', { innerWidth: 800, innerHeight: 700 });
    const area = (renderLogEntry(roll, 'sample') as unknown as FakeElement).querySelector('.roll-area')!;
    await area.click();
    expect(area.querySelector('.roll-breakdown')!.text()).toContain(`Test Picked Trait+${bonus}`);
    // Unticked, the option adds nothing.
    const plain = await makeRoll(box, situation, [{ view: situation.views[0], checked: false }], 'weaponDamage');
    expect(text(plain.trace)).toContain('“Test Picked Trait” was not ticked.');
    expect((plain.chat[0] as Extract<LogEntry, { kind: 'roll' }>).m.breakdown?.map(detail => detail.label)).not.toContain('Test Picked Trait');
  });

  it('says in words what only happens during play', async () => {
    const file = catalogFiles().find(item => JSON.stringify(item.entry).includes('"damage.before"'))!;
    const box = buildSandbox(catalogs, file.category, file.entry, fixed());
    const view = await playerView(box);
    expect(view.notes.some(note => note.text.includes('during play'))).toBe(true);
  });
});

// --------------------------------------------------------------------------------------------------------- rolls of an ally

// The ally's roll in chat, as the sample's sheet sees it: the entry's buttons for other characters' rolls show on it, its
// condition is checked part by part in the trace, and pressing a button runs on the sample with its effect on the ally's roll card.
const rollEntry = (result: RunResult) => result.chat.find(entry => entry.kind === 'roll') as Extract<LogEntry, { kind: 'roll' }>;
const optional = async (box: Sandbox, posted: NonNullable<RunResult['posted']>) =>
  (await afterRollViews(box, posted)).filter(view => view.activation !== 'automatic');

describe('behaviours for other characters\' rolls', () => {
  const TURNER = 'test-ally-fear-turner-card';
  const turner = (dice = '3 8') => buildSandbox(catalogs, 'domain-cards', byId('domain-cards', TURNER).entry, fixed({ dice }));
  const OFFER = '“Test Fear Turner: change Fear into Hope”';

  it('an ally\'s Fear into Hope: the ally rolls with Fear, the button shows, and pressing it turns the roll into Hope and spends the use', async () => {
    installFakeDom();
    const box = turner();
    // The entry only reacts to an ally's roll: the ally makes the roll by itself, without the entry's options.
    expect(box.audiences).toEqual({ own: false, others: true });
    expect(rollerOf(box)).toBe('ally');
    const situation = await rollSituation(box, 'action');
    expect(situation.roller).toBe('ally');
    expect(situation.views).toEqual([]);
    const result = await makeRoll(box, situation, [], 'action');
    expect(result.status).toBe('completed');
    const roll = rollEntry(result);
    expect(roll.m.from).toBe(box.ally.name);
    expect(roll.m.rolls).toEqual(expect.arrayContaining([3, 8]));
    expect(text(result.trace)).toContain(`${box.ally.name}, an ally of ${box.character.name}, made`);
    expect(text(result.trace)).toContain(`${OFFER} is offered on the roll in chat. In play, ${box.character.name} sees this button on ${box.ally.name}’s roll.`);
    const views = await optional(box, result.posted!);
    expect(views.map(view => view.rule.id)).toEqual(['trigger-hope']);
    expect(views[0].blocker).toBeUndefined();
    // Pressing it: the sample (the holder) spends the use, and the roll in chat now counts as rolled with Hope.
    const after = await runAfterRoll(box, result.posted!, views[0]);
    expect(after.status, text(after.trace)).toBe('completed');
    expect(text(after.trace)).toContain('Used it: 1 of 1 uses taken.');
    expect(text(after.trace)).toContain(TEST_WORDS.op.withHope);
    expect(text(after.trace)).toContain('The roll in the chat preview now counts as rolled with Hope.');
    expect(after.rollUpdate?.id).toBe(roll.m.id);
    expect(after.rollUpdate?.outcome).toBe('hope');
    const before = (renderLogEntry(roll, 'sample') as unknown as FakeElement).text();
    const shown = (renderLogEntry({ kind: 'roll', m: after.rollUpdate! }, 'sample') as unknown as FakeElement).text();
    expect(before).toContain(sharedText('roll.outcome.fear'));
    expect(shown).toContain(sharedText('roll.outcome.hope'));
    expect(after.posted?.roll.outcome).toBe('hope');
    // The use is spent: on the next roll with Fear the button is gone, and the trace says why.
    const again = await makeRoll(box, await rollSituation(box, 'action'), [], 'action');
    expect(await optional(box, again.posted!)).toEqual([]);
    expect(text(again.trace)).toContain(`${OFFER} is not offered: no uses are left.`);
  });

  it('an ally\'s Fear into Hope: with a Hope result the button is hidden and the trace says which condition stopped it', async () => {
    const box = turner('8 3');
    const result = await makeRoll(box, await rollSituation(box, 'action'), [], 'action');
    expect(await optional(box, result.posted!)).toEqual([]);
    const reasons = result.trace.filter(entry => entry.text.startsWith(`${OFFER} is not offered`));
    expect(reasons.map(entry => entry.text)).toEqual([
      `${OFFER} is not offered: checked “only if the roll is with Fear”: no.`]);
    expect(reasons[0].tone).toBe('stop');
    expect(reasons[0].place).toEqual({ source: '/automation', rule: '/automation/rules/2' });
    expectPlain(result.trace, idsOf(box), TURNER);
    // A critical success (doubles) stops it at its "not critical" part.
    const crit = turner('5 5');
    const doubles = await makeRoll(crit, await rollSituation(crit, 'action'), [], 'action');
    expect(text(doubles.trace)).toMatch(/is not offered: checked “only if .*critical.*”: no\./);
    // A damage roll is another kind of roll.
    const damage = await makeRoll(box, await rollSituation(box, 'weaponDamage'), [], 'weaponDamage');
    expect(text(damage.trace)).toContain(`${OFFER} is not offered: it is for “After an ally makes an action roll”, and this is another kind of roll.`);
  });

  it('offers "Who rolls" when the entry reacts to both, and says on the own roll why an ally-only button is missing', async () => {
    const both = {
      id: 'both-card', name: 'Both Card', cardType: 'Ability', domain: 'Blade', level: 1, recall: 0, text: 'Mine and theirs.',
      automation: { rules: [
        { id: 'mine', label: 'Mine', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', audience: 'self' },
          texts: { chatButton: 'Mine', reportTitle: 'Mine' }, steps: [{ type: 'report', text: 'Mine.' }] },
        { id: 'theirs', label: 'Theirs', trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'optional', audience: 'otherPlayer' },
          texts: { chatButton: 'Theirs', reportTitle: 'Theirs' }, steps: [{ type: 'report', text: 'Theirs.' }] },
      ] },
    };
    const self = buildSandbox(catalogs, 'domain-cards', both, fixed());
    expect(self.audiences).toEqual({ own: true, others: true });
    expect(rollerOf(self)).toBe('self');
    const own = await makeRoll(self, await rollSituation(self, 'action'), [], 'action');
    expect((await optional(self, own.posted!)).map(view => view.rule.id)).toEqual(['mine']);
    expect(text(own.trace)).toContain(`“Theirs” is not offered: it is for “After another player makes an action roll”, and ${self.character.name} made this roll. Choose “${self.ally.name}, an ally” under “Who rolls” to try it.`);
    const ally = buildSandbox(catalogs, 'domain-cards', both, fixed({ roller: 'ally' }));
    expect(rollerOf(ally)).toBe('ally');
    const theirs = await makeRoll(ally, await rollSituation(ally, 'action'), [], 'action');
    const views = await optional(ally, theirs.posted!);
    expect(views.map(view => view.rule.id)).toEqual(['theirs']);
    expect((await runAfterRoll(ally, theirs.posted!, views[0])).status).toBe('completed');
  });

  it('shows the button of every catalog behaviour for other characters\' rolls on a fixed-dice roll that meets its condition', async () => {
    const DICE = ['3 8', '8 3', '5 5', '2 11', '11 2', '12 12', '1 1'];
    const found: Array<{ where: string; rule: string; on: string; shown?: string }> = [];
    for (const file of catalogFiles()) {
      const rules = rulesOf(file).filter(item => !item.nested && isObject(item.rule.trigger) && item.rule.trigger.type === 'roll'
        && item.rule.trigger.phase === 'after' && item.rule.trigger.activation !== 'automatic'
        && ['ally', 'otherPlayer', 'any'].includes(String(item.rule.trigger.audience)));
      if (!rules.length) continue;
      for (const { rule } of rules) {
        const row: (typeof found)[number] = { where: `${file.category}/${file.stem}`, rule: String(rule.id), on: String((rule.trigger as Record<string, unknown>).on) };
        found.push(row);
        search: for (const dice of DICE) for (const id of Object.keys(SITUATIONS) as SituationId[]) {
          const box = buildSandbox(catalogs, file.category, file.entry, fixed({ dice, roller: 'ally' }));
          const result = await makeRoll(box, await rollSituation(box, id), [], id);
          if (!result.posted) continue;
          const views = await optional(box, result.posted);
          const view = views.find(item => item.rule.id === rule.id);
          if (!view) continue;
          // Pressing it runs on the sample (the holder): completed, or stopped with a reason in words.
          const pressed = await runAfterRoll(box, result.posted, view);
          expectExplained(pressed, `${row.where} ${row.rule}`);
          expectPlain(pressed.trace, idsOf(box), `${row.where} ${row.rule}`);
          row.shown = `${SITUATIONS[id]} with ${dice}, pressed: ${pressed.status}`;
          break search;
        }
      }
    }
    expect(found.map(row => row.where)).toContain(`domain-cards/${TURNER}`);
    expect(found.filter(row => !row.shown)).toEqual([]);
  }, 300_000);
});

// --------------------------------------------------------------------------------------------------------- the tab in the editor

function host(stored: () => Record<string, unknown>, category = 'domain-cards', id = 'test-card'): EditorHttp {
  return async (method, url): Promise<HttpResult> => {
    if (url === '/api/compendium') return { status: 200, body: { categories: [{ category, label: category, count: 1 }] } };
    if (method === 'GET' && url === `/api/dm/catalog/${category}/entries/${id}`) return { status: 200, body: { id, revision: 'rev-1', entry: stored() } };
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
      await tab().querySelectorAll('button').find(button => button.text().includes('Strike'))!.click();
      await editor.testReady;
      await settle();
    };
    await press();
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain(paid(1, 3, 2));
    expect(tab().querySelector('div.ee-test-chat')!.text()).toContain('Test Card strikes');
    // An unsaved edit: the next try uses it (and starts from a fresh sample).
    editor.current!.set('/automation/rules/0/steps/0/amount', 2);
    await editor.testReady;
    expect(tab().text()).toContain(TEST_WORDS.outdated);
    await press();
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain(paid(2, 3, 1));
    expect(editor.current!.dirty()).toBe(true);
  });

  it('refuses to run an entry with problems and goes to the problem', async () => {
    const { editor, root, tab } = await testTab();
    editor.current!.set('/automation/rules/0/texts/button', '');
    await editor.testReady;
    expect(tab().text()).toContain(TEST_WORDS.problemsTitle);
    expect(tab().buttons().some(button => button.text().includes('Strike'))).toBe(false);
    await tab().buttons(TEST_WORDS.goToProblem)[0].click();
    expect(root.querySelectorAll('button').find(button => button.dataset.tab === 'automation')!.className).toContain('active');
  });

  it('lets an ally roll for an entry that reacts to an ally\'s roll, shows its chat button and its effect on the card', async () => {
    const id = 'test-ally-fear-turner-card';
    const turner = () => structuredClone(byId('domain-cards', id).entry);
    const editor = new EntryEditor(host(turner, 'domain-cards', id));
    await editor.start();
    const root = editor.element as unknown as FakeElement;
    dom.body.append(root);
    editor.useModel(new EntryModel('domain-cards', id, 'rev-1', turner()));
    await root.querySelectorAll('button').find(button => button.dataset.tab === 'test')!.click();
    await editor.testReady;
    const tab = () => root.querySelector('div.ee-test')!;
    expect(tab().text()).toContain('This entry reacts to other characters’ rolls, so Kestrel, an ally of Brenna, makes the roll here.');
    const dice = tab().all().find(node => node.dataset.focus === 'test#dice')!;
    dice.value = '3 8';
    await dice.dispatch('input');
    await tab().all().find(node => node.dataset.focus === 'test#roll')!.click();
    await editor.testReady;
    await settle();
    const chat = () => tab().querySelector('div.ee-test-chat')!.text();
    expect(chat()).toContain('Kestrel');
    expect(chat()).toContain(sharedText('roll.outcome.fear'));
    expect(tab().text()).toContain('In play, Brenna sees these buttons on Kestrel’s roll in chat.');
    const button = () => tab().querySelectorAll('button').find(item => item.text().startsWith('Test Fear Turner: change Fear into Hope'));
    expect(button()).toBeDefined();
    await button()!.click();
    await editor.testReady;
    await settle();
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain('Used it: 1 of 1 uses taken.');
    expect(chat()).toContain(sharedText('roll.outcome.hope'));
    expect(chat()).not.toContain(sharedText('roll.outcome.fear'));
    // Now with Hope and its use spent, the button is gone.
    expect(button()).toBeUndefined();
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
    await tab().querySelectorAll('button').find(button => button.text().includes('Strike'))!.click();
    await editor.testReady;
    expect(tab().querySelector('ol.ee-test-steps')!.text()).toContain(paid(1, 5, 4));
  });
});

describe('Test it: picking allies', () => {
  it('offers the sample\'s ally as a connected party member (the Test Bond Card, built as the presets build it)', async () => {
    const card = structuredClone(byId('domain-cards', 'test-bond-card').entry);
    card.automation = { rules: [
      { id: 'limit', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'uses', max: 1, per: 'longRest' }] },
      { id: 'bond', label: 'Test Bond Card', trigger: { type: 'action' }, steps: [
        { type: 'use', counter: 'uses' },
        { type: 'selectTargets', prompt: 'Choose allies', from: 'connectedParty', includeSelf: false, min: 1, max: 1, as: 'targets' },
        { type: 'forEach', collection: { expr: 'results.targets' }, item: 'target', maxIterations: 10, steps: [
          { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 3, target: { expr: 'locals.target' } }] },
        { type: 'change', operation: 'gain', resource: { track: 'hope' }, amount: 3 }],
        texts: { button: 'Test Bond Card', reportTitle: 'Test Bond Card' } },
    ] };
    const box = buildSandbox(catalogs, 'domain-cards', card, fixed());
    const own = box.own[0];
    const rule = own.source.automation.rules.find(item => item.id === 'bond')!;
    const hope = (id: string) => (box.state ?? sandboxContext(box).state).actors[id].tracks.hope as unknown as { current: number; max: number };
    const before = { self: hope(sandboxContext(box).actor), ally: hope('ally') };
    const result = await runAction(box, own, rule);
    expect(result.status, text(result.trace)).toBe('completed');
    const self = sandboxContext(box).actor;
    expect(before.self.current + 3).toBeLessThanOrEqual(before.self.max);
    expect(hope(self).current).toBe(before.self.current + 3);
    expect(hope('ally').current).toBe(Math.min(before.ally.current + 3, before.ally.max));
    // Once per long rest: a second press is blocked with its reason.
    const again = await runAction(box, own, rule);
    expect(again.status).not.toBe('completed');
  });
});

describe('Test it: an option once active', () => {
  // The card's "active - no cost" option requires the effect the button applies, and is offered once it is present.
  it.each([['test-charged-strike-card', 'option-charge-active', 'option-charge']])(
    'offers the no-cost option of %s on the next attack after the button made it active', async (id, active, paid) => {
      const box = buildSandbox(catalogs, 'domain-cards', byId('domain-cards', id).entry, fixed());
      const own = box.own[0];
      const before = await rollSituation(box, 'attack');
      expect(before.views.map(view => view.rule.id)).toContain(paid);
      expect(before.views.map(view => view.rule.id)).not.toContain(active);
      const pressed = await runAction(box, own, own.source.automation.rules.find(rule => rule.id === 'action-use')!);
      expect(pressed.status, text(pressed.trace)).toBe('completed');
      const after = await rollSituation(box, 'attack');
      expect(after.views.map(view => view.rule.id)).toContain(active);
      expect(after.views.map(view => view.rule.id)).not.toContain(paid);
    });
});
