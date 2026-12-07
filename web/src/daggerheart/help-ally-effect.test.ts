// Help an Ally (`host-roll-modifier`): help actions, help dice, Experiences and helper armor Evasion are the `helpAlly` step and the
// `helpDie`/`helpExperiences`/`helpEvasion` declarations; the host builds the ally's help as an effect whose option adds a
// `helperDie`, rolled in the ordinary roll (sent first) and pooled by the host. The host half is K1HelpAllyTest, which builds the help
// effects of the shared fixture `help-ally-effects.json` that these tests put on the sheet.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sheetSources } from './automation/dispatch';
import { emptyBeforeRollFold, foldBeforeRoll, rollVotes, type CommitRequest } from './automation/surfaces';
import type { Automation } from '../automation/schema';
import { FakeElement, installFakeDom, settle } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { rollBonus, type ActiveEffect } from './engine';
import { addHelperDice, helpAllyDie } from './help-ally';
import { buildRollPanel } from './sheet/roll-panel';
import { sharedText } from './text-catalog';
import { openRollDialog, type RollRequest } from './view';
import { runHelpAlly, helpChoices, largestHelpDie } from './sheet/sheet-actions';


type Rule = { id: string; label?: string; steps: Array<{ type: string; die?: number; per?: string; spellcastOnly?: boolean }> };
type Source = { id: string; name: string; text?: string; domain?: string; level?: number; recall?: number; automation?: Automation };
const copy = (automation: Automation | undefined) => structuredClone(automation) as Automation;
const rulesOf = (source: Source) => (source.automation as unknown as { rules: Rule[] }).rules;

/** The test help sources: a passive help die with a costed help action, a free help with a use per session, a Spellcast-only help,
 * an armor help with a use per scene (and helper Evasion), and a passive help die only while an HP is marked. */
const HELP_DIE = testEntry<Source>('domain-cards', 'test-help-die-card');
const FREE = testEntry<Source>('domain-cards', 'test-free-help-card');
const SPELLCAST = testEntry<Source>('domain-cards', 'test-spellcast-help-card');
const WOUNDED = testEntry<Source>('domain-cards', 'test-wounded-help-die-card');
const ARMOR = testEntry<Source>('armor', 'test-help-armor');

/** A helper sheet with the given test sources, with their instance IDs. */
function helper(setup: { cards?: readonly Source[]; armor?: Source }): CharacterSheet {
  const c = emptyCharacter('Helper');
  c.hope.on = 3;
  for (const entry of setup.cards ?? [])
    c.loadout.push({ name: entry.name, domain: entry.domain!, type: 'Ability', level: entry.level!, recall: entry.recall!, text: entry.text!,
      automation: copy(entry.automation) });
  if (setup.armor)
    c.activeArmor = { name: setup.armor.name, tier: 2, score: 4, major: 8, severe: 16, automation: copy(setup.armor.automation) };
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Marks the source use of the source named `name` (its saved `source` counter). */
function spendSourceUse(c: CharacterSheet, name: string, per: string): void {
  const source = sheetSources(c).sources.find(item => item.name === name)!;
  c.automationState ??= { version: 1, sources: {} } as never;
  const record = c.automationState!.sources[source.key] ?? { source: { kind: source.kind, name: source.name } };
  c.automationState!.sources[source.key] = { ...record, counters: { source: { used: 1, per } } } as never;
}

/** What the Help an Ally dialog offers: each help's source, label, die, Spellcast restriction, blocker and whether it costs anything,
 * and the standard help's die. */
async function offered(c: CharacterSheet) {
  const die = await largestHelpDie(c, {});
  return { standard: helpAllyDie(c, undefined, die), choices: (await helpChoices(c, {})).map(choice => ({
    name: choice.name, label: choice.label, costs: !!choice.cost, die: helpAllyDie(c, choice, die),
    spellcastOnly: choice.spellcastOnly, blocker: choice.blocker })) };
}

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/help-ally-effects.json', import.meta.url));
/** The help effects the host builds (the fixture's `v2`): the standard help (a d6 from Helper), a Spellcast-only help (a d8)
 * and a help with the helper's Experiences (a d10). */
const CASES = (JSON.parse(readFileSync(FIXTURE, 'utf8')) as { cases: Array<{ name: string; v2: { automation?: Automation } }> }).cases;
type HelpEffect = { automation: Automation };
const helpEffect = (name: 'standard help' | 'spellcast-only help' | 'help with Experiences') =>
  structuredClone(CASES.find(item => item.name === name)!.v2) as HelpEffect;

describe('the help effect (shared with HelpAllyRules)', () => {
  it('offers the helper die and the Experiences as one option that removes the effect', async () => {
    installFakeDom();
    const c = emptyCharacter('Ally');
    c.hope.on = 2;
    c.effects.push(helpEffect('help with Experiences') as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    const panel = buildRollPanel(c, {}, { tags: ['action', 'trait:Agility'] })!;
    await panel.ready;
    expect(panel.votes()).toEqual({ balance: 1, helpers: 1 });
    const stage = await panel.stage();
    if (typeof stage === 'string') throw new Error(stage);
    expect(stage.fold.helperDice).toEqual([{ size: 10, source: 'effect:help-3' }]);
    expect(stage.request.runs[0].folded.map(op => op.type)).toEqual(['dualityDice']);
    expect(stage.request.runs[0].result.operations.map(op => op.type)).toEqual(['spend', 'removeEffect']);
    // The roll's own options never see the help on a reaction.
    const reaction = buildRollPanel(c, {}, { tags: ['reaction', 'trait:Agility'] })!;
    await reaction.ready;
    expect(reaction.votes()).toEqual({ balance: 0 });
    const spellcast = emptyCharacter('Ally');
    spellcast.effects.push(helpEffect('spellcast-only help') as unknown as ActiveEffect);
    syncAutomationState(spellcast);
    const plain = buildRollPanel(spellcast, {}, { tags: ['action', 'trait:Agility'] })!;
    await plain.ready;
    expect(plain.votes()).toEqual({ balance: 0 });
    const spell = buildRollPanel(spellcast, {}, { tags: ['action', 'trait:Agility', 'spellcast'] })!;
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
    expect(request).toMatchObject({ expression: '2d12+3+1d6', advantagePool: { labels: [sharedText('help.effect.name', { actor: 'Helper' })], sourceKeys: ['effect:help-1'] } });
    expect(request.contributions!.at(-1)).toEqual({ label: sharedText('help.effect.name', { actor: 'Helper' }), expression: '1d6',
      notes: [{ label: sharedText('help.source'), impact: sharedText('help.note.highestOnly') }] });
    const cancelled = { label: 'Agility', expression: '2d12+3' } as RollRequest;
    addHelperDice(c, cancelled, [{ size: 6, source: 'effect:help-1' }], false, []);
    expect(cancelled.expression).toBe('2d12+3');
    expect(cancelled.contributions).toEqual([{ label: sharedText('help.effect.name', { actor: 'Helper' }), expression: '0',
      notes: [{ label: sharedText('help.source'), impact: sharedText('help.note.cancelled') }] }]);
  });
});

// ---- the expected results ----
/** The roller's own Advantage contribution the roll dialog sends beside the help. */
const EXPECTED_ADVANTAGE = (): Record<string, unknown> => ({ 'help alone': [], 'help beside the roller\'s own advantage': [{ label: sharedText('roll.breakdown.advantage'), expression: '1d6' }],
  'help declined (a Normal roll)': [] });
/** The help a source's help action offers, as its rule declares it (the die of its `helpAlly` step). */
function help(source: Source, costs: boolean, extra: Record<string, unknown> = {}) {
  const rule = rulesOf(source).find(item => item.steps.some(step => step.type === 'helpAlly'))!;
  const step = rule.steps.find(item => item.type === 'helpAlly')!;
  return { name: source.name, label: rule.label, costs, die: step.die, spellcastOnly: !!step.spellcastOnly, blocker: undefined, ...extra };
}
/** The die a source's passive `helpDie` declares. */
const helpDie = (source: Source) => rulesOf(source).flatMap(rule => rule.steps).find(step => step.type === 'helpDie')!.die!;
/** The period of a source's `source` counter. */
const per = (source: Source) => rulesOf(source).flatMap(rule => rule.steps).find(step => step.type === 'counter')!.per!;
/** The standard help's die without any help-die declaration. */
const STANDARD = 6;
const same = (offer: unknown) => [offer, offer];

/** The Help an Ally dialog with 0 and 1 HP marked: the standard help's die and each help with its die, restriction and blocker. */
const OFFERED: Array<[string, Parameters<typeof helper>[0], boolean, () => unknown[]]> = [
  ['a passive help die and a costed help action', { cards: [HELP_DIE] }, false,
    () => same({ standard: helpDie(HELP_DIE), choices: [help(HELP_DIE, true)] })],
  ['a Spellcast-only help', { cards: [SPELLCAST] }, false, () => same({ standard: STANDARD, choices: [help(SPELLCAST, true)] })],
  ['a free help with a use', { cards: [FREE] }, false, () => same({ standard: STANDARD, choices: [help(FREE, false)] })],
  ['a free help with its use spent', { cards: [FREE] }, true,
    () => same({ standard: STANDARD, choices: [help(FREE, false, { blocker: sharedText(`blocked.noUses.${per(FREE)}`) })] })],
  ['an armor help', { armor: ARMOR }, false, () => same({ standard: STANDARD, choices: [help(ARMOR, true)] })],
  ['an armor help with its use spent', { armor: ARMOR }, true,
    () => same({ standard: STANDARD, choices: [help(ARMOR, true, { blocker: sharedText(`blocked.noUses.${per(ARMOR)}`) })] })],
  ['a help die only while an HP is marked', { cards: [WOUNDED] }, false,
    () => [{ standard: STANDARD, choices: [] }, { standard: helpDie(WOUNDED), choices: [] }]],
];

describe('the roll dialog with a help effect (sent first)', () => {
  const backdrop = (body: FakeElement) => body.querySelector('dialog.dh-roll-dialog');

  async function roll(choose: (dialog: FakeElement) => Promise<void>) {
    const { body } = installFakeDom();
    const c = emptyCharacter('Ally');
    c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
    c.effects.push(helpEffect('standard help') as unknown as ActiveEffect);
    expect(syncAutomationState(c)).toBeUndefined();
    const rolls: RollRequest[] = [];
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const v2 = Object.assign((tags: string[]) => buildRollPanel(c, { commit }, { tags }), { rollInput: (tags: string[]) => ({ tags }) });
    openRollDialog({ host: body as unknown as HTMLElement, character: c, label: 'Agility', trait: [{ label: 'Agility', expression: '3' }],
      bonus: rollBonus(c, ['action', 'trait:Agility']), onRoll: request => { rolls.push(request); return true; }, onSent: () => {},
      targets: ['action', 'trait:Agility'], v2 });
    await settle();
    const dialog = backdrop(body)!;
    await choose(dialog);
    await settle();
    await dialog.buttons(sharedText('rollDialog.go'))[0].click();
    await settle();
    return { request: rolls[0], commits: commit.mock.calls.map(call => call[0]) };
  }
  const button = (dialog: FakeElement, prefix: string) => dialog.buttons().find(item => item.text().startsWith(prefix))!;

  it.each([
    ['help alone', async () => {}, '2d12+3', true],
    ['help beside the roller\'s own advantage', async (dialog: FakeElement) => {
      await dialog.querySelectorAll('input').find(item => item.ariaLabel === sharedText('rollDialog.ownAdvantageAria'))!.toggle(true);
    }, '2d12+1d6+3', true],
    ['help declined (a Normal roll)', async (dialog: FakeElement) => { await button(dialog, sharedText('rollDialog.normal')).click(); }, '2d12+3', false],
  ] as const)('%s', async (_name, choose, expression, advantage) => {
    const modern = await roll(choose);
    // The roll carries the help die itself (the host pools it), and removes the help once sent.
    expect(modern.request.expression).toBe(advantage ? `${expression}+1d6` : expression);
    expect(modern.request.hostOptions).toBeUndefined();
    expect(modern.request.advantagePool).toEqual({ labels: [sharedText('help.effect.name', { actor: 'Helper' })], sourceKeys: ['effect:help-1'] });
    expect(modern.request.contributions!.filter(part => part.label === sharedText('roll.breakdown.advantage')))
      .toEqual(EXPECTED_ADVANTAGE()[_name]);
    expect(modern.commits.flatMap(request => request.runs).flatMap(run => run.result.operations).map(op => op.type)).toEqual(['removeEffect']);
  });
});

describe('the Help an Ally dialog of the help sources', () => {
  it.each(OFFERED)('%s', async (_name, setup, used, expected) => {
    for (const marked of [0, 1]) {
      const c = helper(setup);
      c.hp.on = marked;
      if (used) {
        const source = setup.armor ?? setup.cards![0];
        spendSourceUse(c, source.name, per(source));
      }
      const offer = await offered(c);
      expect(offer, `${marked} HP marked`).toEqual(expected()[marked]);
    }
  });

  it('commits a v2 help with the ally named and no report of its own', async () => {
    for (const [setup, operations] of [
      [{ cards: [HELP_DIE] }, ['spend', 'helpAlly']],
      [{ armor: ARMOR }, ['spend', 'helpAlly']],
      [{ cards: [FREE] }, ['use', 'helpAlly']],
    ] as const) {
      const c = helper(setup);
      const commit = vi.fn(async (_request: CommitRequest) => true);
      const [choice] = await helpChoices(c, { commit });
      expect(await runHelpAlly(c, { commit }, choice, 'ally-1')).toBeUndefined();
      const request = commit.mock.calls[0][0];
      expect(request.reports).toEqual([]);
      const ops = request.runs.flatMap(run => run.result.operations);
      expect(ops.map(op => op.type)).toEqual(operations);
      expect(ops.at(-1)).toMatchObject({ type: 'helpAlly', die: choice.die, ally: 'ally-1', source: choice.source });
    }
  });
});
