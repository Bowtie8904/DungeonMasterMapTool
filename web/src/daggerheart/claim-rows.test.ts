// Claim rows: a claim that opens a feature action of the effect it applies (`trigger.opens`, test-claim-opens-action-card), and an
// effect that both a claim and the source's own uses apply (test-claimed-ward-card): a claim's effect is keyed per inviting character
// (`claim:<actor>:<key>`), so its stacking removes only the same caster's claimed effect.
import { afterEach, describe, expect, it, vi } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { sheetSources } from './automation/dispatch';
import type { Automation, Category, Effect, Rule } from '../automation/schema';
import type { CommitRequest } from './automation/surfaces';
import { installFakeDom } from '../test-support/fake-dom';
import type { ChatMessage } from '../protocol';
import { syncAutomationState } from './automation-state';
import { sharedText } from './text-catalog';
import { emptyCharacter, type CharacterSheet } from './data';
import { claimButton } from './sheet/sheet-actions';

type Entry = { id: string; name: string; automation: Automation };
const card = (id: string): Entry => testEntry<Entry>('domain-cards', id);
const ruleOf = (automation: unknown, id: string): Rule => (automation as Automation).rules.find(item => item.id === id)!;
const effectOf = (rule: Rule): Effect => {
  const found: Effect[] = [];
  const walk = (steps: Rule['steps']) => steps.forEach(step => { if (step.type === 'applyEffect') found.push(step.effect); });
  walk(rule.steps);
  return found[0];
};

afterEach(() => vi.unstubAllGlobals());

const OPENS = 'test-claim-opens-action-card';
const cannonball = (): Automation => card(OPENS).automation;
/** The effect a throw claim applies and the feature action it opens. */
const opened = () => {
  const trigger = ruleOf(cannonball(), 'action-launch-claim-strength').trigger as Extract<Rule['trigger'], { type: 'claim' }>;
  return trigger.opens!;
};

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

describe('a claim that opens a feature action', () => {
  it('opens the attack on the claimant\'s sheet once the claim was applied', async () => {
    installFakeDom();
    const automation = cannonball();
    const name = card(OPENS).name;
    const message = report('claim:caster:feat-1', name, 'card', 'domain-cards', automation, ['action-launch-claim-strength']);
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    // The host stores what the claim applied and answers with the sheet; the claimant's sheet then holds the effect.
    const commit = vi.fn(async (request: CommitRequest) => {
      for (const op of request.runs[0].result.operations) {
        if (op.type !== 'applyEffect') continue;
        const { duration, ...definition } = structuredClone(op.effect) as unknown as Effect & Record<string, unknown>;
        c.effects.push({ ...definition, id: op.id, until: duration, source: name, sourceActorId: 'caster', sourceKey: 'claim:caster:feat-1',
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
    // The feature attack is the Strength attack roll of the feature the claim opens.
    const { effect, feature, rule } = opened();
    const attack = effectOf(ruleOf(automation, 'action-launch-claim-strength')).features![feature].automation!.rules.find(item => item.id === rule)!;
    expect(rolls).toEqual([{ trait: 'Strength', attack: true, title: expect.stringContaining(attack.texts!.roll!) }]);
    expect(sheetSources(c).sources.some(source => source.kind === 'effectFeature' && source.name === effect)).toBe(true);
  });

  it('tells the claimant to open the effect when the sheet does not hold it yet', async () => {
    installFakeDom();
    const automation = cannonball();
    const message = report('claim:caster:feat-1', card(OPENS).name, 'card', 'domain-cards', automation, ['action-launch-claim-agility']);
    const c = sheet();
    expect(syncAutomationState(c)).toBeUndefined();
    const claim = (await claimButton(c, { commit: async () => true }, { id: message.id, ts: message.ts, claims: message.actionBenefits! }, 'action-launch-claim-agility'))!;
    const outcome = await claim.run();
    expect(await outcome.open!()).toBe(sharedText('sheet.action.effectReady', { effect: opened().effect }));
  });
});

describe('effects both a claim and the source\'s own uses apply', () => {
  const WARD = 'test-claimed-ward-card';
  const ward = () => card(WARD).automation;
  /** The effect's key and the stacking of each rule that applies it. */
  const effectKey = () => effectOf(ruleOf(ward(), 'action-use')).key;

  it('applies the effect per caster from a claim, per source from the host-run action and by name from the browser trigger', () => {
    // The test card declares the three stackings the runtime tests below rely on.
    expect(['action-use-claim-ward', 'action-use', 'trigger-use-claim-ward', 'trigger-use'].map(id => effectOf(ruleOf(ward(), id)).stacking))
      .toEqual(['replaceSource', 'replaceSource', 'replaceSource', 'replaceKey']);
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
    const effect = effectKey();
    // The claimant's own cast (a host-run action: its own source key) stays beside the claim.
    expect(await claimOps(ward(), 'action-use-claim-ward', 'claim:caster:card-1', [{ name: effect, sourceKey: 'card-1', sourceActorId: 'ally' }]))
      .toEqual([['applyEffect', effect]]);
    // The same caster's earlier claim is replaced; another caster's stays.
    expect(await claimOps(ward(), 'action-use-claim-ward', 'claim:caster:card-1', [{ name: effect, sourceKey: 'claim:caster:card-1', sourceActorId: 'caster' }]))
      .toEqual([['removeEffect', 'held-0'], ['applyEffect', effect]]);
    expect(await claimOps(ward(), 'action-use-claim-ward', 'claim:caster:card-1', [{ name: effect, sourceKey: 'claim:other:card-1', sourceActorId: 'other' }]))
      .toEqual([['applyEffect', effect]]);
  });

  it('keeps the claimant\'s own cast when the claim of the by-name trigger applies the effect', async () => {
    // The trigger's own `replaceKey` stacking replaces any same-named effect that is not DM-managed; a claim of the same trigger
    // replaces only that caster's claim, leaving the claimant's own cast.
    expect(await claimOps(ward(), 'trigger-use-claim-ward', 'claim:caster:card-1', [{ name: effectKey(), sourceKey: 'card-1' }]))
      .toEqual([['applyEffect', effectKey()]]);
  });
});
