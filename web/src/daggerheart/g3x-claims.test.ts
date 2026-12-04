// Claim rows of the catalog: a claim that opens a feature action of the effect it applies (`trigger.opens`, Cannonball), and an effect
// that both a claim and the source's own action apply (Rejuvenation Barrier, Spectral Mist): a claim's effect is keyed per inviting
// character (`claim:<actor>:<key>`), so its stacking removes only the same caster's claimed effect.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { liveCatalog } from '../test-support/catalog-fixtures';
import { sheetSources } from './automation/dispatch';
import type { Automation, Category, Effect, FormStep, Rule } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom } from '../test-support/fake-dom';
import type { ChatMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { emptyCharacter, type CharacterSheet } from './data';
import { claimButton } from './sheet/sheet-actions';

type Entry = { id: string; name: string; automation?: Record<string, unknown>; features?: { name: string; automation?: Record<string, unknown> }[] };
const entry = (file: string, id: string): Entry => liveCatalog<{ entries: Entry[] }>(file.replace('.json', '')).entries.find(item => item.id === id)!;
const ruleOf = (automation: unknown, id: string): Rule => (automation as Automation).rules.find(item => item.id === id)!;
const effectOf = (rule: Rule): Effect => {
  const found: Effect[] = [];
  const walk = (steps: Rule['steps']) => steps.forEach(step => { if (step.type === 'applyEffect') found.push(step.effect); });
  walk(rule.steps);
  return found[0];
};

afterEach(() => vi.unstubAllGlobals());

function cannonball(): Automation {
  const druid = entry('classes.json', 'druid');
  const beastform = druid.features!.find(feature => feature.name === 'Beastform')!.automation as unknown as Automation;
  const forms = beastform.rules.find(rule => rule.id === 'beastforms')!.steps as FormStep[];
  return forms.find(form => form.name === 'Armored Sentry')!.features!.find(feature => feature.name === 'Cannonball')!.automation!;
}

function sheet(): CharacterSheet {
  const c = emptyCharacter('Thrower');
  c.mancer = { done: true };
  c.hope.on = 2; c.hope.slots = 6; c.stress.on = 1; c.stress.slots = 6;
  return c;
}

function report(source: string, name: string, kind: string, category: Category, automation: Automation, ids: string[]): ChatMessage {
  const rules = automation.rules.filter(item => ids.includes(item.id));
  return { id: 41, ts: 410, fromId: 'caster-player', from: 'Caster', actorId: 'caster', text: `ACTION USED\n${name}\nCaster`,
    actionBenefits: { sessionId: 'session', actorIds: ['ally'], claimedBy: [],
      options: rules.map(item => ({ id: item.id, label: item.label!, steps: [], source, rule: item.id,
        ...item.trigger.type === 'claim' && item.trigger.exclusive && { exclusiveClaim: true } })),
      sources: { [source]: { name, kind, category, automation: { rules } } } } };
}

describe('Cannonball (a claim that opens a feature action) and the Druid class', () => {
  it('opens, for each throw claim, the attack of the feature its effect grants', () => {
    const automation = cannonball();
    for (const id of ['agility', 'strength']) {
      const claim = ruleOf(automation, `action-launch-claim-${id}`);
      expect(claim.trigger).toEqual({ type: 'claim', exclusive: true, opens: { effect: 'Cannonball Throw', feature: 0, rule: 'action-attack' } });
      const feature = effectOf(claim).features![0];
      expect(feature.automation!.rules.find(item => item.id === 'action-attack')).toMatchObject({ trigger: { type: 'action' } });
    }
    expect(ruleOf(automation, 'action-launch').invite).toMatchObject({ allowSourceOwner: true });
  });

  it('opens the attack on the claimant\'s sheet once the claim was applied', async () => {
    installFakeDom();
    const automation = cannonball();
    const message = report('claim:caster:feat-1', 'Cannonball', 'feature', 'classes', automation, ['action-launch-claim-strength']);
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    // The host stores what the claim applied and answers with the sheet; the claimant's sheet then holds the effect.
    const commit = vi.fn(async (request: CommitRequest) => {
      for (const op of request.runs[0].result.operations) {
        if (op.type !== 'applyEffect') continue;
        const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
        c.effects.push({ ...definition, id: op.id, until: duration, source: 'Cannonball', sourceActorId: 'caster', sourceKey: 'claim:caster:feat-1',
          params: op.params } as never);
      }
      expect(syncAutomationState(c)).toBeUndefined();
      return true;
    });
    const rolls: { trait?: unknown; attack?: boolean; title: string }[] = [];
    const performRoll = vi.fn(async (request: { trait?: unknown; attack?: boolean }, title: string) => { rolls.push({ trait: request.trait, attack: request.attack, title }); return undefined; });
    const claim = (await claimButton(c, { commit, performRoll: performRoll as never }, { id: message.id, ts: message.ts, claims: message.actionBenefits! },
      'action-launch-claim-strength'))!;
    expect(claim.blocker).toBeUndefined();
    const outcome = await claim.run();
    expect(outcome.claimed).toBe(true);
    expect(rolls).toEqual([]);
    expect(await outcome.open!()).toBe('');
    // The feature attack is the Strength attack roll of the "Cannonball Throw" feature.
    expect(rolls).toEqual([{ trait: 'Strength', attack: true, title: expect.stringContaining('Cannonball') }]);
    expect(sheetSources(c).sources.some(source => source.kind === 'effectFeature' && source.name === 'Cannonball Throw')).toBe(true);
  });

  it('tells the claimant to open the effect when the sheet does not hold it yet', async () => {
    installFakeDom();
    const automation = cannonball();
    const message = report('claim:caster:feat-1', 'Cannonball', 'feature', 'classes', automation, ['action-launch-claim-agility']);
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    const claim = (await claimButton(c, { commit: async () => true }, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'action-launch-claim-agility'))!;
    const outcome = await claim.run();
    expect(await outcome.open!()).toContain('Cannonball Throw is ready');
  });
});

describe('effects both a claim and the source\'s own action apply', () => {
  const mist = () => entry('domain-cards.json', 'spectral-mist').automation as unknown as Automation;
  const barrier = () => entry('domain-cards.json', 'rejuvenation-barrier').automation as unknown as Automation;

  it('uses three stackings: a claim per caster, a host-run action per source, a browser trigger by name', () => {
    expect(effectOf(ruleOf(mist(), 'action-use-claim-mist')).stacking).toBe('replaceSource');
    expect(effectOf(ruleOf(mist(), 'action-use')).stacking).toBe('replaceSource');
    expect(effectOf(ruleOf(barrier(), 'trigger-use-claim-barrier')).stacking).toBe('replaceSource');
    expect(effectOf(ruleOf(barrier(), 'trigger-use')).stacking).toBe('replaceKey');
  });

  /** The claim of `automation`'s option for a claimant that holds `held`, with the operations its run stages. */
  async function claimOps(automation: Automation, option: string, key: string, held: { name: string; sourceKey?: string; sourceActorId?: string }[]) {
    installFakeDom();
    const message = report(key, 'Card', 'card', 'domain-cards', automation, [option]);
    const c = sheet();
    c.hp.on = 3; c.hp.slots = 6; c.hope.on = 4;
    c.effects = held.map((effect, i) => ({ id: `held-${i}`, name: effect.name, kind: 'buff', until: 'manual', modifiers: [], source: 'Card',
      ...effect.sourceKey !== undefined && { sourceKey: effect.sourceKey }, ...effect.sourceActorId !== undefined && { sourceActorId: effect.sourceActorId } })) as never;
    expect(syncAutomationState(c)).toBeUndefined();
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const claim = (await claimButton(c, { commit }, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, option))!;
    await claim.run();
    return commit.mock.calls[0][0].runs[0].result.operations.filter(op => op.type === 'removeEffect' || op.type === 'applyEffect')
      .map(op => [op.type, op.type === 'removeEffect' ? op.id : (op.effect as { key: string }).key]);
  }

  it('keeps the claimant\'s own cast of the effect, and replaces only the same caster\'s earlier claim', async () => {
    const effect = 'Spectral Mist';
    // The claimant's own cast (a host-run action: its own source key) stays beside the claim.
    expect(await claimOps(mist(), 'action-use-claim-mist', 'claim:caster:card-1', [{ name: effect, sourceKey: 'card-1', sourceActorId: 'ally' }]))
      .toEqual([['applyEffect', effect]]);
    // The same caster's earlier claim is replaced; another caster's stays.
    expect(await claimOps(mist(), 'action-use-claim-mist', 'claim:caster:card-1', [{ name: effect, sourceKey: 'claim:caster:card-1', sourceActorId: 'caster' }]))
      .toEqual([['removeEffect', 'held-0'], ['applyEffect', effect]]);
    expect(await claimOps(mist(), 'action-use-claim-mist', 'claim:caster:card-1', [{ name: effect, sourceKey: 'claim:other:card-1', sourceActorId: 'other' }]))
      .toEqual([['applyEffect', effect]]);
  });

  it('replaces the effect by name for the barrier\'s own cast, a claimed one included', async () => {
    // The trigger's `replaceKey` stacking replaces any same-named effect that is not DM-managed, a claimed one included.
    const own = effectOf(ruleOf(barrier(), 'trigger-use'));
    expect(own.stacking).toBe('replaceKey');
    // A claim of the same barrier replaces only that caster's claim, leaving the claimant's own cast.
    expect(await claimOps(barrier(), 'trigger-use-claim-barrier', 'claim:caster:card-1', [{ name: 'Rejuvenation Barrier', sourceKey: 'card-1' }]))
      .toEqual([['applyEffect', 'Rejuvenation Barrier']]);
  });
});
