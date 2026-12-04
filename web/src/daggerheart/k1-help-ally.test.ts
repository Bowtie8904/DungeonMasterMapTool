// Help an Ally (`host-roll-modifier`): help actions, help dice, Experiences and helper armor Evasion are the `helpAlly` step and the
// `helpDie`/`helpExperiences`/`helpEvasion` declarations; the host builds the ally's help as a v2 effect whose option adds a
// `helperDie`, rolled in the ordinary roll (sent first) and pooled by the host. The host half is K1HelpAllyTest, which builds the help
// effects of the shared fixture `k1-help-ally.json` that these tests put on the sheet.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../catalog-fixtures';
import { sheetSources } from '../automation-v2/dispatch';
import { emptyBeforeRollFold, foldBeforeRoll, rollVotes, type V2CommitRequest } from '../automation-v2/surfaces';
import type { Automation } from '../automation-v2/schema';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { rollBonus, type ActiveEffect } from './engine';
import { addHelperDice, helpAllyDie } from './help-ally';
import { v2HelpAlly, v2HelpChoices, v2HelpDie, v2RollPanel } from './v2-sheet';
import { openRollDialog, type RollRequest } from './view';


type Source = { id: string; name: string; text?: string; domain?: string; level?: number; recall?: number; automation?: Automation;
  features?: Source[] };
const entries = (file: string): Source[] => liveCatalog<{ entries: Source[] }>(file).entries;
const classes = entries('classes');
const cards = entries('domain-cards');
const armor = entries('armor');
const copy = (automation: Automation | undefined) => structuredClone(automation) as Automation;

/** A helper sheet with the given live sources, with their instance IDs. */
function helper(setup: { features?: readonly string[]; cards?: readonly string[]; armor?: string }): CharacterSheet {
  const c = emptyCharacter('Helper');
  c.hope.on = 3;
  for (const id of setup.features ?? [])
    for (const feature of classes.find(entry => entry.id === id)!.features!)
      c.features.push({ name: feature.name, text: feature.text ?? '', source: 'Subclass',
        ...feature.automation && { automation: copy(feature.automation) } });
  for (const name of setup.cards ?? []) {
    const entry = cards.find(item => item.name === name)!;
    c.loadout.push({ name, domain: entry.domain!, type: 'Ability', level: entry.level!, recall: entry.recall!, text: entry.text!,
      automation: copy(entry.automation) });
  }
  if (setup.armor) {
    const entry = armor.find(item => item.name === setup.armor)!;
    c.activeArmor = { name: entry.name, tier: 2, score: 4, major: 8, severe: 16,
      automation: copy(entry.automation) };
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Marks the source use of the source with usage key `legacyKey` (its saved `source` counter). */
function spendSourceUse(c: CharacterSheet, legacyKey: string, per: string): void {
  const source = sheetSources(c).sources.find(item => item.name === legacyKey.slice(legacyKey.indexOf(':') + 1))!;
  c.automationState ??= { version: 1, sources: {} } as never;
  const record = c.automationState!.sources[source.key] ?? { source: { kind: source.kind, name: source.name } };
  c.automationState!.sources[source.key] = { ...record, counters: { source: { used: 1, per } } } as never;
}

/** What the Help an Ally dialog offers: each help's text, die, Spellcast restriction and blocker, and the standard help's die. */
async function offered(c: CharacterSheet) {
  const die = await v2HelpDie(c, {});
  return { standard: helpAllyDie(c, undefined, die), choices: (await v2HelpChoices(c, {})).map(choice => ({
    text: `${choice.name}: ${choice.label} (${choice.cost || 'no Hope cost'})`, die: helpAllyDie(c, choice, die),
    spellcastOnly: choice.spellcastOnly, blocker: choice.blocker })) };
}

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k1-help-ally.json', import.meta.url));
/** The v2 help effects the host builds (the fixture's `v2`): the standard help (a d6 from Helper), Enchanted Aid (a Spellcast-only d8)
 * and a Tactician help (a d10 with the helper's Experiences). */
const CASES = (JSON.parse(readFileSync(FIXTURE, 'utf8')) as { cases: Array<{ name: string; v2: { automation?: Automation } }> }).cases;
type HelpEffect = { automation: Automation };
const helpEffect = (name: 'standard help' | 'Enchanted Aid' | 'Tactician help') =>
  structuredClone(CASES.find(item => item.name === name)!.v2) as HelpEffect;

describe('the help effect (shared with HelpAllyRules)', () => {
  it('offers the helper die and the Experiences as one option that removes the effect', async () => {
    installFakeDom();
    const c = emptyCharacter('Ally');
    c.hope.on = 2;
    c.effects.push(helpEffect('Tactician help') as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    const panel = v2RollPanel(c, {}, { tags: ['action', 'trait:Agility'] })!;
    await panel.ready;
    expect(panel.votes()).toEqual({ balance: 1, helpers: 1 });
    const stage = await panel.stage();
    if (typeof stage === 'string') throw new Error(stage);
    expect(stage.fold.helperDice).toEqual([{ size: 10, source: 'effect:help-3' }]);
    expect(stage.request.runs[0].folded.map(op => op.type)).toEqual(['dualityDice']);
    expect(stage.request.runs[0].result.operations.map(op => op.type)).toEqual(['spend', 'removeEffect']);
    // The roll's own options never see the help on a reaction.
    const reaction = v2RollPanel(c, {}, { tags: ['reaction', 'trait:Agility'] })!;
    await reaction.ready;
    expect(reaction.votes()).toEqual({ balance: 0 });
    const spellcast = emptyCharacter('Ally');
    spellcast.effects.push(helpEffect('Enchanted Aid') as unknown as ActiveEffect);
    syncAutomationState(spellcast);
    const plain = v2RollPanel(spellcast, {}, { tags: ['action', 'trait:Agility'] })!;
    await plain.ready;
    expect(plain.votes()).toEqual({ balance: 0 });
    const spell = v2RollPanel(spellcast, {}, { tags: ['action', 'trait:Agility', 'spellcast'] })!;
    await spell.ready;
    expect(spell.votes()).toEqual({ balance: 1, helpers: 1 });
  });

  it('folds and votes a helper die as advantage that is not the roller\'s own', () => {
    const rule = helpEffect('standard help').automation.rules[0];
    expect(rollVotes([rule])).toEqual({ balance: 1, helpers: 1 });
    const fold = emptyBeforeRollFold();
    expect(foldBeforeRoll(fold, [{ type: 'dualityDice', operation: 'helperDie', size: 6, source: 'effect:help-1' }], 'Help', true)).toBeUndefined();
    expect(fold.helperDice).toEqual([{ size: 6, source: 'effect:help-1' }]);
  });

  it('adds each helper die as its own contribution and names it for the host\'s pool', () => {
    const c = emptyCharacter('Ally');
    c.effects.push(helpEffect('standard help') as unknown as ActiveEffect);
    const request = { label: 'Agility', expression: '2d12+3', contributions: [{ label: 'Hope die', expression: '1d12' }] } as RollRequest;
    addHelperDice(c, request, [{ size: 6, source: 'effect:help-1' }], true, []);
    expect(request).toMatchObject({ expression: '2d12+3+1d6', advantagePool: { labels: ['Help from Helper'], sourceKeys: ['effect:help-1'] } });
    expect(request.contributions!.at(-1)).toEqual({ label: 'Help from Helper', expression: '1d6',
      notes: [{ label: 'Help an Ally', impact: 'Only the highest advantage die counts' }] });
    const cancelled = { label: 'Agility', expression: '2d12+3' } as RollRequest;
    addHelperDice(c, cancelled, [{ size: 6, source: 'effect:help-1' }], false, []);
    expect(cancelled.expression).toBe('2d12+3');
    expect(cancelled.contributions).toEqual([{ label: 'Help from Helper', expression: '0',
      notes: [{ label: 'Help an Ally', impact: 'Advantage cancelled or declined; help consumed' }] }]);
  });
});

// ---- the expected results ----
/** The roller's own Advantage contribution the roll dialog sends beside the help. */
const EXPECTED_ADVANTAGE: Record<string, unknown> = { 'help alone': [], 'help beside the roller\'s own advantage': [{ label: 'Advantage', expression: '1d6' }],
  'help declined (a Normal roll)': [] };
/** The Help an Ally dialog with 0 and 1 HP marked: the standard help's die and each help with its die, restriction and blocker. */
const help = (text: string, die: number, extra: Record<string, unknown> = {}) => ({ text, die, spellcastOnly: false, ...extra });
const same = (offer: unknown) => [offer, offer];
const epic = help('Epic Poetry: Help an Ally: roll d10 advantage (1 Hope)', 10);
const eloquent = help('Eloquent: Help an Ally without spending Hope (no Hope cost)', 6);
const loveGuard = help('Love Guard: Helper: spent Hope to help an ally (1 Hope)', 6);
const EXPECTED_OFFERED: Record<string, unknown[]> = {
  'Epic Poetry': same({ standard: 10, choices: [epic] }),
  'Enchanted Aid with its swap used': same({ standard: 6, choices: [help('Enchanted Aid: Help an Ally: d8 (1 Hope)', 8, { spellcastOnly: true })] }),
  Eloquent: same({ standard: 6, choices: [eloquent] }),
  'Eloquent used': same({ standard: 6, choices: [{ ...eloquent, blocker: 'No uses left this session' }] }),
  'Love Guard': same({ standard: 6, choices: [loveGuard] }),
  'Love Guard used': same({ standard: 6, choices: [{ ...loveGuard, blocker: 'No uses left this scene' }] }),
  'Runic Adrenaline and Tactician': [{ standard: 6, choices: [] }, { standard: 8, choices: [] }],
};

describe('the roll dialog with a help effect (sent first)', () => {
  const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');

  async function roll(choose: (dialog: FakeElement) => Promise<void>) {
    const { body } = installFakeDom();
    const c = emptyCharacter('Ally');
    c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
    c.effects.push(helpEffect('standard help') as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (_request: V2CommitRequest) => true);
    const v2 = Object.assign((tags: string[]) => v2RollPanel(c, { commit }, { tags }), { rollInput: (tags: string[]) => ({ tags }) });
    openRollDialog(body as unknown as HTMLElement, c, 'Agility', [{ label: 'Agility', expression: '3' }], rollBonus(c, ['action', 'trait:Agility']),
      request => { rolls.push(request); return true; }, () => {}, ['action', 'trait:Agility'], undefined, undefined, undefined, false,
      undefined, undefined, undefined, 0, undefined, undefined, undefined, undefined, undefined, undefined, undefined, () => true, v2);
    await settle();
    const dialog = backdrop(body)!;
    await choose(dialog);
    await settle();
    await dialog.buttons('Roll to chat')[0].click();
    await settle();
    return { request: rolls[0], commits: commit.mock.calls.map(call => call[0]) };
  }
  const button = (dialog: FakeElement, prefix: string) => dialog.buttons().find(item => item.text().startsWith(prefix))!;

  it.each([
    ['help alone', async () => {}, '2d12+3', true],
    ['help beside the roller\'s own advantage', async (dialog: FakeElement) => {
      await dialog.querySelectorAll('input').find(item => item.ariaLabel === 'Also roll your own advantage die')!.toggle(true);
    }, '2d12+1d6+3', true],
    ['help declined (a Normal roll)', async (dialog: FakeElement) => { await button(dialog, 'Normal').click(); }, '2d12+3', false],
  ] as const)('%s', async (_name, choose, expression, advantage) => {
    const modern = await roll(choose);
    // The v2 roll carries the help die itself (the host pools it), and removes the help once sent.
    expect(modern.request.expression).toBe(advantage ? `${expression}+1d6` : expression);
    expect(modern.request.hostOptions).toBeUndefined();
    expect(modern.request.advantagePool).toEqual({ labels: ['Help from Helper'], sourceKeys: ['effect:help-1'] });
    expect(modern.request.contributions!.filter(part => part.label === 'Advantage'))
      .toEqual(EXPECTED_ADVANTAGE[_name]);
    expect(modern.commits.flatMap(request => request.runs).flatMap(run => run.result.operations).map(op => op.type)).toEqual(['removeEffect']);
  });
});

describe('the Help an Ally dialog of the live sources', () => {
  it.each([
    ['Epic Poetry', { features: ['bard-wordsmith-mastery'] }, undefined],
    ['Enchanted Aid with its swap used', { features: ['sorcerer-primal-origin-specialization'] }, ['feat:Enchanted Aid', 'longRest']],
    ['Eloquent', { features: ['bard-wordsmith-specialization'] }, undefined],
    ['Eloquent used', { features: ['bard-wordsmith-specialization'] }, ['feat:Eloquent', 'session']],
    ['Love Guard', { armor: 'Love Guard' }, undefined],
    ['Love Guard used', { armor: 'Love Guard' }, ['armor:Love Guard', 'scene']],
    ['Runic Adrenaline and Tactician', { cards: ['Runic Adrenaline', 'Tactician'] }, undefined],
  ] as const)('%s', async (name, setup, used) => {
    for (const marked of [0, 1]) {
      const c = helper(setup);
      c.hp.on = marked;
      if (used) spendSourceUse(c, used[0], used[1]);
      expect(await offered(c), `${marked} HP marked`).toEqual(EXPECTED_OFFERED[name][marked]);
    }
  });

  it('Runic Adrenaline raises the standard help to a d8 only with HP marked', async () => {
    const c = helper({ cards: ['Runic Adrenaline'] });
    expect((await offered(c)).standard).toBe(6);
    c.hp.on = 1;
    expect((await offered(c)).standard).toBe(8);
  });

  it('commits a v2 help with the ally named and no report of its own', async () => {
    for (const [setup, operations] of [
      [{ features: ['bard-wordsmith-mastery'] }, ['spend', 'helpAlly']],
      [{ armor: 'Love Guard' }, ['spend', 'helpAlly']],
      [{ features: ['bard-wordsmith-specialization'] }, ['use', 'helpAlly']],
    ] as const) {
      const c = helper(setup);
      const commit = vi.fn(async (_request: V2CommitRequest) => true);
      const [choice] = await v2HelpChoices(c, { commit });
      expect(await v2HelpAlly(c, { commit }, choice, 'ally-1')).toBeUndefined();
      const request = commit.mock.calls[0][0];
      expect(request.reports).toEqual([]);
      const ops = request.runs.flatMap(run => run.result.operations);
      expect(ops.map(op => op.type)).toEqual(operations);
      expect(ops.at(-1)).toMatchObject({ type: 'helpAlly', die: choice.die, ally: 'ally-1', source: choice.source });
    }
  });
});
