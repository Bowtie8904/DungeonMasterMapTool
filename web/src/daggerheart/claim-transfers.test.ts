// Cross-actor transfers: the claim rule of the test card Test Stress Transfer Card also changes the inviting character
// (`event.claim.source`). The fixture holds the claim batches the claimant's sheet sends for it.
import { readFileSync, writeFileSync } from 'node:fs';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { runRule } from '../automation/runtime';
import { sheetContext, sheetSources } from './automation/dispatch';
import type { Automation as V2Automation, Rule } from '../automation/schema';
import { validateCatalog } from '../automation/validate';
import { installFakeDom } from '../test-support/fake-dom';
import { syncAutomationState } from './automation-state';
import { CASES, claimant, claimBatch, fixturePath, report, stressTransfer, type TransferCase } from '../test-support/transfer-claims';
import { claimButton } from './sheet/sheet-actions';

interface Fixture { description: string; converted: { id: string; automation: V2Automation }; cases: (TransferCase & { batch: Record<string, unknown> })[] }

afterEach(() => vi.unstubAllGlobals());

/** The test card's own wording of its claim rule: the report title and line, and the reason a claim is unavailable. */
function claimTexts(): { title: string; line: string; unavailable: string } {
  const claim = stressTransfer().automation.rules.find(rule => rule.id === 'action-use-claim-transfer')!;
  const step = (type: string) => claim.steps.find(item => item.type === type) as unknown as { text: string; unavailable: string };
  return { title: claim.texts!.reportTitle!, line: step('report').text, unavailable: step('require').unavailable };
}

const fill = (template: string, values: Record<string, string | number>) =>
  template.replace(/\{(\w+)\}/g, (_match, key: string) => String(values[key]));

/** The claim batches of the cases, one after the other (each spies on the shared crypto). */
async function sequentially() {
  const cases = [];
  for (const item of CASES) cases.push({ ...item, batch: await claimBatch(item) });
  return cases;
}

describe('the stress transfer claim rule', () => {
  it('holds the test card\'s claim rule, and the shared fixture holds the test card', async () => {
    const { automation } = stressTransfer();
    if (process.env.UPDATE_CLAIM_TRANSFERS_FIXTURE === '1')
      writeFileSync(fixturePath, JSON.stringify({ description: 'Cross-actor transfers. `converted` is the automation of the test card Test Stress '
        + 'Transfer Card (src/test/resources/test-catalogs; asserted by claim-transfers.test.ts); `cases` hold the claim batches the claimant\'s '
        + 'sheet sends for it. Rewrite with UPDATE_CLAIM_TRANSFERS_FIXTURE=1.', converted: { id: 'test-stress-transfer-card', automation },
        cases: await sequentially() }, null, 1) + '\n');
    const fixture = JSON.parse(readFileSync(fixturePath, 'utf8')) as Fixture;
    expect(fixture.converted.automation).toEqual(automation);
    const invite = automation.rules.find(rule => rule.invite);
    expect(invite?.invite).toEqual({ rules: ['action-use-claim-transfer'] });
    const claim = automation.rules.find(rule => rule.id === 'action-use-claim-transfer') as Rule;
    expect(claim.trigger).toEqual({ type: 'claim', exclusive: true });
    expect(claim.steps.map(step => step.type)).toEqual(['require', 'requestAmount', 'change', 'change', 'change', 'report']);
    // The inviting character's side is named by `event.claim.source`; the claimant's own side has no target.
    expect(claim.steps.filter(step => step.type === 'change').map(step => step.type === 'change' && step.target?.expr)).toEqual([undefined,
      'event.claim.source', 'event.claim.source']);
  });

  it('validates and rejects a claim change of anything else than a core track of the inviting character', () => {
    const rule = (steps: unknown[]) => ({ format: 'dmmap-daggerheart' as const, version: 2 as const, category: 'domain-cards' as const,
      entries: [{ id: 'x', name: 'X', automation: { rules: [{ id: 'c', label: 'C', texts: { chatButton: 'C', reportTitle: 'C' }, trigger: { type: 'claim' }, steps }] } }] });
    const source = { expr: 'event.claim.source' };
    expect(() => validateCatalog(rule([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, target: source }]) as never)).not.toThrow();
    expect(() => validateCatalog(rule([{ type: 'change', resource: { track: 'gold' }, operation: 'gain', amount: 1, target: source }]) as never))
      .toThrow(/marks hp, stress or armor and gains hope of the inviting character only/);
    expect(() => validateCatalog(rule([{ type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 1, target: { expr: 'actor' } }]) as never))
      .toThrow(/only the claimant or the inviting character/);
    // The inviting character is read only by a claim rule.
    const action = rule([]);
    action.entries[0].automation.rules[0] = { id: 'c', label: 'C', trigger: { type: 'action' }, steps: [{ type: 'change', resource: { track: 'hope' }, operation: 'gain',
      amount: 1, target: source }] } as never;
    expect(() => validateCatalog(action as never)).toThrow(/event/);
  });
});

describe('the stress transfer on the claimant\'s sheet', () => {
  for (const item of CASES) {
    it(`claims ${item.name} and transfers the Stress to the inviting character`, async () => {
      const batch = await claimBatch(item);
      const stress = item.claimant.stress, caster = item.caster;
      const hopeGained = Math.min(item.amount, caster.hope.max - caster.hope.current);
      // The claimant clears the Stress, the caster marks it and gains Hope capped by its Hope track.
      expect((batch.operations as { type: string }[]).filter(operation => operation.type === 'change')).toEqual([
        expect.objectContaining({ type: 'change', operation: 'clear', amount: item.amount, resource: { resource: { actor: 'ally', track: 'stress' } },
          before: stress, after: stress - item.amount }),
        expect.objectContaining({ type: 'change', operation: 'mark', amount: item.amount, resource: { resource: { actor: 'caster', track: 'stress' } },
          before: caster.stress.marked, after: caster.stress.marked + item.amount }),
        expect.objectContaining({ type: 'change', operation: 'gain', amount: hopeGained, resource: { resource: { actor: 'caster', track: 'hope' } },
          before: caster.hope.current, after: caster.hope.current + hopeGained })]);
      expect(batch).toMatchObject({ actorId: 'ally', rule: 'action-use-claim-transfer', claim: { benefit: 'action-use-claim-transfer' },
        reports: [{ title: claimTexts().title, lines: expect.arrayContaining([fill(claimTexts().line, { amount: item.amount, from: 'Ally', to: 'Caster', hope: hopeGained })]) }] });
    });
  }

  it('names the reported gain on the report operation, whatever the report step\'s wording', async () => {
    const reworded = '{to} +{hope} Hoffnung ({amount} Stress von {from})';
    const batch = await claimBatch(CASES[1], automation => {
      const step = automation.rules.find(rule => rule.id === 'action-use-claim-transfer')!.steps.find(item => item.type === 'report')!;
      (step as { text: string }).text = reworded;
    });
    const report = (batch.operations as { type: string }[]).find(operation => operation.type === 'report');
    // The gain change is the operation just before the report: the host restates the line from these, never from the text.
    expect(report).toEqual({ type: 'report', source: 'claim:caster:transfer', text: 'Caster +1 Hoffnung (2 Stress von Ally)',
      template: reworded, values: { to: 'Caster', hope: '1', amount: '2', from: 'Ally' }, changes: { hope: 1 } });
  });

  it('matches the shared fixture', async () => {
    const fixture = JSON.parse(readFileSync(fixturePath, 'utf8')) as Fixture;
    expect(fixture.cases.map(item => item.name)).toEqual(CASES.map(item => item.name));
    for (const item of fixture.cases) expect(await claimBatch(item), item.name).toEqual(item.batch);
  });

  it('offers the amount from the claimant\'s marked Stress and the inviting character\'s free slots', async () => {
    installFakeDom();
    const item = CASES[0];
    const { name, automation } = stressTransfer();
    const message = report('claim:caster:transfer', item, name, automation);
    const c = claimant(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const asked: { min: number; max: number }[] = [];
    // The caster has 2 free Stress slots and the claimant 3 marked: up to 2.
    const claim = (await claimButton(c, { interactions: () => ({ requestAmount: async request => { asked.push({ min: request.min, max: request.max }); return undefined as never; } }) },
      { id: 41, ts: 410, claims: message.actionBenefits! }, 'action-use-claim-transfer'))!;
    expect(claim.blocker).toBeUndefined();
    await claim.run();
    expect(asked).toEqual([{ min: 1, max: 2 }]);
  });

  it('blocks the claim while there is no Stress to move', async () => {
    installFakeDom();
    const { name, automation } = stressTransfer();
    for (const [mine, caster] of [[0, { marked: 4, max: 6 }], [3, { marked: 6, max: 6 }]] as const) {
      const item: TransferCase = { ...CASES[0], caster: { ...CASES[0].caster, stress: caster } };
      const c = claimant(2, mine);
      expect(syncAutomationState(c)).toBeUndefined();
      const claim = (await claimButton(c, {}, { id: 41, ts: 410, claims: report('claim:caster:transfer', item, name, automation).actionBenefits! },
        'action-use-claim-transfer'))!;
      expect(claim.blocker).toBe(claimTexts().unavailable);
    }
  });

  it('runs on the sheet context without the inviting character only as a reference error', async () => {
    const { automation } = stressTransfer();
    const c = claimant(2, 3);
    expect(syncAutomationState(c)).toBeUndefined();
    const source = { key: 'x', kind: 'card' as const, id: 'x', name: 'X', category: 'domain-cards' as const, automation, inactive: true };
    const result = await runRule({ ...sheetContext(c, { sources: [...sheetSources(c).sources, source] }) }, source, 'action-use-claim-transfer');
    expect(result.status).toBe('failed');
  });
});
