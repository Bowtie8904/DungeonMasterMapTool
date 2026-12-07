// Card vaulting (`moveCard`) and chosen effects on test catalog entries: "Test Card Offering" (Test Class: Offering Path; vaults a
// chosen loadout card for Hope or a damage effect scaled by its level), "Test Vault Swap Card" (swaps itself with a vault card),
// "Test Self Vault Card" (vaults itself after a successful reaction roll) and "Test Chosen Grants Card" (two chosen permanent
// benefits, then vaulted for good). Shown texts come from the entries or the texts in use. The batches the runtime builds are pinned
// in `card-vaulting-batches.json`, which `AutomationBatchCardVaultingTest` replays on the host. Reuse fixtures ("Stone Pact", "Mirror Gate",
// "Primal Boon", "Mirror Ward") show differently named sources using the same primitives with other values.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { CANCELLED, runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import { withTexts } from '../test-support/automation-texts';
import { testEntry } from '../test-support/test-catalogs';
import type { CompendiumEntry } from '../daggerheart/compendium';
import { commitRuns, type CommitRequest } from '../daggerheart/automation/surfaces';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';

const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/card-vaulting-batches.json', import.meta.url));

type Step = { type: string; prompt?: string; text?: string; unavailable?: string; effect?: { text?: string } };
const stepsIn = (steps: unknown): Step[] => (steps as Step[]).flatMap(step => [step,
  ...stepsIn((step as { then?: unknown }).then ?? []), ...stepsIn((step as { else?: unknown }).else ?? [])]);
const stepsOf = (automation: unknown) => (automation as Automation).rules.flatMap(rule => stepsIn(rule.steps));

const OFFERING = testEntry<CompendiumEntry>('classes', 'test-class-offering-path-foundation').features![0];
const SWAP = testEntry<CompendiumEntry>('domain-cards', 'test-vault-swap-card');
const SELF_VAULT = testEntry<CompendiumEntry>('domain-cards', 'test-self-vault-card');
const GRANTS = testEntry<CompendiumEntry>('domain-cards', 'test-chosen-grants-card');
/** The first step of `type` of an entry. */
const step = (entry: { automation?: unknown }, type: string) => stepsOf(entry.automation).find(item => item.type === type)!;

const card = (name: string, level: number, domain = 'Arcana', extra: Partial<DomainCard> = {}): DomainCard =>
  ({ name, level, domain, type: 'Spell', text: '', recall: 1, ...extra } as DomainCard);
/** A loadout row of a test catalog card, with its automation. */
const entryCard = (entry: CompendiumEntry): DomainCard =>
  ({ name: entry.name, level: entry.level, domain: entry.domain, type: entry.cardType, text: entry.text, recall: entry.recall, automation: structuredClone(entry.automation) } as DomainCard);

/** A character with the offering feature, holding the given loadout and vault. */
function offerer(loadout: DomainCard[], vault: DomainCard[] = []): CharacterSheet {
  const c = emptyCharacter('Offerer');
  c.level = 8;
  c.hope.slots = 6; c.hope.on = 2;
  c.features = [{ name: OFFERING.name, text: OFFERING.text ?? '', source: 'Subclass', automation: structuredClone(OFFERING.automation) as never }];
  c.loadout = structuredClone(loadout);
  c.vault = structuredClone(vault);
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

type Answers = Array<string[] | typeof CANCELLED>;

async function run(c: CharacterSheet, name: string, rule: string, answers: Answers, event?: Parameters<typeof runRule>[3]) {
  const { sources, problems } = sheetSources(c);
  expect(problems).toEqual([]);
  const requests: unknown[] = [];
  let nextId = 0;
  const ctx = { ...sheetContext(c, { sources, createId: () => `effect-${++nextId}` }), interactions: { choose: (request: unknown) => { requests.push(request); return answers.shift() ?? CANCELLED; } } };
  const source = sources.find(item => item.name === name)!;
  const found = source.automation.rules.find(item => item.id === rule)!;
  const result = await runRule(ctx, source, rule, event);
  return { ctx, sources, source, rule: found, result, requests };
}

const completed = (outcome: Awaited<ReturnType<typeof run>>) => {
  if (outcome.result.status !== 'completed') throw new Error(`${outcome.result.status}: ${JSON.stringify(outcome.result)}`);
  return outcome.result;
};

const ops = (outcome: Awaited<ReturnType<typeof run>>, type: string) => completed(outcome).operations.filter(op => op.type === type);

const reportLines = (outcome: Awaited<ReturnType<typeof run>>, name: string) =>
  commitRuns(outcome.ctx, outcome.sources, outcome.source, outcome.rule, completed(outcome), { actor: name })[0].report.lines;

const LOADOUT = [card('Alpha', 2), card('Beta', 5, 'Midnight'), card('Gamma', 9, 'Sage')];

describe('vaulting a chosen card for a benefit', () => {
  for (const [benefit, index] of [['hope', 2], ['damage', 1]] as const) {
    it(`vaults ${LOADOUT[index].name} and prepares the ${benefit} benefit`, async () => {
      // The card to the vault, then +level Hope (to the maximum) or a +2*level spell damage effect.
      const { level } = LOADOUT[index];
      const two = offerer(LOADOUT);
      const outcome = await run(two, OFFERING.name, 'action-use', [[String(index)], [benefit]]);
      const result = completed(outcome);
      expect(outcome.requests[0]).toMatchObject({ options: LOADOUT.map((item, i) => ({ id: String(i), label: `${item.name} (level ${item.level}, ${item.domain})` })), min: 1, max: 1 });
      expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: LOADOUT[index].name, at: index }]);
      expect(result.state.actors.self.tracks.hope.current).toBe(benefit === 'hope' ? Math.min(6, 2 + level) : 2);
      if (benefit === 'damage') {
        const applied = ops(outcome, 'applyEffect')[0] as unknown as { effect: { text: string; automation: Automation }; params: Record<string, number> };
        // The entry's effect text, filled with the card's name and level.
        expect(applied.effect.text).toBe(step(OFFERING, 'applyEffect').effect!.text!
          .replace(/\{(\w+)\}/g, (_, key: string) => String(({ card: LOADOUT[index].name, level, bonus: level * 2 } as Record<string, unknown>)[key])));
        expect(applied.params).toEqual({ card: LOADOUT[index].name, level, bonus: level * 2 });
        expect(applied.effect.automation.rules[0].steps).toContainEqual({ type: 'rollModifier', value: { expr: 'params.bonus' } });
      } else {
        expect(ops(outcome, 'change')).toHaveLength(1);
      }
      // The commit report names the vaulting.
      expect(reportLines(outcome, two.name)).toContain(sharedText('report.card.vault', { card: LOADOUT[index].name }));
    });
  }

  it('offers only the loadout, and an empty loadout blocks the action', async () => {
    const outcome = await run(offerer([]), OFFERING.name, 'action-use', [['0']]);
    expect(outcome.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable' }] });
  });

  it('cancelling the benefit choice leaves everything unchanged', async () => {
    const outcome = await run(offerer(LOADOUT), OFFERING.name, 'action-use', [['0'], CANCELLED]);
    expect(outcome.result.status).toBe('cancelled');
  });
});

/** The sheet of a character holding `loadout` and `vault` (test catalog cards carry their automation). */
function holder(loadout: DomainCard[], vault: DomainCard[] = [], fixed = false): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.hope.slots = 6; c.stress.slots = 6; c.hp.slots = 6; c.stress.on = 2;
  c.loadout = structuredClone(loadout);
  c.vault = structuredClone(vault);
  if (fixed) c.testingCharacter = true;
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const SWAP_LOADOUT = [entryCard(SWAP), card('S2', 1, SWAP.domain), card('S3', 2, SWAP.domain), card('S4', 3, SWAP.domain)];

describe('swapping its own card with a vault card', () => {
  it('swaps the card with a vault card without Recall cost', async () => {
    const vault = [card('Delta', 4, 'Arcana'), card('Sealed', 6, 'Splendor', { permanentlyVaulted: true }), card('Spark', 1, 'Arcana')];
    const c = holder(SWAP_LOADOUT, vault);
    const outcome = await run(c, SWAP.name, 'action-swap', [['2']]);
    // The vault cards that are not permanently vaulted are offered, by their vault position.
    expect(outcome.requests[0]).toMatchObject({ prompt: step(SWAP, 'moveCard').prompt, options: [{ id: '0', label: 'Delta (level 4, Arcana)' }, { id: '2', label: 'Spark (level 1, Arcana)' }] });
    expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'swap', card: SWAP.name, at: 0, take: 'Spark', takeAt: 2 }]);
    expect(reportLines(outcome, c.name)).toContain(sharedText('report.card.swap', { card: SWAP.name, take: 'Spark' }));
    // The once-per-rest use is paid in the same run.
    expect(ops(outcome, 'use')).toHaveLength(1);
  });

  it('needs four cards of its domain, a card in the vault and a loadout that is not fixed', async () => {
    const three = await run(holder(SWAP_LOADOUT.slice(0, 3), [card('Delta', 4)]), SWAP.name, 'action-swap', [['0']]);
    expect(three.result).toMatchObject({ status: 'failed', diagnostics: [{ message: step(SWAP, 'require').unavailable }] });
    const empty = await run(holder(SWAP_LOADOUT, []), SWAP.name, 'action-swap', [['0']]);
    expect(empty.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: sharedText('blocked.vaultEmpty') }] });
    const fixed = await run(holder(SWAP_LOADOUT, [card('Delta', 4)], true), SWAP.name, 'action-swap', [['0']]);
    expect(fixed.result).toMatchObject({ status: 'failed', diagnostics: [{ message: sharedText('blocked.loadoutFixed') }] });
  });
});

describe('vaulting its own card after a roll', () => {
  const event = (success: boolean) => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['spellcast', 'action'] }),
    { total: 14, duality: { hope: 8, fear: 6 }, difficulty: success ? 12 : 16 }) });
  it('vaults its own card after a successful reaction roll only', async () => {
    const c = holder([card('Alpha', 1), entryCard(SELF_VAULT), card('Beta', 2)]);
    const hit = await run(c, SELF_VAULT.name, 'trigger-stop', [], event(true));
    expect(ops(hit, 'moveCard')).toEqual([{ type: 'moveCard', source: hit.source.key, operation: 'vault', card: SELF_VAULT.name, at: 1, own: true }]);
    expect(reportLines(hit, c.name)).toEqual([step(SELF_VAULT, 'report').text, sharedText('report.card.vault', { card: SELF_VAULT.name })]);
    expect((await run(c, SELF_VAULT.name, 'trigger-stop', [], event(false))).result.status).toBe('skipped');
  });
});

describe('chosen permanent benefits', () => {
  const granter = () => holder([card('Alpha', 1), entryCard(GRANTS)]);
  const effectKey = (step(GRANTS, 'applyEffect').effect as { key: string }).key;
  it('grants two chosen benefits for good and vaults the card for good', async () => {
    for (const [chosen, slots, thresholds] of [[['hp', 'stress'], ['hp', 'stress'], false], [['stress', 'thresholds'], ['stress'], true], [['thresholds', 'hp'], ['hp'], true]] as const) {
      const c = granter();
      const outcome = await run(c, GRANTS.name, 'action-choose', [[...chosen]]);
      expect(ops(outcome, 'grant').map(op => (op as unknown as { stat: string }).stat)).toEqual(slots);
      const effect = (ops(outcome, 'applyEffect')[0] as unknown as { effect: { key: string; duration: string; text: string; automation?: Automation } }).effect;
      expect(effect).toMatchObject({ key: effectKey, duration: 'permanent' });
      expect(effect.automation?.rules.flatMap(rule => rule.steps) ?? []).toEqual(thresholds ? [{ type: 'modify', stat: 'thresholds', value: 2 }] : []);
      expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: GRANTS.name, at: 1, own: true, permanent: true }]);
      // The slots gained for good, then the card vaulted for good.
      expect(reportLines(outcome, c.name)).toEqual(expect.arrayContaining(slots.map(stat => sharedPlural(`report.grantSlots.${stat}`, 1, { amount: 1 }))));
    }
  });

  it('is blocked by its own effect (a testing character keeps the card)', async () => {
    const c = granter();
    const effect = { id: 'e1', name: effectKey, key: effectKey, kind: 'buff', until: 'permanent', text: 't', modifiers: [], permanentGrants: [{ stat: 'stress', slots: 1, total: 0 }] };
    c.effects = [effect as never];
    const outcome = await run(c, GRANTS.name, 'action-choose', [['hp', 'stress']]);
    expect(outcome.result).toMatchObject({ status: 'failed', diagnostics: [{ message: step(GRANTS, 'require').unavailable }] });
  });
});

describe('batches for the host', () => {
  it('pins the batches of the runtime, which the host replays', async () => {
    // AutomationBatchCardVaultingTest reads the scenarios by position: 0 the offering, 1 the swap, 2 the own-card vault, 3 and 4
    // the chosen benefits (hp + stress, stress + thresholds).
    const scenarios = [];
    const batchOf = (outcome: Awaited<ReturnType<typeof run>>, name: string, label: string) => {
      const runs = commitRuns(outcome.ctx, outcome.sources, outcome.source, outcome.rule, completed(outcome), { actor: name });
      const request: CommitRequest = { actor: 'self', sources: outcome.sources, label, runs };
      const batch = buildRequestBatch(request, { self: 'ACTOR' });
      delete batch.requestId;
      return batch;
    };
    {
      const c = offerer(LOADOUT);
      const outcome = await run(c, OFFERING.name, 'action-use', [['1'], ['hope']]);
      // Beta (level 5) to the vault and Hope 2 + 5, capped at 6.
      scenarios.push({ name: 'the offering vaults Beta for Hope', start: structuredClone(c), request: batchOf(outcome, c.name, OFFERING.name),
        expected: { loadout: ['Alpha', 'Gamma'], vault: ['Beta'], hopeOn: 6 } });
    }
    {
      const c = holder(SWAP_LOADOUT, [card('Delta', 4), card('Spark', 1)]);
      const outcome = await run(c, SWAP.name, 'action-swap', [['1']]);
      scenarios.push({ name: 'the swap card swaps with Spark', start: structuredClone(c), request: batchOf(outcome, c.name, SWAP.name),
        expected: { loadout: ['Spark', 'S2', 'S3', 'S4'], vault: ['Delta', SWAP.name] } });
    }
    {
      const c = holder([card('Alpha', 1), entryCard(SELF_VAULT), card('Beta', 2)]);
      const outcome = await run(c, SELF_VAULT.name, 'trigger-stop', [], { roll: rollEventData(rollEventContext({ kind: 'action', tags: ['spellcast', 'action'] }), { total: 14, duality: { hope: 8, fear: 6 }, difficulty: 12 }) });
      // The batch of the after-roll run names the posted roll; the host test applies its card move without one.
      const request = buildRequestBatch({ actor: 'self', sources: outcome.sources, label: SELF_VAULT.name, runs: commitRuns(outcome.ctx, outcome.sources, outcome.source, outcome.rule, completed(outcome), { actor: c.name }) }, { self: 'ACTOR' });
      delete request.requestId;
      scenarios.push({ name: 'the self vault card vaults itself', start: structuredClone(c), request,
        expected: { loadout: ['Alpha', 'Beta'], vault: [SELF_VAULT.name] } });
    }
    for (const [name, chosen] of [['chosen benefits: Hit Point and Stress slots', ['hp', 'stress']], ['chosen benefits: Stress and thresholds', ['stress', 'thresholds']]] as const) {
      const c = holder([card('Alpha', 1), entryCard(GRANTS)]);
      const outcome = await run(c, GRANTS.name, 'action-choose', [[...chosen]]);
      scenarios.push({ name, start: structuredClone(c), request: batchOf(outcome, c.name, GRANTS.name), choices: chosen });
    }
    for (const request of scenarios.flatMap(scenario => (scenario.request as { operations: { source?: string }[] }).operations)) expect(request).toBeDefined();
    if (process.env.UPDATE_CARD_VAULTING_FIXTURE) writeFileSync(FIXTURE, `${JSON.stringify(scenarios, null, 2)}\n`);
    expect(JSON.parse(readFileSync(FIXTURE, 'utf8'))).toEqual(JSON.parse(JSON.stringify(scenarios)));
  });
});

// ---- reuse: differently named sources with other values ----

function fixture(name: string, automation: Automation, row: 'features' | 'loadout' = 'features', cards: DomainCard[] = [], vault: DomainCard[] = []) {
  // With its required texts, as the row shows them.
  withTexts(automation, name);
  const c = emptyCharacter('Fixture');
  c.hope.slots = 6; c.stress.slots = 6; c.stress.on = 4; c.hope.on = 0;
  c.features = [];
  c.loadout = [...row === 'loadout' ? [{ ...card(name, 1, 'Moon'), automation } as unknown as DomainCard] : [], ...cards];
  c.vault = vault;
  if (row === 'features') c.features = [{ name, text: '', automation } as never];
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

describe('reuse under other names and values', () => {
  it('Stone Pact: vaults a chosen card and clears Stress equal to its level, from a class feature', async () => {
    const pact: Automation = { rules: [
      { id: 'tithe', label: 'Tithe', trigger: { type: 'action' }, steps: [
        { type: 'moveCard', operation: 'vault', prompt: 'Offer a card to the stone.', as: 'offer' },
        { type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: { expr: 'results.offer.level' } },
        { type: 'report', text: 'The stone takes {name} ({domain}).', values: { name: { expr: 'results.offer.name' }, domain: { expr: 'results.offer.domain' } } }] }] };
    const c = fixture('Stone Pact', pact, 'features', [card('Ember', 3, 'Sage'), card('Frost', 1, 'Sage')]);
    const outcome = await run(c, 'Stone Pact', 'tithe', [['0']]);
    expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: 'Ember', at: 0 }]);
    expect(completed(outcome).state.actors.self.tracks.stress.marked).toBe(1);
    expect(reportLines(outcome, c.name)).toContain('The stone takes Ember (Sage).');
  });

  it('Mirror Gate: a card of another domain swaps itself with a vault card whatever its domain', async () => {
    const gate: Automation = { rules: [{ id: 'turn', label: 'Turn the gate', trigger: { type: 'action' }, steps: [
      { type: 'moveCard', operation: 'swap', prompt: 'Which vaulted card steps through?' }] }] };
    const c = fixture('Mirror Gate', gate, 'loadout', [card('Other', 2)], [card('Hidden', 8, 'Dusk')]);
    const outcome = await run(c, 'Mirror Gate', 'turn', [['0']]);
    expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'swap', card: 'Mirror Gate', at: 0, take: 'Hidden', takeAt: 0 }]);
    expect(outcome.requests[0]).toMatchObject({ prompt: 'Which vaulted card steps through?' });
  });

  it('Mirror Ward: a roll trigger vaults its card for good', async () => {
    const ward: Automation = { rules: [{ id: 'shatter', label: 'Shatter', trigger: { type: 'roll', phase: 'after', on: 'any', activation: 'optional', audience: 'self', scope: 'any' },
      steps: [{ type: 'moveCard', operation: 'vault', permanent: true }] }] };
    const c = fixture('Mirror Ward', ward, 'loadout', [card('Other', 2)]);
    const outcome = await run(c, 'Mirror Ward', 'shatter', [], { roll: rollEventData(rollEventContext({ kind: 'action', tags: ['action'] }), { total: 9 }) });
    expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: 'Mirror Ward', at: 0, own: true, permanent: true }]);
  });

  it('Primal Boon: chosen effects are choose + branch + applyEffect, with other options and a count of one', async () => {
    const effect = (key: string, stat: string, value: number) => ({ key, name: key, kind: 'buff' as const, duration: 'scene' as const, stacking: 'replaceKey' as const,
      automation: { rules: [{ id: 'm', trigger: { type: 'passive' as const }, steps: [{ type: 'modify' as const, stat: stat as never, value }] }] } });
    const boon: Automation = { rules: [{ id: 'invoke', label: 'Invoke', trigger: { type: 'action' }, steps: [
      { type: 'choose', prompt: 'Choose one boon.', options: [{ id: 'swift', label: 'Swift' }, { id: 'stone', label: 'Stone' }, { id: 'keen', label: 'Keen' }], min: 1, max: 1, as: 'boon' },
      { type: 'branch', condition: { expr: 'contains(results.boon, "stone")' }, then: [{ type: 'applyEffect', effect: effect('Boon: Stone', 'armorScore', 2) }] },
      { type: 'branch', condition: { expr: 'contains(results.boon, "keen")' }, then: [{ type: 'applyEffect', effect: effect('Boon: Keen', 'proficiency', 1) }] }] }] };
    const outcome = await run(fixture('Primal Boon', boon), 'Primal Boon', 'invoke', [['keen']]);
    expect((ops(outcome, 'applyEffect') as unknown as { effect: { name: string } }[]).map(op => op.effect.name)).toEqual(['Boon: Keen']);
  });
});

/** Keeps `RuntimeSource` in the public surface of this test's helpers. */
export type Source = RuntimeSource;
