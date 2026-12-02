// Automation v2 interaction providers backed by the generic widgets (backlog task D1). Cancelling a dialog
// returns CANCELLED, which cancels the whole run without staging anything.

import { noticeDialog } from '../dialogs';
import { el } from '../login';
import { CANCELLED, type ChatRollRequest, type DamageRequest, type Interactions, type NestedRuns, type RollRequest } from './runtime';
import type { CostPart, V2Commit } from './surfaces';
import { amountDialog, reportView, selectionDialog } from './widgets';

export const ROLL_REQUEST_UNAVAILABLE = 'Rolls requested by automation v2 rules are not available yet. Nothing was applied.';
export const COMMIT_UNAVAILABLE = 'Applying automation v2 results is not available yet. Nothing was applied or spent.';

/**
 * A requested roll's {@link NestedRuns} with the sheet's commit gate. The roll owner calls `beforeSend` when the player sends,
 * after the dialog's options joined: the requesting run commits its staged prefix (its operations so far, joined options
 * included) and this resolves whether it applied. The roll is posted only then, so a posted roll is never left unpaid.
 */
export type RollGate = NestedRuns & {
  beforeSend?(): Promise<boolean>;
  /** The roll owner calls this once the requested roll was sent to the chat. */
  posted?(): void;
  /**
   * Settles once the requesting run committed the rest of its operations (or ended without). The roll owner holds the
   * posted roll's automatic after-roll triggers until then, so they commit after the run and never stale its batch.
   */
  settled?: Promise<void>;
};

/** What a damage dialog needs to know about the action it belongs to, re-read on demand because the sheet changes while the dialog is open. */
export interface DamagePending {
  check(): Promise<{ cost: CostPart[]; blocker?: string }>;
  /** The requesting run: roll options selected in the dialog join it, so they commit with it as one batch. */
  nested?: NestedRuns;
  /**
   * Called when the player sends, before the roll is posted: the requesting run continues and commits its cost, and this
   * resolves whether it was applied. The dialog sends only then, and closes unsent otherwise; it calls this at most once per
   * roll (a retried send after a lost connection skips it).
   */
  beforeSend?: () => Promise<boolean>;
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
  performRoll?: (request: RollRequest, title: string, rollSource?: import('../protocol').RollSource, nested?: RollGate) => Promise<unknown>;
  /** Source of the rule requesting the roll. */
  rollSource?: import('../protocol').RollSource;
  /** Display name of the source's sheet row (the feature, card, item or weapon), used in the chat roll's breakdown. */
  sourceLabel?: string;
  /**
   * Posts a plain roll to the chat for the roll owner and resolves whether it was sent. Without it, such rolls show an
   * in-app notice and cancel the run. The roller reports an unsent roll itself.
   */
  performChatRoll?: (request: ChatRollRequest, rollSource?: import('../protocol').RollSource, sourceLabel?: string) => Promise<boolean>;
  /**
   * Opens the damage dialog of a damage request and resolves whether its roll was sent; `pending` gives the rule's current cost and blocker.
   * Without it, such requests show an in-app notice and cancel the run.
   */
  performDamage?: (request: DamageRequest, rollSource: import('../protocol').RollSource | undefined, sourceLabel: string | undefined, pending: DamagePending) => Promise<boolean>;
  /** Cost and blocker of the running rule, handed to `performDamage`. */
  pending?: DamagePending;
}

/** Runtime interactions shown as themed in-app dialogs. */
export function dialogInteractions(options: DialogInteractionOptions): Interactions {
  const select = async (prompt: string, items: { id: string; label: string; detail?: string }[], min: number, max: number) =>
    await selectionDialog({ title: options.title, prompt, items, min, max }) ?? CANCELLED;
  return {
    choose: request => select(request.prompt, request.options, request.min, request.max),
    selectTargets: request => select(request.prompt, request.candidates.map(item => ({ id: item.id, label: item.name })),
      request.min, request.max),
    selectEntities: request => select(request.prompt, request.candidates.map(item => ({ id: item.id, label: item.name, detail: item.kind })),
      request.min, request.max),
    requestAmount: async request => await amountDialog({ title: options.title, ...request }) ?? CANCELLED,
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
export const unavailableCommit: V2Commit = async request => {
  await noticeDialog(el('div', {}, el('p', {}, COMMIT_UNAVAILABLE), ...request.runs.map(run => reportView(run.report))), request.label);
  return false;
};
