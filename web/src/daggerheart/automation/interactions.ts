// Automation interaction providers backed by the generic widgets. Cancelling a dialog
// returns CANCELLED, which cancels the whole run without staging anything.

import { noticeDialog } from '../../dialogs';
import { el } from '../../core/dom';
import { CANCELLED, type ChatRollRequest, type DamageRequest, type Interactions, type NestedRuns, type RollRequest } from '../../automation/runtime';
import type { CostPart, SheetCommit } from './surfaces';
import { amountDialog, choiceDialog, diceSelectionDialog, reportView, selectionDialog, summonDialog, type SelectionItem } from './widgets';
import type { CharacterIdentities } from '../game-choice';
import { formDialog } from '../druid-view';
import { composeForm } from '../../automation/transform';

export const BORROW_UNAVAILABLE = 'Borrowing a card is not available on this sheet. Nothing was applied.';
export const ROLL_REQUEST_UNAVAILABLE = 'Rolls requested by automation v2 rules are not available yet. Nothing was applied.';
export const COMMIT_UNAVAILABLE = 'Applying automation v2 results is not available yet. Nothing was applied or spent.';

/**
 * A requested roll's {@link NestedRuns} with the sheet's commit hooks. The roll is sent first, and nothing
 * host-bound comes before it: the roll owner calls `posted` once the roll was sent and the dialog's options joined, and the
 * requesting run then commits its staged prefix (its operations so far, joined options included) in the background, while
 * it goes on with the roll's result. The rest of the run commits after that prefix, in order.
 */
export type RollGate = NestedRuns & {
  /** The roll owner calls this once the requested roll was sent to the chat and the dialog's options joined the run. */
  posted?(): void;
  /**
   * Settles once the requesting run committed its operations (prefix and rest) or ended without. The roll owner holds the
   * posted roll's automatic after-roll triggers until then, so they start from the committed sheet and never stale its batch.
   */
  settled?: Promise<void>;
};

/** What a damage dialog needs to know about the action it belongs to, re-read on demand because the sheet changes while the dialog is open. */
export interface DamagePending {
  check(): Promise<{ cost: CostPart[]; blocker?: string }>;
  /** The requesting run: roll options selected in the dialog join it, so they commit with it as one batch. */
  nested?: NestedRuns;
  /**
   * Called once the damage roll was sent and the dialog's options joined the run: the requesting run continues and commits
   * its cost in the background. The dialog never waits for that commit, and does not call this when the send failed.
   */
  sent?: () => void;
}

export interface DialogInteractionOptions {
  /** Dialog title, usually the action label. */
  title: string;
  /** Title of the roll dialog a requested roll opens; defaults to `title`. */
  rollTitle?: string;
  /**
   * Makes a requested roll titled `title` and resolves its documented `event.roll` data, or undefined when the
   * player cancels. Without it, requested rolls show an in-app notice and cancel the run.
   */
  performRoll?: (request: RollRequest, title: string, rollSource?: import('../../protocol').RollSource, nested?: RollGate) => Promise<unknown>;
  /** Source of the rule requesting the roll. */
  rollSource?: import('../../protocol').RollSource;
  /** Display name of the source's sheet row (the feature, card, item or weapon), used in the chat roll's breakdown. */
  sourceLabel?: string;
  /**
   * Posts a plain roll to the chat for the roll owner and resolves whether it was sent. Without it, such rolls show an
   * in-app notice and cancel the run. The roller reports an unsent roll itself.
   */
  performChatRoll?: (request: ChatRollRequest, rollSource?: import('../../protocol').RollSource, sourceLabel?: string) => Promise<boolean>;
  /**
   * Opens the damage dialog of a damage request and resolves whether its roll was sent; `pending` gives the rule's current cost and blocker.
   * Without it, such requests show an in-app notice and cancel the run.
   */
  performDamage?: (request: DamageRequest, rollSource: import('../../protocol').RollSource | undefined, sourceLabel: string | undefined, pending: DamagePending) => Promise<boolean>;
  /**
   * Lets the player choose the card a `borrowCard` step borrows (the sheet lists the other characters' eligible cards)
   * and resolves it, or undefined when the player cancels. Without it, such steps show an in-app notice and cancel the run.
   */
  performBorrow?: (request: import('../../automation/runtime').BorrowRequest, title: string) => Promise<import('../../automation/runtime').BorrowChoice | undefined>;
  /** Cost and blocker of the running rule, handed to `performDamage`. */
  pending?: DamagePending;
  /** The portrait, player colour and ownership of an actor by ID, which the target and entity pickers show. */
  identities?: CharacterIdentities;
}

/** Runtime interactions shown as themed in-app dialogs. */
export function dialogInteractions(options: DialogInteractionOptions): Interactions {
  const select = async (prompt: string, items: SelectionItem[], min: number, max: number) =>
    await selectionDialog({ title: options.title, prompt, items, min, max }) ?? CANCELLED;
  const identity = (id: string) => options.identities?.(id);
  return {
    choose: async request => await choiceDialog({ title: options.title, prompt: request.prompt, items: request.options, min: request.min, max: request.max }) ?? CANCELLED,
    selectTargets: request => select(request.prompt, request.candidates.map(item => ({ id: item.id, label: item.name, identity: identity(item.id) })),
      request.min, request.max),
    selectEntities: request => select(request.prompt, request.candidates.map(item => ({ id: item.id, label: item.name, detail: item.kind,
      identity: identity(item.id) })), request.min, request.max),
    selectDice: async request => await diceSelectionDialog({ title: options.title, ...request }) ?? CANCELLED,
    requestAmount: async request => await amountDialog({ title: options.title, ...request }) ?? CANCELLED,
    // The summon dialog, titled by the action.
    summonEntities: async request => await summonDialog(request) ?? CANCELLED,
    // The sheet's card picker (Copycat's dialog).
    borrowCard: async request => {
      if (!options.performBorrow) {
        await noticeDialog(BORROW_UNAVAILABLE, options.title);
        return CANCELLED;
      }
      return await options.performBorrow(request, options.title) ?? CANCELLED;
    },
    // The Beastform dialog; a choice the step would refuse keeps it open with the step's message.
    transform: async request => await formDialog(request, choice => {
      composeForm(request.forms, choice, { group: '', label: request.label, tier: request.tier, evolution: request.evolution });
    }) ?? CANCELLED,
    requestRoll: async (request, nested) => {
      if (!options.performRoll) {
        await noticeDialog(ROLL_REQUEST_UNAVAILABLE, options.title);
        return CANCELLED;
      }
      return await options.performRoll(request, options.rollTitle ?? options.title, options.rollSource, nested) ?? CANCELLED;
    },
    requestChatRoll: async request => {
      if (!options.performChatRoll) {
        await noticeDialog(ROLL_REQUEST_UNAVAILABLE, options.title);
        return CANCELLED;
      }
      return await options.performChatRoll(request, options.rollSource, options.sourceLabel) || CANCELLED;
    },
    requestDamage: async (request, nested) => {
      if (!options.performDamage || !options.pending) {
        await noticeDialog(ROLL_REQUEST_UNAVAILABLE, options.title);
        return CANCELLED;
      }
      if (nested) options.pending.nested = nested;
      return await options.performDamage(request, options.rollSource, options.sourceLabel, options.pending) || CANCELLED;
    },
  };
}

/**
 * Default commit callback until host commits are connected: shows what would have been applied and applies nothing.
 * Resolves false so callers never treat the result as applied.
 */
export const unavailableCommit: SheetCommit = async request => {
  await noticeDialog(el('div', {}, el('p', {}, COMMIT_UNAVAILABLE), ...request.runs.map(run => reportView(run.report))), request.label);
  return false;
};
