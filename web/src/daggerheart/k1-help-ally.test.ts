// Task K1 (`host-roll-modifier`, Help an Ally): v1 help actions, help dice, Experiences and helper armor Evasion convert to the
// `helpAlly` step and the `helpDie`/`helpExperiences`/`helpEvasion` declarations; the host builds the ally's help as a v2 effect
// whose option adds a `helperDie`, rolled in the ordinary roll (sent first) and pooled by the host. The host half is K1HelpAllyTest.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it, vi } from 'vitest';
import { v1CatalogText } from '../catalog-fixtures';
import { convertV1Automation, convertV1EffectInstance, convertV1HelpEffect, helpAllyEffect, v1HelpEffect, type HelpAllyGrant } from '../automation-v2/convert-v1';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { sheetSources } from '../automation-v2/dispatch';
import { emptyBeforeRollFold, foldBeforeRoll, rollVotes, type V2CommitRequest } from '../automation-v2/surfaces';
import type { Category } from '../automation-v2/schema';
import { FakeElement, installFakeDom, settle } from '../automation-v2/test-dom';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { rollBonus, type ActiveEffect } from './engine';
import { addHelperDice, helpAllyDie } from './help-ally';
import { v2HelpAlly, v2HelpChoices, v2HelpDie, v2RollPanel } from './v2-sheet';
import { openRollDialog, type RollRequest } from './view';
import type { Automation as V1Automation } from '../automation-v2/v1-types';

type Source = { id: string; name: string; text?: string; domain?: string; level?: number; recall?: number; automation?: V1Automation;
  features?: Source[] };
const v1 = (file: string): Source[] => JSON.parse(v1CatalogText(file)).entries;
const classes = v1('classes');
const cards = v1('domain-cards');
const armor = v1('armor');

const convert = (automation: unknown, category: Category, name?: string) =>
  convertV1Automation(structuredClone(automation), category, '/automation', new Map(), name) as unknown as V1Automation;

/** A helper sheet with the given v1 sources converted, with their instance IDs. */
function helper(setup: { features?: readonly string[]; cards?: readonly string[]; armor?: string }): CharacterSheet {
  const c = emptyCharacter('Helper');
  c.hope.on = 3;
  for (const id of setup.features ?? [])
    for (const feature of classes.find(entry => entry.id === id)!.features!)
      c.features.push({ name: feature.name, text: feature.text ?? '', source: 'Subclass',
        ...feature.automation && { automation: convert(feature.automation, 'classes', feature.name) } });
  for (const name of setup.cards ?? []) {
    const entry = cards.find(item => item.name === name)!;
    c.loadout.push({ name, domain: entry.domain!, type: 'Ability', level: entry.level!, recall: entry.recall!, text: entry.text!,
      automation: convert(entry.automation, 'domain-cards', name) });
  }
  if (setup.armor) {
    const entry = armor.find(item => item.name === setup.armor)!;
    c.activeArmor = { name: entry.name, tier: 2, score: 4, major: 8, severe: 16,
      automation: convert(entry.automation, 'armor', entry.name) };
  }
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

/** Marks the source use of the v2 instance of the v1 source `legacyKey` (its saved `source` counter). */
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

describe('K1 conversion', () => {
  const rules = (source: Source | undefined, category: Category) =>
    (convert(source!.automation, category, source!.name) as unknown as { rules: { id: string; steps: unknown[]; condition?: unknown }[] }).rules;
  const feature = (id: string, name: string) => classes.find(entry => entry.id === id)!.features!.find(item => item.name === name);

  it('converts help actions to a final helpAlly step after their cost and uses, dropping what v1 never sends', () => {
    expect(rules(feature('bard-wordsmith-mastery', 'Epic Poetry'), 'classes')).toMatchObject([
      { id: 'help-die', steps: [{ type: 'helpDie', die: 10 }] },
      { id: 'action-help', steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'helpAlly', die: 10 }],
        description: 'Narrate the moment as if writing the tale of your ally\'s heroism in a memoir.' }]);
    const aid = rules(feature('sorcerer-primal-origin-specialization', 'Enchanted Aid'), 'classes');
    expect(aid.find(rule => rule.id === 'action-use')!.steps).toEqual([{ type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'helpAlly', die: 8, spellcastOnly: true }]);
    expect(rules(feature('bard-wordsmith-specialization', 'Eloquent'), 'classes').find(rule => rule.id === 'action-help')!.steps)
      .toEqual([{ type: 'use', counter: 'source' }, { type: 'helpAlly', die: 6 }]);
    // The help action's sendRoll and report (Heavenly Aid) are never sent or posted by v1.
    const heavenly = rules(feature('summoner-theurgy-specialization', 'Heavenly Aid'), 'classes').find(rule => rule.id === 'action-help')!;
    expect(JSON.stringify(heavenly)).not.toMatch(/requestChatRoll|"report"/);
    expect(heavenly.steps.at(-1)).toEqual({ type: 'helpAlly', die: 6 });
  });

  it('converts Love Guard to a deferred source use spent by the helpEvasion marker', () => {
    const love = rules(armor.find(entry => entry.id === 'love-guard'), 'armor');
    expect(love.find(rule => rule.id === 'help-evasion')!.steps).toEqual([{ type: 'helpEvasion', amount: 1, counter: 'source' }]);
    // v1 ignores the action's own Helper effect step: the Evasion comes from helpAllyEvasion.
    expect(love.find(rule => rule.id === 'action-use')!.steps).toEqual([{ type: 'spend', resource: { track: 'hope' }, amount: 1 },
      { type: 'use', counter: 'source', deferred: true }, { type: 'helpAlly', die: 6 }]);
  });

  it('converts Runic Adrenaline\'s die override behind marked HP and Tactician to the Experiences marker', () => {
    const runic = rules(cards.find(entry => entry.name === 'Runic Adrenaline'), 'domain-cards');
    expect(runic[0]).toEqual({ id: 'help-die', trigger: { type: 'passive' }, condition: { expr: 'actor.tracks.hp.marked >= 1' },
      steps: [{ type: 'helpDie', die: 8 }] });
    expect(rules(cards.find(entry => entry.name === 'Tactician'), 'domain-cards')[0])
      .toEqual({ id: 'help-experiences', trigger: { type: 'passive' }, steps: [{ type: 'helpExperiences' }] });
  });

  it.each([
    ['an Evasion marker off armor', { helpAllyEvasion: 1, uses: { max: 1, per: 'scene' } }, 'classes', 'helpAllyEvasion'],
    ['an Evasion marker beside another use limit', { helpAllyEvasion: 1, uses: { max: 2, per: 'scene' } }, 'armor', 'helpAllyEvasion'],
    ['Experiences off a domain card', { helpAllyExperience: true }, 'armor', 'helpAllyExperience'],
    ['a die that is no advantage die', { helpAllyDie: { die: 7 } }, 'classes', 'helpAllyDie/die'],
    ['a help action with a field v1 ignores for help', { actions: [{ id: 'h', label: 'H', helpAlly: { die: 6 }, chatOnly: true }] }, 'classes', 'actions/0/chatOnly'],
    ['an Evasion help action without a Hope cost', { helpAllyEvasion: 1, uses: { max: 1, per: 'scene' },
      actions: [{ id: 'h', label: 'H', helpAlly: { die: 6 } }] }, 'armor', 'actions/0/cost'],
  ] as const)('rejects %s', (_name, automation, category, field) => {
    try { convert(automation, category); throw new Error('converted'); } catch (error) {
      expect(error).toBeInstanceOf(CatalogValidationError);
      expect((error as CatalogValidationError).diagnostics[0].path).toBe(`/automation/${field}`);
    }
  });
});

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/k1-help-ally.json', import.meta.url));
const GRANTS: { name: string; grant: HelpAllyGrant }[] = [
  { name: 'standard help', grant: { id: 'help-1', helper: { id: 'helper', name: 'Helper' }, die: 6 } },
  { name: 'Enchanted Aid', grant: { id: 'help-2', helper: { id: 'sorcerer', name: 'Sorcerer' }, die: 8, spellcastOnly: true } },
  { name: 'Tactician help', grant: { id: 'help-3', helper: { id: 'tactician', name: 'Tactician' }, die: 10,
    experiences: [{ name: 'Teamwork', mod: 2 }, { name: 'Cautious', mod: -1 }] } },
];

describe('K1 help effect (shared with HelpAllyRules)', () => {
  it('builds the v2 help effect and converts the v1 one the host built before', () => {
    const cases = GRANTS.map(({ name, grant }) => ({ name, grant, v1: v1HelpEffect(grant), v2: helpAllyEffect(grant) }));
    if (process.env.UPDATE_K1_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify({ description: 'Task K1: v1 help effects (HelpAllyRules.effect) and the v2 help effects the host now builds (HelpAllyRules.v2Effect, helpAllyEffect), checked by k1-help-ally.test.ts and K1HelpAllyTest.', cases }, null, 2)}\n`);
    const fixture = JSON.parse(readFileSync(FIXTURE, 'utf8')) as { cases: typeof cases };
    expect(fixture.cases).toEqual(JSON.parse(JSON.stringify(cases)));
    for (const item of cases) {
      expect(convertV1HelpEffect(item.v1)).toEqual(item.v2);
      expect(convertV1EffectInstance(item.v1)).toEqual(item.v2);
    }
    // Only the host's own shape converts.
    const edited = { ...cases[0].v1, text: 'A d12 die' };
    expect(() => convertV1HelpEffect(edited)).toThrow(CatalogValidationError);
  });

  it('offers the helper die and the Experiences as one option that removes the effect', async () => {
    installFakeDom();
    const c = emptyCharacter('Ally');
    c.hope.on = 2;
    c.effects.push(helpAllyEffect(GRANTS[2].grant) as unknown as ActiveEffect);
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
    spellcast.effects.push(helpAllyEffect(GRANTS[1].grant) as unknown as ActiveEffect);
    syncAutomationState(spellcast);
    const plain = v2RollPanel(spellcast, {}, { tags: ['action', 'trait:Agility'] })!;
    await plain.ready;
    expect(plain.votes()).toEqual({ balance: 0 });
    const spell = v2RollPanel(spellcast, {}, { tags: ['action', 'trait:Agility', 'spellcast'] })!;
    await spell.ready;
    expect(spell.votes()).toEqual({ balance: 1, helpers: 1 });
  });

  it('folds and votes a helper die as advantage that is not the roller\'s own', () => {
    const rule = helpAllyEffect(GRANTS[0].grant).automation!.rules[0];
    expect(rollVotes([rule])).toEqual({ balance: 1, helpers: 1 });
    const fold = emptyBeforeRollFold();
    expect(foldBeforeRoll(fold, [{ type: 'dualityDice', operation: 'helperDie', size: 6, source: 'effect:help-1' }], 'Help', true)).toBeUndefined();
    expect(fold.helperDice).toEqual([{ size: 6, source: 'effect:help-1' }]);
  });

  it('adds each helper die as its own contribution and names it for the host\'s pool', () => {
    const c = emptyCharacter('Ally');
    c.effects.push(helpAllyEffect(GRANTS[0].grant) as unknown as ActiveEffect);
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

// ---- what v1 produced (v1 retired, task M2) ----
/** The roller's own Advantage contribution v1's roll dialog sent beside the help. */
const V1_ADVANTAGE: Record<string, unknown> = { 'help alone': [], 'help beside the roller\'s own advantage': [{ label: 'Advantage', expression: '1d6' }],
  'help declined (a Normal roll)': [] };
/** v1's Help an Ally dialog with 0 and 1 HP marked: the standard help's die and each help with its die, restriction and blocker. */
const help = (text: string, die: number, extra: Record<string, unknown> = {}) => ({ text, die, spellcastOnly: false, ...extra });
const same = (offer: unknown) => [offer, offer];
const epic = help('Epic Poetry: Help an Ally: roll d10 advantage (1 Hope)', 10);
const eloquent = help('Eloquent: Help an Ally without spending Hope (no Hope cost)', 6);
const loveGuard = help('Love Guard: Helper: spent Hope to help an ally (1 Hope)', 6);
const V1_OFFERED: Record<string, unknown[]> = {
  'Epic Poetry': same({ standard: 10, choices: [epic] }),
  'Enchanted Aid with its swap used': same({ standard: 6, choices: [help('Enchanted Aid: Help an Ally: d8 (1 Hope)', 8, { spellcastOnly: true })] }),
  Eloquent: same({ standard: 6, choices: [eloquent] }),
  'Eloquent used': same({ standard: 6, choices: [{ ...eloquent, blocker: 'No uses left this session' }] }),
  'Love Guard': same({ standard: 6, choices: [loveGuard] }),
  'Love Guard used': same({ standard: 6, choices: [{ ...loveGuard, blocker: 'No uses left this scene' }] }),
  'Runic Adrenaline and Tactician': [{ standard: 6, choices: [] }, { standard: 8, choices: [] }],
};

describe('K1 roll dialog parity: the v1 help effect (transactional) and the v2 one (sent first)', () => {
  const backdrop = (body: FakeElement) => body.querySelector('div.dh-rolldlg-backdrop');

  async function roll(choose: (dialog: FakeElement) => Promise<void>) {
    const { body } = installFakeDom();
    const c = emptyCharacter('Ally');
    c.traits.find(trait => trait.name === 'Agility')!.mod = 3;
    c.effects.push(helpAllyEffect(GRANTS[0].grant) as unknown as ActiveEffect);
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
    // v1 sent `expression` with helpAdvantage `advantage` and the help as a host option (v1 retired, task M2).
    const modern = await roll(choose);
    // The v2 roll carries the help die itself (the host pools it), and removes the help once sent.
    expect(modern.request.expression).toBe(advantage ? `${expression}+1d6` : expression);
    expect(modern.request.hostOptions).toBeUndefined();
    expect(modern.request.advantagePool).toEqual({ labels: ['Help from Helper'], sourceKeys: ['effect:help-1'] });
    expect(modern.request.contributions!.filter(part => part.label === 'Advantage'))
      .toEqual(V1_ADVANTAGE[_name]);
    expect(modern.commits.flatMap(request => request.runs).flatMap(run => run.result.operations).map(op => op.type)).toEqual(['removeEffect']);
  });
});

describe('K1 Help an Ally dialog parity: v1 sources and the same sources converted', () => {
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
      expect(await offered(c), `${marked} HP marked`).toEqual(V1_OFFERED[name][marked]);
    }
  });

  it('Runic Adrenaline raises the standard help to a d8 only with HP marked, as v1', async () => {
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
