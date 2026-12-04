// The after-roll claims a sheet takes on rolls in chat. The claims live per connection in `SheetSession.rollClaims`;
// ClaimTracker reads and changes them for one sheet's character.
import { currentSession, type RollClaims } from '../../core/session';
import type { RollRuleView } from '../../automation-v2/surfaces';
import type { PostedRoll } from './posted-roll';
import type { V2ChatAction } from './sheet-bus';

/** How many claims, runs and chat controls a connection remembers per kind; the oldest are forgotten first. */
const REMEMBERED = 500;

type RuleRef = Pick<RollRuleView, 'source' | 'rule'>;

const remember = (set: Set<string>, key: string) => {
  set.add(key);
  if (set.size > REMEMBERED) set.delete(set.values().next().value!);
};

/** The key of a rule's trigger on a posted roll: roll, source and rule. */
export const claimKey = (posted: Pick<PostedRoll, 'key'>, view: RuleRef) => `${posted.key}:${view.source.key}:${view.rule.id}`;

/**
 * The per-roll claims a rule takes when it is applied, as the host records them in the roll's `featureUses`: its own claim
 * unless the trigger is `repeatable`, and its claim group (of the source, or of the character with `groupScope: "actor"`).
 */
export function ruleClaims(actor: string, view: RuleRef): string[] {
  const trigger = view.rule.trigger;
  if (trigger.type !== 'roll') return [];
  return [...trigger.repeatable ? [] : [`${actor}:v2:${view.source.key}:${view.rule.id}`],
    ...trigger.group === undefined ? [] : [trigger.groupScope === 'actor' ? `${actor}:v2:group:${trigger.group}`
      : `${actor}:v2:${view.source.key}:group:${trigger.group}`]];
}

export class ClaimTracker {
  /**
   * @param claims the claims of the current connection, read on every use
   * @param actor the sheet's Online Play character ID, or `self` for a sheet without one
   */
  constructor(private readonly claims: () => RollClaims, readonly actor: string) {}

  /** The claims the rule takes for this character when it is applied. */
  ruleClaims(view: RuleRef): string[] {
    return ruleClaims(this.actor, view);
  }

  /** Whether a rule's claim on this roll is taken: by the host (the roll's `featureUses`, also after a reconnect) or by this client. */
  isClaimed(posted: PostedRoll, view: RuleRef): boolean {
    const uses = posted.message.featureUses ?? [];
    return this.ruleClaims(view).some(claim => uses.includes(claim) || this.claims().claimed.has(`${posted.key}|${claim}`));
  }

  /** Takes the rule's claims on this roll on this client, before its run commits. */
  take(posted: PostedRoll, view: RuleRef): void {
    for (const claim of this.ruleClaims(view)) remember(this.claims().claimed, `${posted.key}|${claim}`);
  }

  /** Releases claims this sheet took for a rule that then posted and applied nothing, so it can be used again. */
  release(posted: PostedRoll, view: RuleRef): void {
    for (const claim of this.ruleClaims(view)) this.claims().claimed.delete(`${posted.key}|${claim}`);
  }

  /** Whether the trigger with this claim key is running on this client. */
  isRunning(key: string): boolean {
    return this.claims().running.has(key);
  }

  startRun(key: string): void {
    this.claims().running.add(key);
  }

  endRun(key: string): void {
    this.claims().running.delete(key);
  }

  /** Marks the automatic triggers of a posted roll as run; false when they ran already. */
  startAutomatic(posted: PostedRoll): boolean {
    const { automaticRolls } = this.claims();
    if (automaticRolls.has(posted.key)) return false;
    remember(automaticRolls, posted.key);
    return true;
  }

  /** The chat control of an optional trigger this connection already built, so a redrawn chat card keeps its state. */
  manualAction(key: string): V2ChatAction | undefined {
    return this.claims().manualActions.get(key);
  }

  rememberManualAction(key: string, action: V2ChatAction): void {
    const { manualActions } = this.claims();
    manualActions.set(key, action);
    if (manualActions.size > REMEMBERED) manualActions.delete(manualActions.keys().next().value!);
  }
}

/** The claim tracker of a sheet's character on the current connection. */
export function claimTracker(opts: { actorId?: string }): ClaimTracker {
  return new ClaimTracker(() => currentSession().rollClaims, opts.actorId ?? 'self');
}
