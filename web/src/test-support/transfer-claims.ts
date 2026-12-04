// Shared fixture builders of cross-actor transfers: the claim batches the claimant's sheet sends for the claim rule of the catalog
// card Share the Burden. claim-transfers.test.ts checks them against src/test/resources/daggerheart/automation-v2/g3c-transfer.json,
// which OnlineSessionServerTest replays through the real host.
import { fileURLToPath } from 'node:url';
import { vi } from 'vitest';
import { buildRequestBatch } from '../daggerheart/automation/batch';
import type { Automation as V2Automation } from '../automation/schema';
import type { CommitRequest } from '../daggerheart/automation/surfaces';
import { installFakeDom } from './fake-dom';
import type { ActionBenefitOption, ChatMessage } from '../protocol';
import { syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { claimButton } from '../daggerheart/sheet/sheet-actions';
import { liveCatalog } from './catalog-fixtures';

export const fixturePath = fileURLToPath(new URL('../../../src/test/resources/daggerheart/automation-v2/g3c-transfer.json', import.meta.url));

type Track = { marked: number; max: number };

/** One claim of Share the Burden: the claimant's sheet, the inviting character's tracks in the report and the Stress chosen. */
export interface TransferCase { name: string; claimant: { hope: number; stress: number }; caster: { stress: Track; hope: { current: number; max: number } };
  amount: number }

export const CASES: TransferCase[] = [
  // The Stress fits and the Hope track has room: 2 Stress move, and the caster gains 2 Hope.
  { name: 'share-the-burden', claimant: { hope: 2, stress: 3 }, caster: { stress: { marked: 4, max: 6 }, hope: { current: 1, max: 6 } }, amount: 2 },
  // The caster's Hope track holds only one more: the report names the Hope actually gained.
  { name: 'share-the-burden-hope-capped', claimant: { hope: 2, stress: 3 }, caster: { stress: { marked: 4, max: 6 }, hope: { current: 5, max: 6 } }, amount: 2 },
];

/** The catalog card Share the Burden as it is served; a fresh copy on every call. */
export function shareTheBurden(): { name: string; automation: V2Automation } {
  const catalog = liveCatalog<{ entries: { id: string; name: string; automation: V2Automation }[] }>('domain-cards');
  const entry = catalog.entries.find(item => item.id === 'share-the-burden')!;
  return { name: entry.name, automation: entry.automation };
}

export function claimant(hope: number, stress: number): CharacterSheet {
  const c = emptyCharacter('Ally');
  c.mancer = { done: true };
  c.hope.on = hope; c.hope.slots = 6; c.stress.on = stress; c.stress.slots = 6;
  return c;
}

/** The report the host builds for the invitation of Share the Burden (attachInvite), with the inviting character's tracks. */
export function report(source: string, item: TransferCase, name: string, automation: V2Automation): ChatMessage {
  const rules = automation.rules.filter(rule => rule.trigger.type === 'claim');
  const options: ActionBenefitOption[] = rules.map(rule => ({ id: rule.id, label: rule.label!, steps: [], source, rule: rule.id,
    ...rule.trigger.type === 'claim' && rule.trigger.exclusive && { exclusiveClaim: true } }));
  return { id: 41, ts: 410, fromId: 'caster-player', from: 'Caster', actorId: 'caster', text: `ACTION USED\n${name}\nCaster`,
    actionBenefits: { sessionId: 'session', actorIds: ['ally'], claimedBy: [], options,
      sources: { [source]: { name, kind: 'card', category: 'domain-cards', automation: { rules } } },
      sourceActor: { id: 'caster', name: 'Caster', tracks: { hp: { marked: 0, max: 6 }, stress: item.caster.stress, armor: { marked: 0, max: 6 },
        hope: item.caster.hope } } } };
}

/**
 * The claim batch the claimant's sheet sends for `item` (the host test fills in the message identity and the claimant); `edit` changes the
 * card's automation first (a reworded report step).
 */
export async function claimBatch(item: TransferCase, edit?: (automation: V2Automation) => void): Promise<Record<string, unknown>> {
  installFakeDom();
  const { name, automation } = shareTheBurden();
  edit?.(automation);
  const key = 'claim:caster:burden-v2';
  const option = automation.rules.find(rule => rule.trigger.type === 'claim')!.id;
  const message = report(key, item, name, automation);
  const c = claimant(item.claimant.hope, item.claimant.stress);
  if (syncAutomationState(c)) throw new Error('The sheet has no automation state');
  let ids = 0;
  const uuid = vi.spyOn(globalThis.crypto, 'randomUUID').mockImplementation(() => `claim-${item.name}-${ids++}` as `${string}-${string}-${string}-${string}-${string}`);
  try {
    const commit = vi.fn(async (_request: CommitRequest) => true);
    const claim = (await claimButton(c, { commit, commitReports: true,
      interactions: () => ({ requestAmount: async () => item.amount }) }, { id: 41, ts: 410, claims: message.actionBenefits! }, option))!;
    const outcome = await claim.run();
    if (!outcome.claimed) throw new Error(outcome.message ?? 'The claim was not applied');
    return JSON.parse(JSON.stringify(buildRequestBatch(commit.mock.calls[0][0], { self: 'ally', caster: 'caster' }))) as Record<string, unknown>;
  } finally {
    uuid.mockRestore();
  }
}
