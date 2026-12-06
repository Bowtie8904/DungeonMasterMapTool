/** An after-roll control of a roll's chat card, kept so that repainting the card reuses it. */
export interface RememberedChatAction {
  section: 'result' | 'feature' | 'other';
  element: HTMLElement;
  /** The control's button when its rule rolls damage (a `requestDamage` step); the Tag Team Roll panel clicks it. */
  damage?: HTMLButtonElement;
}

/** The after-roll claims this client took on posted rolls, and the controls it offered for them. */
export class RollClaims {
  /** Claims taken on a posted roll, as `<roll key>|<claim>`. */
  readonly claimed = new Set<string>();
  /** After-roll triggers running now, by roll, source and rule. */
  readonly running = new Set<string>();
  /** Posted rolls whose automatic after-roll triggers ran. */
  readonly automaticRolls = new Set<string>();
  /** The control of each optional after-roll trigger, by roll, source and rule. */
  readonly manualActions = new Map<string, RememberedChatAction>();
}

/**
 * The client state of one connection to the host: everything the sheets, rolls and host requests remember between
 * calls. Each page starts one session when it connects (`startSession`); code that reads this state deep inside the
 * sheet and automation modules reaches it through `currentSession()`.
 */
export class SheetSession {
  /** Sheet versions the host last confirmed, by actor: the `If-Match` of the next save. */
  readonly sheetVersions = new Map<string, string>();
  /** The sheet as the host stored it at a version, by actor: the baseline of a patch save. */
  readonly sheetBaselines = new Map<string, { version: string; sheet: object }>();
  /** Actors the DM disabled: their copied cards and automation are unavailable to others. */
  disabledActors: ReadonlySet<string> = new Set();
  readonly rollClaims = new RollClaims();
  /** Ally-damage reactions used from damage reports (`<message id>:<ts>:<actor>:<source>/<rule>`). */
  readonly usedAllyReactions = new Set<string>();
  /** Sources whose roll reward bonus could not be evaluated and were already reported. */
  readonly reportedRewardProblems = new Set<string>();
  private fear = 0;

  /**
   * @param dmSheetToken the bearer token of a DM sheet or DM chat page, which sends it instead of cookies; unset on
   *   player pages.
   */
  constructor(readonly dmSheetToken?: string) {}

  /** The GM's current Fear (0-12) as the host last reported it; `@fear` values and `fear` automation read it. */
  get gmFear(): number {
    return this.fear;
  }

  setGmFear(n: number | undefined): void {
    this.fear = Math.max(0, Math.floor(n ?? 0));
  }
}

let current = new SheetSession();

/** The session of this page's connection. Before a page starts one, an empty player session. */
export function currentSession(): SheetSession {
  return current;
}

/** Starts the session of a new connection, replacing the previous one, and returns it. */
export function startSession(options: { dmSheetToken?: string } = {}): SheetSession {
  current = new SheetSession(options.dmSheetToken || undefined);
  return current;
}
