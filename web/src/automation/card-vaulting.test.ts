// Card vaulting (`moveCard`) and chosen effects: the Sorcerer's Channel Raw Power and Transcendence, the Codex swap, Counterspell
// and the Vitality card on primitives (a `moveCard` step: vault or swap, the source's own card or a chosen one; `choose`, `branch`
// and `applyEffect`). The Sorcerer's feature rows, the cards' automation and Transcendence's expected effects are frozen in
// test-support/fixtures/automation/card-vaulting.json. The batches the runtime builds are pinned in `j4-card-batches.json`, which
// `AutomationBatchJ4Test` replays on the host. Reuse fixtures ("Stone Pact", "Mirror Gate", "Primal Boon", "Mirror Ward") show
// differently named sources using the same primitives with other values.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, normalizeSheet, type CharacterSheet, type DomainCard, type Feature } from '../daggerheart/data';
import { syncDerived } from '../daggerheart/engine';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import { sheetContext, sheetSources } from '../daggerheart/automation/dispatch';
import { rollEventContext, rollEventData } from './roll-event';
import { CANCELLED, runRule, type RuntimeSource } from './runtime';
import type { Automation } from './schema';
import { withTexts } from '../test-support/automation-texts';
import { commitRuns, type CommitRequest } from '../daggerheart/automation/surfaces';
import FIXTURES from '../test-support/fixtures/automation/card-vaulting.json';
import { sharedPlural, sharedText } from '../daggerheart/text-catalog';

/** The cards' automation, named as their rows show them. */
const CARDS = FIXTURES.cards as unknown as Record<string, Automation>;
/** Transcendence's expected effects per chosen pair: name, duration, modifiers and report line. */
const TRANSCENDENCE = FIXTURES.transcendence as unknown as Record<string, Array<{ name: string; until: string; modifiers: unknown[]; line: string }>>;
const FIXTURE = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/j4-card-batches.json', import.meta.url));

const card = (name: string, level: number, domain = 'Arcana', extra: Partial<DomainCard> = {}): DomainCard =>
  ({ name, level, domain, type: 'Spell', text: '', recall: 1, ...extra } as DomainCard);

/** A Sorcerer (Elemental Origin mastery) holding the given loadout and vault. */
function sorcerer(loadout: DomainCard[], vault: DomainCard[] = []): CharacterSheet {
  const c = emptyCharacter('Sorcerer');
  c.className = 'Sorcerer';
  c.subclass = 'Elemental Origin';
  c.level = 8;
  c.hope.slots = 6; c.hope.on = 2;
  c.features = structuredClone(FIXTURES.sorcerer) as unknown as Feature[];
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

const LOADOUT = [card('Alpha', 2), card('Beta', 5, 'Midnight'), card('Gamma', 9, 'Codex')];

describe('Channel Raw Power', () => {
  for (const [benefit, index] of [['hope', 0], ['hope', 2], ['damage', 1], ['damage', 2]] as const) {
    it(`vaults ${LOADOUT[index].name} and prepares the ${benefit} benefit`, async () => {
      // The card to the vault, then +level Hope (to the maximum) or a +2*level spell damage effect.
      const { level } = LOADOUT[index];
      const two = sorcerer(LOADOUT);
      const outcome = await run(two, 'Channel Raw Power', 'action-use', [[String(index)], [benefit]]);
      const result = completed(outcome);
      expect(outcome.requests[0]).toMatchObject({ options: LOADOUT.map((item, i) => ({ id: String(i), label: `${item.name} (level ${item.level}, ${item.domain})` })), min: 1, max: 1 });
      expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: LOADOUT[index].name, at: index }]);
      expect(result.state.actors.self.tracks.hope.current).toBe(benefit === 'hope' ? Math.min(6, 2 + level) : 2);
      if (benefit === 'damage') {
        const applied = ops(outcome, 'applyEffect')[0] as unknown as { effect: { text: string; automation: Automation }; params: Record<string, number> };
        expect(applied.effect.text.replace('{card}', String(applied.params.card)).replace('{level}', String(applied.params.level))
          .replace('{bonus}', String(applied.params.bonus))).toBe(`${LOADOUT[index].name} (level ${level}): +${level * 2} damage on one spell.`);
        expect(applied.params.bonus).toBe(level * 2);
        expect(applied.effect.automation.rules[0].steps).toContainEqual({ type: 'rollModifier', value: { expr: 'params.bonus' } });
      } else {
        expect(ops(outcome, 'change')).toHaveLength(1);
      }
      // The commit report names the vaulting.
      expect(reportLines(outcome, two.name)).toContain(sharedText('report.card.vault', { card: LOADOUT[index].name }));
    });
  }

  it('offers only the loadout, and an empty loadout blocks the action', async () => {
    const outcome = await run(sorcerer([]), 'Channel Raw Power', 'action-use', [['0']]);
    expect(outcome.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: 'No cards in your active loadout.' }] });
  });

  it('cancelling the benefit choice leaves everything unchanged', async () => {
    const outcome = await run(sorcerer(LOADOUT), 'Channel Raw Power', 'action-use', [['0'], CANCELLED]);
    expect(outcome.result.status).toBe('cancelled');
  });
});

describe('Transcendence (chosen effects)', () => {
  const modifiers = (steps: { type: string; stat?: string; value?: unknown }[]) => steps.filter(step => step.type === 'modify').map(step => [step.stat, step.value]);
  for (const [chosen, trait] of [[['severe', 'trait'], 'Agility'], [['proficiency', 'evasion'], undefined], [['evasion', 'trait'], 'Knowledge']] as const) {
    it(`gains ${chosen.join(' + ')}`, async () => {
      // Each chosen option's effect in the options' order, naming the chosen trait.
      const expected = TRANSCENDENCE[chosen.join('+')];
      const outcome = await run(sorcerer(LOADOUT), 'Transcendence', 'action-use', [[...chosen], ...trait ? [[trait]] : []]);
      const applied = ops(outcome, 'applyEffect') as unknown as { effect: { name: string; duration: string; automation?: Automation } }[];
      expect(applied.map(op => op.effect.name)).toEqual(expected.map(effect => effect.name));
      expect(applied.map(op => op.effect.duration)).toEqual(expected.map(effect => effect.until));
      expect(applied.map(op => modifiers(op.effect.automation!.rules.flatMap(rule => rule.steps) as never))).toEqual(expected.map(effect => effect.modifiers));
      // Each benefit is worded "Gained <effect>: <benefit>.".
      expect(reportLines(outcome, 'Sorcerer').filter(line => line.startsWith('Gained '))).toEqual(expected.map(effect => effect.line));
    });
  }

  it('asks for exactly two different benefits, and for a trait only when the trait benefit is chosen', async () => {
    const outcome = await run(sorcerer(LOADOUT), 'Transcendence', 'action-use', [['severe', 'evasion']]);
    expect(outcome.requests).toHaveLength(1);
    expect(outcome.requests[0]).toMatchObject({ min: 2, max: 2, options: [{ id: 'severe' }, { id: 'trait' }, { id: 'proficiency' }, { id: 'evasion' }] });
    const wrong = await run(sorcerer(LOADOUT), 'Transcendence', 'action-use', [['severe']]);
    expect(wrong.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction' }] });
  });
});

/** The sheet of a character holding the cards `names` (with the frozen automation of their catalog entries) in the loadout. */
function holder(loadout: DomainCard[], vault: DomainCard[] = [], fixed = false): CharacterSheet {
  const c = emptyCharacter('Caster');
  c.hope.slots = 6; c.stress.slots = 6; c.hp.slots = 6; c.stress.on = 2;
  const withAutomation = (item: DomainCard) => {
    const automation = CARDS[item.name];
    return { ...item, ...automation && { automation: structuredClone(automation) } } as DomainCard;
  };
  c.loadout = loadout.map(withAutomation);
  c.vault = vault.map(withAutomation);
  if (fixed) c.testingCharacter = true;
  syncDerived(c);
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const CODEX = [card('Codex-Touched', 7, 'Codex', { cardType: 'Ability' } as never), card('C2', 1, 'Codex'), card('C3', 2, 'Codex'), card('C4', 3, 'Codex')];

describe('Codex swap', () => {
  it('swaps the card with a vault card without Recall cost', async () => {
    const vault = [card('Fireball', 4, 'Arcana'), card('Sealed', 6, 'Splendor', { permanentlyVaulted: true }), card('Spark', 1, 'Arcana')];
    const c = holder(CODEX, vault);
    const outcome = await run(c, 'Codex-Touched', 'action-swap', [['2']]);
    // The vault cards that are not permanently vaulted are offered, by their vault position.
    expect(outcome.requests[0]).toMatchObject({ prompt: 'Choose a card from your vault.', options: [{ id: '0', label: 'Fireball (level 4, Arcana)' }, { id: '2', label: 'Spark (level 1, Arcana)' }] });
    expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'swap', card: 'Codex-Touched', at: 0, take: 'Spark', takeAt: 2 }]);
    expect(reportLines(outcome, c.name)).toContain(sharedText('report.card.swap', { card: 'Codex-Touched', take: 'Spark' }));
    // The once-per-rest use is paid in the same run.
    expect(ops(outcome, 'use')).toHaveLength(1);
  });

  it('needs four Codex cards, a card in the vault and a loadout that is not fixed', async () => {
    const three = await run(holder(CODEX.slice(0, 3), [card('Fireball', 4)]), 'Codex-Touched', 'action-swap', [['0']]);
    expect(three.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Requires more matching domain cards in the active loadout' }] });
    const empty = await run(holder(CODEX, []), 'Codex-Touched', 'action-swap', [['0']]);
    expect(empty.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'unavailable', message: sharedText('blocked.vaultEmpty') }] });
    const fixed = await run(holder(CODEX, [card('Fireball', 4)], true), 'Codex-Touched', 'action-swap', [['0']]);
    expect(fixed.result).toMatchObject({ status: 'failed', diagnostics: [{ message: sharedText('blocked.loadoutFixed') }] });
  });
});

describe('Counterspell (vaults its own card)', () => {
  const event = (success: boolean) => ({ roll: rollEventData(rollEventContext({ kind: 'action', tags: ['spellcast', 'action'] }),
    { total: 14, duality: { hope: 8, fear: 6 }, difficulty: success ? 12 : 16 }) });
  it('vaults its own card after a successful reaction roll only', async () => {
    const c = holder([card('Alpha', 1), card('Counterspell', 3), card('Beta', 2)]);
    const hit = await run(c, 'Counterspell', 'trigger-stop', [], event(true));
    expect(ops(hit, 'moveCard')).toEqual([{ type: 'moveCard', source: hit.source.key, operation: 'vault', card: 'Counterspell', at: 1, own: true }]);
    expect(reportLines(hit, c.name)).toEqual(['The magical effect stops and its consequences are avoided.', sharedText('report.card.vault', { card: 'Counterspell' })]);
    expect((await run(c, 'Counterspell', 'trigger-stop', [], event(false))).result.status).toBe('skipped');
  });
});

describe('Vitality', () => {
  const vitality = () => holder([card('Alpha', 1), card('Vitality', 5, 'Blade', { cardType: 'Ability' } as never)]);
  it('grants two chosen benefits for good and vaults the card for good', async () => {
    for (const [chosen, slots, thresholds] of [[['hp', 'stress'], ['hp', 'stress'], false], [['stress', 'thresholds'], ['stress'], true], [['thresholds', 'hp'], ['hp'], true]] as const) {
      const c = vitality();
      const outcome = await run(c, 'Vitality', 'action-choose', [[...chosen]]);
      expect(ops(outcome, 'grant').map(op => (op as unknown as { stat: string }).stat)).toEqual(slots);
      const effect = (ops(outcome, 'applyEffect')[0] as unknown as { effect: { key: string; duration: string; text: string; automation?: Automation } }).effect;
      expect(effect).toMatchObject({ key: 'Vitality', duration: 'permanent' });
      expect(effect.automation?.rules.flatMap(rule => rule.steps) ?? []).toEqual(thresholds ? [{ type: 'modify', stat: 'thresholds', value: 2 }] : []);
      // The sheet's vitalityBenefits mirrors this state, which would make migrateVitality add a second effect: never written.
      expect(ops(outcome, 'setState')).toEqual([]);
      expect(ops(outcome, 'moveCard')).toEqual([{ type: 'moveCard', source: outcome.source.key, operation: 'vault', card: 'Vitality', at: 1, own: true, permanent: true }]);
      // The slots gained for good, then the card vaulted for good.
      expect(reportLines(outcome, c.name)).toEqual(expect.arrayContaining(slots.map(stat => sharedPlural(`report.grantSlots.${stat}`, 1, { amount: 1 }))));
    }
  });

  it('cannot be used twice', async () => {
    const c = vitality();
    c.features = [];
    const source = sheetSources(c).sources.find(item => item.name === 'Vitality')!;
    c.automationState = { version: 1, sources: { [source.key]: { source: { kind: 'card', name: 'Vitality' }, state: { vitalityBenefits: ['hp', 'stress'] } } } };
    const outcome = await run(c, 'Vitality', 'action-choose', [['hp', 'stress']]);
    expect(outcome.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Vitality has already been used permanently.' }] });
  });

  it('is blocked by its own effect (a testing character keeps the card), and a load adds no second Vitality effect', async () => {
    const c = vitality();
    const effect = { id: 'e1', name: 'Vitality', key: 'Vitality', kind: 'buff', until: 'permanent', text: 't', modifiers: [], permanentGrants: [{ stat: 'stress', slots: 1, total: 0 }] };
    c.effects = [effect as never];
    const outcome = await run(c, 'Vitality', 'action-choose', [['hp', 'stress']]);
    expect(outcome.result).toMatchObject({ status: 'failed', diagnostics: [{ message: 'Vitality has already been used permanently.' }] });
    // The migration (host SpecialCardActions and browser normalizeSheet) acts only on a sheet holding vitalityBenefits.
    const reloaded = normalizeSheet(structuredClone(c), c.name);
    expect(reloaded.vitalityBenefits ?? []).toEqual([]);
    expect(reloaded.effects.filter(item => item.name === 'Vitality')).toHaveLength(1);
  });
});

describe('batches for the host', () => {
  it('pins the batches of the runtime, which the host replays', async () => {
    const scenarios = [];
    const batchOf = (outcome: Awaited<ReturnType<typeof run>>, name: string, label: string) => {
      const runs = commitRuns(outcome.ctx, outcome.sources, outcome.source, outcome.rule, completed(outcome), { actor: name });
      const request: CommitRequest = { actor: 'self', sources: outcome.sources, label, runs };
      const batch = buildRequestBatch(request, { self: 'ACTOR' });
      delete batch.requestId;
      return batch;
    };
    {
      const c = sorcerer(LOADOUT);
      const outcome = await run(c, 'Channel Raw Power', 'action-use', [['1'], ['hope']]);
      // Beta (level 5) to the vault and Hope 2 + 5, capped at 6.
      scenarios.push({ name: 'Channel Raw Power vaults Beta for Hope', start: structuredClone(c), request: batchOf(outcome, c.name, 'Channel Raw Power'),
        expected: { loadout: ['Alpha', 'Gamma'], vault: ['Beta'], hopeOn: 6 } });
    }
    {
      const c = holder(CODEX, [card('Fireball', 4), card('Spark', 1)]);
      const outcome = await run(c, 'Codex-Touched', 'action-swap', [['1']]);
      scenarios.push({ name: 'Codex-Touched swaps with Spark', start: structuredClone(c), request: batchOf(outcome, c.name, 'Codex-Touched'),
        expected: { loadout: ['Spark', 'C2', 'C3', 'C4'], vault: ['Fireball', 'Codex-Touched'] } });
    }
    {
      const c = holder([card('Alpha', 1), card('Counterspell', 3), card('Beta', 2)]);
      const outcome = await run(c, 'Counterspell', 'trigger-stop', [], { roll: rollEventData(rollEventContext({ kind: 'action', tags: ['spellcast', 'action'] }), { total: 14, duality: { hope: 8, fear: 6 }, difficulty: 12 }) });
      // The batch of the after-roll run names the posted roll; the host test applies its card move without one.
      const request = buildRequestBatch({ actor: 'self', sources: outcome.sources, label: 'Counterspell', runs: commitRuns(outcome.ctx, outcome.sources, outcome.source, outcome.rule, completed(outcome), { actor: c.name }) }, { self: 'ACTOR' });
      delete request.requestId;
      scenarios.push({ name: 'Counterspell vaults itself', start: structuredClone(c), request,
        expected: { loadout: ['Alpha', 'Beta'], vault: ['Counterspell'] } });
    }
    for (const [name, chosen] of [['Vitality: Hit Point and Stress slots', ['hp', 'stress']], ['Vitality: Stress and thresholds', ['stress', 'thresholds']]] as const) {
      const c = holder([card('Alpha', 1), card('Vitality', 5, 'Blade')]);
      const outcome = await run(c, 'Vitality', 'action-choose', [[...chosen]]);
      scenarios.push({ name, start: structuredClone(c), request: batchOf(outcome, c.name, 'Vitality'), choices: chosen });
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
