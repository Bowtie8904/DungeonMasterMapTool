// Task J3: Copycat's card borrowing (`ActionDef.copycat`) as the reusable `borrowCard` step. The browser half: the converted
// Copycat entry against v1 (cost, once-per-long-rest limit, report), the step's closed operation and batch, a reuse fixture
// with another source, name and parameters, and the namespacing and clearing of a borrowed v2 card. The host half is
// `CopycatBorrowingV2Test` and `OnlineSessionServerTest` (the `/api/copycat` list and the batch).
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { liveCatalogText, v1CatalogText } from '../catalog-fixtures';
import { clearBorrowedCard, copycatCost, prepareBorrowedCard } from '../daggerheart/copycat';
import { mockCharacter, type CharacterSheet, type DomainCard } from '../daggerheart/data';
import { actionBlocker, type Automation as V1Automation } from '../daggerheart/engine';
import { buildBatch } from './batch';
import { loadCatalogSources } from './catalog';
import { convertV1Automation } from './convert-v1';
import { CatalogValidationError } from './diagnostics';
import { sheetContext, sheetSources } from './dispatch';
import { CANCELLED, runRule, type BorrowChoice, type Interactions, type RuntimeSource } from './runtime';
import type { Automation, Rule } from './schema';
import { actionReport, ruleBlocker } from './surfaces';
import { validateCatalog } from './validate';

type Entry = { id: string; name: string; level?: number; automation?: V1Automation | Automation };
const entries = (text: string) => (JSON.parse(text) as { entries: Entry[] }).entries;
const live = (id: string): Entry => structuredClone(entries(liveCatalogText('domain-cards.json')).find(item => item.id === id)!);
const original = (id: string): Entry => structuredClone(entries(v1CatalogText('domain-cards.json')).find(item => item.id === id)!);

function sheet(card: Entry, automation: Automation | V1Automation | undefined = card.automation): CharacterSheet {
  const c = mockCharacter();
  c.heritage = []; c.features = []; c.vault = []; c.inventory = []; c.effects = []; c.usage = {}; c.resources = {};
  c.hp.on = 0; c.stress.on = 0; c.hope.slots = 6; c.hope.on = 6;
  c.loadout = [{ name: card.name, domain: 'Grace', level: 9, recall: 3, cardType: 'Spell', text: '', instanceId: 'c1', automation } as never];
  return c;
}
const copycat = (): CharacterSheet => sheet(live('copycat'));
const source = (c: CharacterSheet, name: string): RuntimeSource => sheetSources(c).sources.find(item => item.name === name)!;
const choice = (level: number, name = 'Flight'): BorrowChoice => ({ actor: 'lender', from: 'Lena', name, level });

async function run(c: CharacterSheet, name: string, rule: string, interactions: Interactions) {
  const src = source(c, name);
  const ctx = { ...sheetContext(c, { sources: sheetSources(c).sources, fear: { value: 0, max: 12 } }), interactions };
  return { result: await runRule(ctx, src, rule), src, ctx };
}

describe('J3 conversion of Copycat', () => {
  it('converts the maintained Copycat entry to one borrowCard step, the card\'s Hope, its use and a report', () => {
    const { legacy, sources } = loadCatalogSources({ format: 'dmmap-daggerheart', version: 1, category: 'domain-cards', entries: [original('copycat')] });
    expect(legacy).toEqual([]);
    expect(sources).toHaveLength(1);
    const rule = (live('copycat').automation as Automation).rules.find(item => item.id === 'action-use')!;
    expect(rule.steps.map(step => step.type)).toEqual(['borrowCard', 'spend', 'use', 'report']);
    expect(rule.steps[0]).toEqual({ type: 'borrowCard', prompt: 'Copycat - choose a domain card', maxLevel: 8, as: 'copied' });
    expect(rule.steps[1]).toMatchObject({ type: 'spend', resource: { track: 'hope' }, amount: { expr: 'ceil(results.copied.level / 2)' } });
  });

  it('rejects the fields v1\'s host ignores and a source limit other than once per long rest', () => {
    const reject = (automation: Record<string, unknown>) => {
      try { convertV1Automation(automation, 'domain-cards', '/automation'); }
      catch (error) { return (error as CatalogValidationError).diagnostics[0].path; }
      throw new Error('converted');
    };
    const uses = { max: 1, per: 'longRest' };
    const action = { id: 'use', label: 'Copycat', copycat: true };
    expect(reject({ uses, actions: [{ ...action, cost: { hope: 1 } }] })).toBe('/automation/actions/0/cost');
    expect(reject({ uses, actions: [{ ...action, steps: [] }] })).toBe('/automation/actions/0/steps');
    expect(reject({ uses: { max: 2, per: 'longRest' }, actions: [action] })).toBe('/automation/actions/0/copycat');
    expect(reject({ uses: { max: 1, per: 'rest' }, actions: [action] })).toBe('/automation/actions/0/copycat');
    expect(reject({ actions: [action] })).toBe('/automation/actions/0/copycat');
    expect(reject({ uses, actions: [{ ...action, copycat: false }] })).toBe('/automation/actions/0/copycat');
  });
});

describe('J3 parity with v1 (CopycatCards.cost, OnlineSessionServer.copycatAction)', () => {
  it.each([1, 2, 3, 4, 5, 6, 7, 8])('charges v1\'s Hope for a level %i card, spends the use and emits the borrowing', async level => {
    const { result, src, ctx } = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => choice(level) });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(copycatCost(level)).toBe(Math.ceil(level / 2));
    expect(result.operations.map(op => op.type)).toEqual(['borrowCard', 'spend', 'use', 'report']);
    expect(result.operations[0]).toEqual({ type: 'borrowCard', source: 'c1', actor: 'lender', card: 'Flight', level, maxLevel: 8 });
    expect(result.operations[1]).toMatchObject({ type: 'spend', amount: copycatCost(level), before: 6, after: 6 - copycatCost(level) });
    expect(result.operations[2]).toMatchObject({ type: 'use', source: 'c1', counter: 'source', used: 1, max: 1 });
    // v1: "Spent N Hope and the once-per-long-rest use. Copied from <source>; ends on any rest or when that actor vaults the card."
    const rule = src.automation.rules.find(item => item.id === 'action-use') as Rule;
    expect(actionReport(ctx, src, rule, result, { origin: 'sheet' } as never).lines).toEqual([`spent ${copycatCost(level)} Hope`,
      'Copied Flight from Lena; ends on any rest or when that actor vaults the original card.']);
  });

  it('is blocked once the use is spent, as v1\'s actionBlocker is', async () => {
    const v1 = sheet(original('copycat'));
    const v2 = copycat();
    const v1Action = (original('copycat').automation as V1Automation).actions![0];
    expect(actionBlocker(v1, 'card:Copycat', original('copycat').automation as V1Automation, v1Action)).toBeNull();
    const ctx = () => ({ ...sheetContext(v2, { sources: sheetSources(v2).sources, fear: { value: 0, max: 12 } }), interactions: {} });
    const rule = (): Rule => source(v2, 'Copycat').automation.rules.find(item => item.id === 'action-use')!;
    expect(await ruleBlocker(ctx(), source(v2, 'Copycat'), rule())).toBeUndefined();
    v1.usage['card:Copycat'] = { used: 1, per: 'longRest' };
    const v1Blocker = actionBlocker(v1, 'card:Copycat', original('copycat').automation as V1Automation, v1Action);
    expect(v1Blocker).toBeTruthy();
    v2.automationState = { version: 1, sources: { c1: { source: { kind: 'card', name: 'Copycat' }, counters: { source: { used: 1, per: 'longRest' } } } } };
    expect(await ruleBlocker(ctx(), source(v2, 'Copycat'), rule())).toBe(v1Blocker);
  });

  it('cannot pay for a card it cannot afford, and a cancelled choice changes nothing', async () => {
    const poor = copycat();
    poor.hope.on = 1;
    const broke = await run(poor, 'Copycat', 'action-use', { borrowCard: () => choice(8) });
    expect(broke.result.status).toBe('failed');
    const cancelled = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => CANCELLED });
    expect(cancelled.result.status).toBe('cancelled');
  });

  it('refuses a card above the maximum level, an unnamed lender and a missing picker', async () => {
    const level9 = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => choice(9) });
    expect(level9.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction' }] });
    const unnamed = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => ({ ...choice(3), actor: '' }) });
    expect(unnamed.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction' }] });
    const none = await run(copycat(), 'Copycat', 'action-use', {});
    expect(none.result).toMatchObject({ status: 'failed', diagnostics: [{ code: 'interaction' }] });
  });

  it('commits as one batch whose borrowCard operation names the lender, the card and its level', async () => {
    const { result, src, ctx } = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => choice(4, 'Safe Haven') });
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'hero' }, source: src, rule: 'action-use' });
    expect(batch.operations.find(op => op.type === 'borrowCard')).toEqual(
      { type: 'borrowCard', source: 'c1', actor: 'lender', card: 'Safe Haven', level: 4, maxLevel: 8 });
  });

  it('builds the batch pinned in j3-copycat-batch.json, which the host test applies', async () => {
    const { request } = JSON.parse(readFileSync(new URL('../../../src/test/resources/daggerheart/automation-v2/j3-copycat-batch.json', import.meta.url), 'utf8')) as
      { request: unknown };
    const { result, src, ctx } = await run(copycat(), 'Copycat', 'action-use', { borrowCard: () => choice(3) });
    if (result.status !== 'completed') throw new Error('not completed');
    const batch = buildBatch(ctx.state, result, { actor: 'self', actors: { self: 'ACTOR' }, source: src, rule: 'action-use' });
    const pinned = JSON.parse(JSON.stringify(request).replaceAll('ROW', 'c1').replaceAll('LENDER', 'lender')) as { operations: unknown[] };
    expect(JSON.parse(JSON.stringify(batch))).toEqual(pinned);
  });
});

describe('J3 reuse: another source, name and parameters', () => {
  // A level-4 "Mimic" that costs the card's level in Stress and reports by its own wording; nothing here names Copycat.
  const mimic: Automation = { rules: [{ id: 'use', label: 'Mimic', trigger: { type: 'action' }, steps: [
    { type: 'borrowCard', prompt: 'Mimic whom?', maxLevel: 4, as: 'target' },
    { type: 'spend', resource: { track: 'stress' }, amount: { expr: 'results.target.level' } },
    { type: 'report', text: 'Mimicked {card} of {who}.', values: { card: { expr: 'results.target.name' }, who: { expr: 'results.target.from' } } },
  ] }] };

  it('validates in a catalog and asks the picker with its own prompt and maximum', async () => {
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', label: 'Fixture',
      entries: [{ id: 'mimic', name: 'Mimic', automation: mimic }] })).not.toThrow();
    const requests: unknown[] = [];
    const c = sheet({ id: 'mimic', name: 'Mimic' }, mimic);
    const { result } = await run(c, 'Mimic', 'use', { borrowCard: request => { requests.push(request); return choice(3, 'Bolt'); } });
    expect(requests).toEqual([{ prompt: 'Mimic whom?', maxLevel: 4 }]);
    expect(result.status).toBe('completed');
    if (result.status !== 'completed') return;
    expect(result.operations[0]).toEqual({ type: 'borrowCard', source: 'c1', actor: 'lender', card: 'Bolt', level: 3, maxLevel: 4 });
    expect(result.operations[1]).toMatchObject({ type: 'spend', amount: 3 });
    const above = await run(sheet({ id: 'mimic', name: 'Mimic' }, mimic), 'Mimic', 'use', { borrowCard: () => choice(5) });
    expect(above.result.status).toBe('failed');
  });
});

describe('J3 borrowed v2 cards', () => {
  const grouped = (): DomainCard => ({ name: 'Stance Card', level: 3, domain: 'Grace', type: 'Ability', recall: 1, text: '', automation: { rules: [
    { id: 'use', label: 'Take stance', trigger: { type: 'action' }, steps: [{ type: 'applyEffect', effect: { key: 'Stance', name: 'Stance',
      kind: 'buff', duration: 'rest', stacking: 'stack', group: 'stance' } }] }] } as never });

  it('namespaces a v2 effect name and group so the copied card still validates', () => {
    const borrowed = prepareBorrowedCard(grouped());
    const effect = (borrowed.automation as unknown as Automation).rules[0].steps[0] as { effect: { name: string; group: string } };
    expect(effect.effect.name).toBe('Copycat/Stance Card: Stance');
    // v1 prefixes a group with "/", which a v2 ID cannot hold; the v2 form is the same prefix as an ID.
    expect(effect.effect.group).toBe('Copycat_Stance_Card_stance');
    expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards', label: 'Fixture',
      entries: [{ id: 'copied', name: 'Stance Card', automation: borrowed.automation }] })).not.toThrow();
    const v1 = prepareBorrowedCard({ ...grouped(), automation: { actions: [{ id: 'a', label: 'A', steps: [{ op: 'effect', effect: { name: 'E', kind: 'buff', group: 'stance' } }] }] } as never });
    expect(JSON.stringify(v1.automation)).toContain('"group":"Copycat/Stance Card/stance"');
  });

  it('removes a v2 borrowed card\'s saved state, effects and pools with it, and nothing else', () => {
    const c = copycat();
    const row = c.loadout[0];
    row.borrowedCard = { sourceActorId: 'lender', sourceActorName: 'Lena', card: prepareBorrowedCard(live('flight') as never) } as never;
    c.effects.push({ id: 'e1', name: 'Copycat/Flight: Flying', kind: 'buff', until: 'rest', sourceKey: 'c1/borrowed' } as never,
      { id: 'e2', name: 'Other', kind: 'buff', until: 'rest', sourceKey: 'c1' } as never,
      { id: 'e3', name: 'Elsewhere', kind: 'buff', until: 'rest', sourceKey: 'c10/borrowed' } as never);
    c.resources = { 'Copycat/Flight/flight': 2, other: 1 };
    c.automationState = { version: 1, sources: {
      c1: { source: { kind: 'card', name: 'Copycat' }, counters: { source: { used: 1, per: 'longRest' } } },
      'c1/borrowed': { source: { kind: 'borrowed', name: 'Flight' }, counters: { flight: { used: 1, per: 'rest' } } },
      'c1/borrowed/spell:Lift': { source: { kind: 'spell', name: 'Lift' }, state: { x: 1 } },
      'c10/borrowed': { source: { kind: 'borrowed', name: 'Other' }, state: { y: 1 } },
    } } as never;
    clearBorrowedCard(c, row);
    expect(row.borrowedCard).toBeUndefined();
    expect(c.effects.map(effect => effect.id)).toEqual(['e2', 'e3']);
    expect(c.resources).toEqual({ other: 1 });
    expect(Object.keys((c.automationState as { sources: Record<string, unknown> }).sources).sort()).toEqual(['c1', 'c10/borrowed']);
  });
});
