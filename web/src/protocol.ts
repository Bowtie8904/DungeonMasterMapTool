export interface ImageLayer {
  id: string;
  hash?: string;
  url: string;
  x: number;
  y: number;
  width: number;
  height: number;
  rotationDeg: number;
  zIndex: number;
  /** Present for large images: full-resolution tiles from the host's tile pyramid. */
  pyramid?: import('./pyramid').PyramidInfo;
}

export interface Door {
  id: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  open: boolean;
  kind?: string;
  locked?: boolean;
}

export interface Light {
  id: string;
  x: number;
  y: number;
  range: number;
  brightness: number;
  /** Missing on older hosts; defaults to wall blocking. */
  castsShadows?: boolean;
  revealMode?: 'PERSISTENT' | 'WHILE_LIT' | 'NONE';
  color?: string;
  on: boolean;
  /** Present only when the light flickers. */
  flicker?: { strength: number; speed: number };
}

export interface Overlay {
  id: string;
  ownerId?: string | null;
  ownerCampaignId?: string | null;
  type: string;
  x: number;
  y: number;
  width: number;
  height: number;
  radius: number;
  strokeWidth: number;
  color: string;
  alpha: number;
  texture: string;
  border: boolean;
  points: number[];
  /** Procedural texture tile (hashed asset) and its scrolling layers [vx, vy, scale, alpha, pulse, pulseHz]. */
  tile?: string;
  soft?: boolean;
  tileCells?: number;
  featherCells?: number;
  featherPasses?: number;
  layers?: number[][];
  emits?: boolean;
  /** False = drawn on the floor below tokens and affected by light; otherwise above tokens, unaffected. */
  above?: boolean;
  lightStrength?: number;
  /** Light reach beyond the shape edge, in grid cells. */
  lightRange?: number;
  flicker?: number;
  flickerSpeed?: number;
}

export interface EffectTexture {
  id: string;
  label: string;
  color: string | null;
  emits: boolean;
  above: boolean;
}

export interface Measurement {
  id: string;
  ownerId: string;
  color?: string;
  kind: 'distance' | 'radius' | 'cone' | 'rect';
  x1: number;
  y1: number;
  x2: number;
  y2: number;
}

export interface Ping {
  x: number;
  y: number;
  startMs: number;
  durationMs: number;
}

export interface IndoorData {
  originX: number;
  originY: number;
  cellSize: number;
  cols: number;
  rows: number;
  /** java.util.BitSet bytes, base64. */
  inside: string;
  /** One byte (0-255) per cell, base64; absent when daylight through openings is off. */
  daylight?: string;
  nightDarkness: number;
  night: number[];
  /** False when indoor ambient/lights do not apply (night or indoor darkness off); the grid still drives weather. */
  lighting?: boolean;
}

export interface TextBoxState {
  id: string;
  x: number;
  y: number;
  width: number;
  height: number;
  background: string;
  border: string;
  runs: Array<{ text: string; size: number; color: string }>;
}

export interface Lighting {
  ambient: number;
  /** Peak strength (0..1) of the coloured highlight at the centre of each light. */
  brightCore?: number;
  brightCoreRadius?: number;
  lightTint?: number;
  /** DM darkness scaling for colour tint only; player ambient darkness is unchanged. */
  tintDarknessFactor?: number;
  /** Host light-map divisor and pixel budget, so browser light blending matches the desktop. */
  lightMapScale?: number;
  lightMapMaxPixels?: number;
  /** Whether lights may flicker (global setting, off in performance mode). */
  flicker?: boolean;
  /** Time-of-day multiply tint, each channel 0..1. */
  tint?: [number, number, number];
  timeOfDay?: number | string;
}

export interface Weather {
  type: string;
  intensity: number;
  lightningIntervalSeconds: number;
  seed: number;
  /** Also drawn inside enclosed rooms (weather.<type>.indoors). */
  indoors?: boolean;
  particles?: number;
  color?: string;
  opacity?: number;
  flash?: { duration: number; opacity: number; brightness: number; color: string };
}

export interface Token {
  id: string;
  x: number;
  y: number;
  sizeTiles: number;
  rotationDeg?: number;
  /** Defeated adversary: drawn crossed out. */
  defeated?: boolean;
  name?: string;
  image?: string;
  color?: string;
  shape?: 'circle' | 'square';
  border?: boolean;
  zoom?: number;
  centerX?: number;
  centerY?: number;
  actorId?: string;
  controlledBy?: string[];
  /** Absent on legacy hosts, which cannot advertise movement exceptions. */
  phaseMovement?: boolean;
  movementBlocked?: string;
  conditions?: Array<{ id: string; type: 'hidden' | 'restrained' | 'vulnerable' | 'custom'; name: string; iconId?: string }>;
}

export interface FogGridInfo {
  originX: number;
  originY: number;
  cellSize: number;
  cols: number;
  rows: number;
}

export interface DmFog extends FogGridInfo {
  revealed?: string;
}

export interface Actor {
  id: string;
  name: string;
  ownerId: string;
  artwork?: string;
  testingCharacter?: boolean;
  disabled?: boolean;
}

/**
 * A benefit a chat report offers: a claim rule of the inviting character's source, named by its source instance key and rule,
 * which the claimant's sheet runs with `ActionBenefitSource` of the report.
 */
export interface ActionBenefitOption { id: string; label: string; source?: string; rule?: string; texts?: import('./daggerheart/texts').ActionTexts;
  /** Once anyone claims it, no one else may claim any option of the report. */
  exclusiveClaim?: boolean;
  /** Offered only to the inviting character. */
  sourceOnly?: boolean }

/** The damage a spell damage button of a chat report rolls (`actionDamage`). */
export interface SpellDamageSpec { dice: string; fixed?: boolean; extraDice?: number; type?: 'physical' | 'magic'; count?: 'spellcast' }

/** The source of v2 claim rules a chat report offers (task G3b2): its name, kind, category and the offered claim rules. */
export interface ActionBenefitSource { name: string; kind: string; category: string; automation: { rules: unknown[] } }

/**
 * The inviting character of a v2 report (task G3c): its Online Play character ID, name and core tracks when the report was posted.
 * A claim rule reads them as `event.claim.source`; the host applies a claim's change of the character to its live sheet.
 */
export interface ActionBenefitSourceActor { id: string; name: string;
  tracks: { hp: { marked: number; max: number }; stress: { marked: number; max: number }; armor: { marked: number; max: number };
    hope: { current: number; max: number } } }

export interface ChatMessage {
  helpAlly?: { helper: string; ally: string; die: number; feature?: string; spellcastOnly?: boolean; hopeSpent: number; evasion?: number };
  incomingDamage?: boolean;
  reactionPrompt?: { trait: 'Strength' | 'Agility' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge' };
  id: string | number;
  ts: number;
  fromId: string;
  from: string;
  fromArtwork?: string;
  toId?: string;
  to?: string;
  text: string;
  emote?: boolean;
  sharedCard?: import('./shared-cards').SharedCard;
  actorId?: string;
  restDice?: import('./daggerheart/rest').RestDie[];
  actionBenefits?: { options: ActionBenefitOption[]; actorIds: string[]; claimedBy: string[]; sessionId: string; allowSourceOwner?: boolean; stressCapacity?: number; maxClaims?: number; excludeSourceActor?: boolean;
    /** Task G3b2: the v2 claim rules the v2 options name, by source instance key (the inviting character's source). */
    sources?: Record<string, ActionBenefitSource>;
    /** Task G3c: the inviting character of a v2 report, which a claim rule reads as `event.claim.source`. */
    sourceActor?: ActionBenefitSourceActor };
  actionDamage?: { label: string; damage: SpellDamageSpec };
  /** `source` and `rule` (task G2e): a v2 follow-up, the source instance key and chat action rule its button runs. */
  actionFollowUp?: { name: string; id: string; label: string; source?: string; rule?: string };
  /** Client-trusted v2 roll operations committed in the same automation batch as this action. */
  automationRolls?: Array<Record<string, unknown>>;
  rollSource?: RollSource;
  /** Host announcement from the DM's End scene / New session buttons. */
  system?: 'sceneEnd' | 'newSession';
  /**
   * Task TX2a: the action report records a death move (the chat shows the "Death move" banner). Hosts before TX2a did not set it;
   * their death-move titles start with "Death move - ".
   */
  deathMoveReport?: true;
  /** DM chat page only (task DC2): the read-only "Player actions (n)" summary of the players' chat buttons. */
  dmActions?: DmPlayerActions[];
}

/** One player's chat action buttons on one message, as reported by `chatActions` (DM chat page only). */
export interface DmPlayerActions {
  playerId: string;
  name: string;
  actions: Array<{ label: string; disabled: boolean; detail?: string }>;
}

/** Description at roll time, independent of mechanics and the current sheet. */
export interface RollSource {
  name: string;
  text: string;
  source: string;
}

export interface RollContribution {
  label: string;
  expression: string;
  rollSource?: RollSource;
  notes?: Array<{ label: string; impact: string }>;
  /**
   * The `option:` roll tag of the roll option this contribution comes from (automation v2, task G2e); the host keeps it on the
   * breakdown entry, so after-roll rules can tell which option rolled which die (`event.roll.dice[].option`).
   */
  option?: string;
  /**
   * Task H1: the sides of dice of an option-tagged contribution that a feature maximized instead of rolling (each a constant
   * `+<sides>` of the expression). The host keeps it on the breakdown entry, and `event.roll.dice` lists each as a kept die at
   * its maximum (pool `maximized`), which a `repostRoll` can remove.
   */
  maximized?: number[];
  /**
   * Task TX3b: on every contribution of a damage roll a doubling option doubled (`outgoingDamage multiplier: 2`, the option rule's
   * explicit doubling flag): the doubling entry's breakdown label (the rule's `texts.doubled`) and the applied labels of the
   * doubling options (their own contributions and notes). The host resolves such a roll as one doubled roll; it no longer
   * recognizes doubling features by their labels. (A posted breakdown entry's `doubling: true` is the host's own flag.)
   */
  doublingOption?: { label: string; options: string[] };
  /** Task TX3b: the contribution of a combo option: the Combo Dice's breakdown label (`texts.combo`), rolled in its place. */
  combo?: string;
  /** Task TX3b: the contribution of a matching-dice option, which the host's matching dice bonus replaces. */
  matchingDice?: true;
}

export interface RollDetail extends RollContribution {
  /** Task TX3b: the host's Combo Dice entry of a posted damage roll (its dice cannot be removed or edited by other rules). */
  comboDice?: true;
  rolls: number[];
  total: number;
}

export interface RollMessage {
  /** Task TX3b: the host marked this roll's breakdown entries (`comboDice`); unmarked entries are never read by label. */
  markedEntries?: true;
  helpAlly?: { highest: number; helpers: number; sourceKeys: string[]; labels: string[] };
  deathrun?: { effectId: string; count: number };
  actionBenefits?: ChatMessage['actionBenefits'];
  id: string | number;
  ts: number;
  fromId: string;
  from: string;
  fromArtwork?: string;
  toId?: string;
  to?: string;
  expression: string;
  rolls: unknown;
  total: number;
  label?: string;
  kind?: string;
  difficulty?: number;
  breakdown?: RollDetail[];
  rollSource?: RollSource;
  secret?: boolean;
  /** DM chat page only: the real values of a DM secret roll (players get `?`, zeroed dice and a masked expression). */
  secretReal?: { expression: string; rolls: number[]; total: number };
  dmActions?: DmPlayerActions[];
  /** Hints echoed from the roller's sheet; only the roller's client acts on them. */
  ref?: string;
  actorId?: string;
  /** Comma separated roll targets, for example "attack,trait:Agility,action" or "damage". */
  source?: string;
  weapon?: string;
  /** Host-authoritative Hope/Fear override; dice and total remain unchanged. */
  outcome?: 'hope' | 'fear';
  /** Additional result rendered on a feature-check roll card. */
  featureRoll?: { name: string; result: number; consequence: string };
  deathMove?: 'avoid' | 'risk';
  deathResult?: { outcome: 'hope' | 'fear' | 'crit'; hope: number; fear: number; adjustedHope: number; bonus: number; budget: number; claimed: boolean; undying: boolean; converted?: boolean;
    /**
     * Task TX3c: the texts of the character's alternative recovery (Won't Stay Dead), from its death-move declaration: the chat
     * button and badge `title`, the recovery dialog's `confirm` button and `description` (a template of `{before}` and `{after}`,
     * the permanent HP). Rolls posted before TX3c lack it (stored chat history keeps the old wording).
     */
    undyingTexts?: { title: string; confirm: string; description: string } };
  /**
   * Feature actions already applied to this roll, keyed by actor and action id. Automation v2 after-roll rules add their
   * per-roll claims here as `<actor>:v2:<source>:<rule>` and `<actor>:v2:[<source>:]group:<group>` (G2b).
   */
  featureUses?: string[];
  /**
   * The roller's sheet-derived identity of the roll, derived by the host when the roll is posted (automation v2, G2b): the
   * weapon (`slot` and `source` only for an own weapon on a roll without spell damage) and the active domain card. Other
   * characters' sheets read it to evaluate ally and any after-roll triggers.
   */
  rollIdentity?: {
    weapon?: { name: string; range: string; damageType: string; own: boolean; slot?: 'primary' | 'secondary'; source?: string };
    spellCard?: { id: string; domain: string };
  };
  /** Present only on host-supported rolls; persisted and updated after the roller claims the reward. */
  rewardClaimed?: boolean;
}

export interface FeatureSheetMessage {
  type: 'sheetFeature';
  actorId: string;
  featureRevision: number;
  hp?: import('./daggerheart/data').Track;
  stress?: import('./daggerheart/data').Track;
  hope?: import('./daggerheart/data').Track;
  scars?: number;
  permanentHp?: number;
  longRestRevision?: number;
  vitalityBenefits?: Array<'hp' | 'stress' | 'thresholds'>;
  vitalityEffectRemoved?: boolean;
  spectralBlocked?: boolean;
  deathNarrative?: string;
  pendingDeathRoll?: { id: number; ts: number } | null;
  inventoryRevision?: number;
  compendiumRevision?: number;
  inventory?: import('./daggerheart/data').CharacterSheet['inventory'];
  loadout?: import('./daggerheart/data').CharacterSheet['loadout'];
  vault?: import('./daggerheart/data').CharacterSheet['vault'];
  armorTrack?: import('./daggerheart/data').Track;
  effects?: import('./daggerheart/engine').ActiveEffect[];
  usage?: import('./daggerheart/data').CharacterSheet['usage'];
  resources?: Record<string, number>;
  automationState?: import('./daggerheart/data').CharacterSheet['automationState'];
}

export interface Countdown {
  id: string;
  name: string;
  initialValue: number;
  value: number;
}

export interface GameState {
  effectTextures?: EffectTexture[];
  penWidthCells?: number;
  /** Fear tokens the GM holds (0-12); absent when the host predates the Fear counter. */
  fear?: number;
  /** Read-only campaign countdowns; omitted by older hosts. */
  countdowns?: Countdown[];
  mapId: string;
  levelId: string;
  mapName?: string;
  grid: { pixelsPerCell: number };
  view?: {
    gridOpacity: number;
    /** Mirrors the DM's player-grid toggle; the grid is hidden unless this is true. */
    showGrid?: boolean;
    fogSoftness?: number;
    fogFade?: boolean;
    fogEnabled?: boolean;
    /** Host-configured actor fog sight radius; absent on older hosts. */
    actorSightTiles?: number;
    fogRevealSeconds?: number;
    fogHideSeconds?: number;
    ping?: { color: string; startRadius: number; grow: number };
  };
  pings?: Ping[];
  indoor?: IndoorData | null;
  overlays?: Overlay[];
  texts?: TextBoxState[];
  images: ImageLayer[];
  walls: number[];
  doors: Door[];
  lights: Light[];
  lighting: Lighting;
  weather: Weather;
  tokens: Token[];
  dmFog: DmFog | null;
  fogGrid?: FogGridInfo | null;
  fogMemory: { cells: string } | null;
  actors: Actor[];
  paused: boolean;
  visionTiles: number;
  chatTail?: Array<(ChatMessage & { type?: 'chat' }) | (RollMessage & { type: 'roll' })>;
}

export type DeltaOp =
  | { op: 'set'; path: string; value: unknown }
  | { op: 'tokens'; upsert?: Token[]; remove?: string[] };

export interface Hello {
  helpAlly?: boolean;
  mapPings?: boolean;
  type: 'hello';
  sheetSync?: boolean;
  sheetActionResponses?: boolean;
  sheetPatches?: boolean;
  sheetActionRebase?: boolean;
  deathMoves?: boolean;
  deathMoveOptions?: boolean;
  protocol: number;
  playerId: string;
  playerName: string;
  accountColor?: string;
  measurementColors?: boolean;
  serverTime: number;
  sessionName?: string;
  sessionId?: string;
  campaignName?: string;
  paused: boolean;
  campaignId?: string;
  drawingTools?: boolean;
  measurementTools?: boolean;
  tokenRotation?: boolean;
  tokenConditions?: boolean;
  portalControls?: boolean;
  playerWhispers?: boolean;
  chatCards?: boolean;
  compendiumChat?: boolean;
  transferOffers?: boolean;
  goldTransfers?: boolean;
  grabQuantity?: boolean;
  keptDice?: boolean;
  zeroKeptDice?: boolean;
  glancingBlowDamage?: boolean;
  brawlerRolls?: boolean;
  druidAutomation?: boolean;
  rollMultipliers?: boolean;
  rollRewards?: boolean;
  /** Transient, DM-only summaries of the controls rendered in player chat. */
  chatActionReports?: boolean;
  partyFeatures?: boolean;
  warriorAutomation?: boolean;
  guardianRolls?: boolean;
  dualityDieBonus?: boolean;
  seraphAutomation?: boolean;
  sorcererAutomation?: boolean;
  warlockAutomation?: boolean;
  witchAutomation?: boolean;
  domainCardAutomation?: boolean;
  domainCardAutomationV2?: boolean;
  domainCardAutomationV3?: boolean;
  boneValorAutomation?: boolean;
  bloodAutomation?: boolean;
  specialCardActions?: boolean;
  splendorAutomation?: boolean;
  /** Weapon damage rules (Brutal, Serrated...), Reloading checks and weapon trigger checks. */
  weaponAutomation?: boolean;
  chatIdentity?: boolean;
  notes?: boolean;
  handouts?: boolean;
}

export interface HandoutFile { id: string; name: string; folder: string; ext: string; size: number }

/**
 * Task K7: the host-linked copy of an active party member's sheet (identity, level, core tracks, effects), which v2 workflows
 * stage another character's changes from. `lockedHp` is the HP the character's effects lock.
 */
export interface LinkedActor {
  id: string; name: string; level: number;
  hp: { on: number; slots: number }; stress: { on: number; slots: number }; hope: { on: number; slots: number };
  armorTrack: { on: number; slots: number }; permanentHp: number; lockedHp: number;
  effects: Array<{ id: string; key: string; source?: string; sourceActorId?: string; group?: string; protected?: boolean }>;
  /** Task Z5: the character's spent limited uses (v1 usage entries and v2 counters of a rest, scene or session period). */
  spentUses?: import('./automation-v2/schema').SpentUse[];
}

/** Task K7: copies of linked actors; `full` replaces every copy (on joining), `removed` names actors no longer linked. */
export interface LinkedActorsMessage { type: 'linkedActors'; full: boolean; actors: LinkedActor[]; removed: string[] }

import type { AudioMessage } from './audio';

export type ServerMessage =
  | { type: 'catalogChanged' }
  | { type: 'sheetChanged'; actorId: string; version?: string }
  | Hello
  | { type: 'cardStock'; actorId: string }
  | { type: 'sheetInventory'; actorId: string; inventory: Partial<import('./daggerheart/data').CharacterSheet> }
  | FeatureSheetMessage
  | LinkedActorsMessage
  | { type: 'roster'; dmColor?: string; players: Array<{ playerId: string; playerName: string; color?: string; chatIdentity?: string; pronouns?: string; connections: number; pingMs: number }> }
  | { type: 'measurements'; mapKey: string; items: Measurement[] }
  | { type: 'snapshot'; seq: number; state: GameState }
  | { type: 'delta'; seq: number; ops: DeltaOp[] }
  /** Accepted move of another connection's token, relayed before the next delta; `mapKey` is `mapId/levelId`. */
  | { type: 'tokenMoved'; mapKey: string; id: string; x: number; y: number }
  | { type: 'ack'; cmdId: string; seq?: number }
  | { type: 'reject'; cmdId: string; reason: string; token?: { id: string; x: number; y: number } }
  | { type: 'clockSync'; id: number; clientSent: number; serverTime: number }
  | { type: 'ping'; id: number }
  | { type: 'pause'; paused: boolean }
  | ({ type: 'chat' } & ChatMessage)
  | { type: 'chatDeleted'; id: number; ts: number }
  | { type: 'chatUpdate'; message: ChatMessage }
  | { type: 'handouts'; folders: string[]; files: HandoutFile[] }
  | { type: 'handoutShow'; id: string; name: string }
  | ({ type: 'roll' } & RollMessage)
  | ({ type: 'rollUpdate'; id: number; ts: number } & Partial<Pick<RollMessage, 'outcome' | 'featureUses' | 'rewardClaimed' | 'deathResult' | 'featureRoll' | 'total' | 'expression' | 'rolls' | 'breakdown' | 'helpAlly'>>)
  | AudioMessage
  | { type: 'kicked'; reason?: string }
  | { type: 'error'; message: string };

export interface SessionInfo {
  protocol: number;
  sessionName: string;
  campaignName: string;
  paused: boolean;
  maxPlayers: number;
  players: Array<{ id: string; name: string }>;
}

export function defaultState(): GameState {
  return {
    mapId: '',
    levelId: '',
    grid: { pixelsPerCell: 70 },
    images: [],
    walls: [],
    doors: [],
    lights: [],
    lighting: { ambient: 1 },
    weather: { type: 'none', intensity: 0.4, lightningIntervalSeconds: 7, seed: 0 },
    tokens: [],
    dmFog: null,
    fogMemory: null,
    actors: [],
    paused: false,
    visionTiles: 8,
  };
}

/** Fills defaults for fields an older or partial host may omit. */
export function normalizeState(raw: Partial<GameState>): GameState {
  const base = defaultState();
  const s = { ...base, ...raw } as GameState;
  s.images ??= [];
  s.walls ??= [];
  s.doors ??= [];
  s.lights ??= [];
  s.tokens ??= [];
  s.actors ??= [];
  s.overlays ??= [];
  s.texts ??= [];
  s.pings ??= [];
  s.lighting = { ...base.lighting, ...(raw.lighting ?? {}) };
  s.weather = { ...base.weather, ...(raw.weather ?? {}) };
  s.grid = { ...base.grid, ...(raw.grid ?? {}) };
  s.dmFog ??= null;
  s.fogMemory ??= null;
  s.visionTiles = typeof s.visionTiles === 'number' ? s.visionTiles : 8;
  return s;
}
