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
  /** How far tokens see through this portal while it is open, in grid tiles from the token; absent is unlimited. */
  sightTiles?: number;
  /**
   * Sides of the portal inside an enclosed room, where {@link sightTiles} applies: bit 1 is the side the normal
   * (y1 - y2, x2 - x1) points to, bit 2 the other side.
   */
  sightSides?: number;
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
  /** Only the players controlling the light's token see it (its glow and its fog reveal). */
  ownerOnly?: boolean;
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
  /** The owning player's colour (`#rrggbb`), whether or not that player is connected; missing for an actor without one. */
  ownerColor?: string;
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
  sourceOnly?: boolean;
  /** A host-built option (Forager's consumable): the plain steps the host applies when it is claimed. */
  steps?: unknown[] }

/** The damage a spell damage button of a chat report rolls (`actionDamage`). */
export interface SpellDamageSpec { dice: string; fixed?: boolean; extraDice?: number; type?: 'physical' | 'magic'; count?: 'spellcast' }

/** The source of claim rules a chat report offers: its name, kind, category and the offered claim rules. */
export interface ActionBenefitSource { name: string; kind: string; category: string; automation: { rules: unknown[] } }

/**
 * The inviting character of a report: its Online Play character ID, name and core tracks when the report was posted.
 * A claim rule reads them as `event.claim.source`; the host applies a claim's change of the character to its live sheet.
 */
export interface ActionBenefitSourceActor { id: string; name: string;
  tracks: { hp: { marked: number; max: number }; stress: { marked: number; max: number }; armor: { marked: number; max: number };
    hope: { current: number; max: number } } }

/** A party inventory move of a chat message (`ChatMessage.partyEvent`). */
export type PartyEvent = { direction: 'put' | 'take'; quantity: number } & (
  | { category: 'gold' }
  | { category: 'item'; item: import('./daggerheart/data').InventoryItem }
  | { category: 'weapon'; item: import('./daggerheart/data').Weapon }
  | { category: 'armor'; item: import('./daggerheart/data').Armor });

export type SystemAnnouncement = 'sceneEnd' | 'newSession' | 'shortRestFear' | 'longRestFear';

export interface ChatMessage {
  helpAlly?: { helper: string; ally: string; die: number; feature?: string; spellcastOnly?: boolean; hopeSpent: number; evasion?: number };
  incomingDamage?: boolean;
  /** The DM's reaction prompt: the trait and, from hosts that record the rolls, its reaction roll (map state `reactionRolls`). */
  reactionPrompt?: { id?: string; trait: 'Strength' | 'Agility' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge' };
  /** The DM's Group Action Roll prompt: the group action (map state `groupActions`) and the trait its rolls use. */
  groupActionPrompt?: { id: string; trait: 'Strength' | 'Agility' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge' };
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
  /**
   * A move into or out of the party inventory (take, put, To party, the DM's compendium add): the chat shows it as a party
   * inventory card; `text` is the one-line fallback. `item` is the moved row (no gold), without its stack count.
   */
  partyEvent?: PartyEvent;
  actorId?: string;
  restDice?: import('./daggerheart/rest').RestDie[];
  /** Items the report's lines name, as links the reporting player claims (item-links.ts). */
  itemLinks?: import('./item-links').ReportItemLink[];
  actionBenefits?: { options: ActionBenefitOption[]; actorIds: string[]; claimedBy: string[]; sessionId: string; allowSourceOwner?: boolean; stressCapacity?: number; maxClaims?: number; excludeSourceActor?: boolean;
    /** The claim rules the options name, by source instance key (the inviting character's source). */
    sources?: Record<string, ActionBenefitSource>;
    /** The inviting character of a report, which a claim rule reads as `event.claim.source`. */
    sourceActor?: ActionBenefitSourceActor };
  actionDamage?: { label: string; damage: SpellDamageSpec };
  /** `source` and `rule`: an automation follow-up, the source instance key and chat action rule its button runs. */
  actionFollowUp?: { name: string; id: string; label: string; source?: string; rule?: string };
  /** Client-trusted roll operations committed in the same automation batch as this action. */
  automationRolls?: Array<Record<string, unknown>>;
  rollSource?: RollSource;
  /** Host announcement from the DM's End scene / New session buttons, or the Fear roll of the Short rest / Long rest buttons. */
  system?: SystemAnnouncement;
  /**
   * The action report records a death move (the chat shows the "Death move" banner). Older hosts did not set it;
   * their death-move titles start with "Death move - ".
   */
  deathMoveReport?: true;
  /** DM chat page only: the read-only "Player actions (n)" summary of the players' chat buttons. */
  dmActions?: DmPlayerActions[];
  /** A step of a Tag Team Roll the host documents in chat (start, cancel, pick, damage, end). */
  tagTeamEvent?: TagTeamEvent;
  /** The action report of a brewed potion handed out (the chat shows the "Potion brewed" banner). */
  potionBrewed?: true;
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

/** What a used roll option cost: a track (Hope, Stress, Armor Slots), uses of a consumable (`left` after it), or a named resource. */
export type UsedRollOptionCost =
  | { kind: 'hope' | 'stress' | 'armor'; amount: number }
  | { kind: 'item'; amount: number; left: number }
  | { kind: 'resource'; amount: number; label: string };

/**
 * A roll option used on a roll (a roll dialog option, consumable, Experience, or an after-roll option used on the card):
 * the name the card lists, what it cost, and its source for the hover preview.
 */
export interface UsedRollOption {
  name: string;
  costs?: UsedRollOptionCost[];
  rollSource?: RollSource;
}

export interface RollContribution {
  label: string;
  expression: string;
  rollSource?: RollSource;
  notes?: Array<{ label: string; impact: string }>;
  /**
   * The `option:` roll tag of the roll option this contribution comes from; the host keeps it on the
   * breakdown entry, so after-roll rules can tell which option rolled which die (`event.roll.dice[].option`).
   */
  option?: string;
  /**
   * The sides of dice of an option-tagged contribution that a feature maximized instead of rolling (each a constant
   * `+<sides>` of the expression). The host keeps it on the breakdown entry, and `event.roll.dice` lists each as a kept die at
   * its maximum (pool `maximized`), which a `repostRoll` can remove.
   */
  maximized?: number[];
  /**
   * On every contribution of a damage roll a doubling option doubled (`outgoingDamage multiplier: 2`, the option rule's
   * explicit doubling flag): the doubling entry's breakdown label (the rule's `texts.doubled`) and the applied labels of the
   * doubling options (their own contributions and notes). The host resolves such a roll as one doubled roll; it does not
   * recognize doubling features by their labels. (A posted breakdown entry's `doubling: true` is the host's own flag.)
   */
  doublingOption?: { label: string; options: string[] };
  /** The contribution of a combo option: the Combo Dice's breakdown label (`texts.combo`), rolled in its place. */
  combo?: string;
  /** The contribution of a matching-dice option, which the host's matching dice bonus replaces. */
  matchingDice?: true;
}

export interface RollDetail extends RollContribution {
  /** The host's Combo Dice entry of a posted damage roll (its dice cannot be removed or edited by other rules). */
  comboDice?: true;
  rolls: number[];
  total: number;
}

export interface RollMessage {
  /** The host marked this roll's breakdown entries (`comboDice`); unmarked entries are never read by label. */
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
  /** A dice preset roll's card (host `DicePresets.Resolved#card`): report or row results, and items to claim. */
  preset?: import('./dice-presets/model').PresetCard;
  /** The physical throw this roll came from (`diceThrow`); its dice are on the tray, so no animation is needed here. */
  throwId?: string;
  /** DM chat page only: the real values of a DM secret roll (players get `?`, zeroed dice and a masked expression). */
  secretReal?: { expression: string; rolls: number[]; total: number; preset?: import('./dice-presets/model').PresetCard };
  dmActions?: DmPlayerActions[];
  /** DM chat page only: the adversaries the DM applied this damage roll to (Apply damage), each with its Undo `entry`. */
  dmDamage?: DmAppliedDamage[];
  /** Hints echoed from the roller's sheet; only the roller's client acts on them. */
  ref?: string;
  actorId?: string;
  /** Comma separated roll targets, for example "attack,trait:Agility,action" or "damage". */
  source?: string;
  /** The damage type of a GM's adversary damage roll (host `AdversaryDamageRoll`), when the statblock text names one. */
  damageType?: 'physical' | 'magic';
  /**
   * A secret adversary damage roll's real total and damage type (host `DiceService.addSecretTakeDamage`), only for the
   * players' "Take damage" button; the masked card never shows them.
   */
  takeDamage?: { damage: number; damageType?: 'physical' | 'magic' };
  weapon?: string;
  /** Host-authoritative Hope/Fear override; dice and total remain unchanged. */
  outcome?: 'hope' | 'fear';
  /** Additional result rendered on a feature-check roll card. */
  featureRoll?: { name: string; result: number; consequence: string };
  deathMove?: 'avoid' | 'risk';
  /** How far a roll working on a potion advanced its countdown (host `PotionService.afterRoll`); `after` 0 brewed it. */
  projectProgress?: { name: string; before: number; after: number };
  deathResult?: { outcome: 'hope' | 'fear' | 'crit'; hope: number; fear: number; adjustedHope: number; bonus: number; budget: number; claimed: boolean; undying: boolean; converted?: boolean;
    /**
     * The texts of the character's alternative recovery (Won't Stay Dead), from its death-move declaration: the chat
     * button and badge `title`, the recovery dialog's `confirm` button and `description` (a template of `{before}` and `{after}`,
     * the permanent HP). Rolls in stored chat history may lack it (they keep the old wording).
     */
    undyingTexts?: { title: string; confirm: string; description: string } };
  /**
   * Feature actions already applied to this roll, keyed by actor and action id. Automation after-roll rules add their
   * per-roll claims here as `<actor>:v2:<source>:<rule>` and `<actor>:v2:[<source>:]group:<group>`.
   */
  featureUses?: string[];
  /** The roll options used on this roll, in the order they were used; the card lists them above its buttons. */
  usedOptions?: UsedRollOption[];
  /**
   * The roller's sheet-derived identity of the roll, derived by the host when the roll is posted: the
   * weapon (`slot` and `source` only for an own weapon on a roll without spell damage) and the active domain card. Other
   * characters' sheets read it to evaluate ally and any after-roll triggers.
   */
  rollIdentity?: {
    weapon?: { name: string; range: string; damageType: string; own: boolean; slot?: 'primary' | 'secondary'; source?: string;
      /** The weapon's (or its profile's) classifiers, with `slot`. */
      classifiers?: string[] };
    spellCard?: { id: string; domain: string };
  };
  /** Present only on host-supported rolls; persisted and updated after the roller claims the reward. */
  rewardClaimed?: boolean;
}

export interface Countdown {
  id: string;
  name: string;
  initialValue: number;
  value: number;
}

/** The action roll a Tag Team participant made, as the host linked it. */
export interface TagTeamRoll {
  id: number; ts: number; label: string; total: number; hope: number; fear: number;
  outcome: 'hope' | 'fear' | 'crit'; difficulty?: number; success?: boolean;
  /** A weapon attack, or a roll of a source whose after-roll automation rolls damage: the participant rolls damage. */
  damaging: boolean;
}

/** One character of a Tag Team Roll: its roll and, for a damaging roll, its damage roll once linked or that it deals none. */
export interface TagTeamParticipant {
  actorId: string; name: string; effectId: string; hopeClaimed: boolean;
  roll?: TagTeamRoll;
  damage?: { id: number; ts: number; total: number; type: 'physical' | 'magic' };
  /** The participant chose No damage. */
  damageSkipped?: boolean;
}

/** A running Tag Team Roll (map state `tagTeams`); the host owns it, the map panel shows it. */
export interface TagTeam {
  id: string; initiatorId: string; createdTs: number;
  /** `standard`, or the way a source grants (`<source instance key>:<step path>`) with its name. */
  way: { id: string; name?: string };
  hopeSpent: number; countsLimit: boolean;
  participants: TagTeamParticipant[];
  /** The actor whose roll was picked, and the participant who picked it. */
  chosen?: string; chosenBy?: string;
  outcome?: 'hope' | 'fear' | 'crit'; success?: boolean;
  fearAdded?: number; damageType?: 'physical' | 'magic';
}

/** A Tag Team Roll chat message: what happened and the team as it was at that moment. */
export interface TagTeamEvent {
  kind: 'start' | 'cancel' | 'pick' | 'damage';
  team: TagTeam;
  /** The Hope the initiator spent (start) or got back (cancel). */
  hopeSpent?: number;
  /** The Fear the GM gained from the pick. */
  fearAdded?: number;
  /** The participants (actor IDs) the host granted their Hope. */
  hopeGained?: string[];
  damageTotal?: number;
  damageType?: 'physical' | 'magic';
}

/**
 * A running Group Action Roll (map state `groupActions`, at most one); the host owns it and keeps its Difficulty to itself.
 * `judged`: the host judges the support rolls against the hidden Difficulty, else the GM sets each result.
 */
export interface GroupAction {
  id: string; createdTs: number;
  /** The trait the DM requested for every roll of the group action. */
  trait: 'Strength' | 'Agility' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge';
  judged: boolean;
  /** The character that took the lead, until its lead roll. */
  leader?: { actorId: string; name: string };
  supporters: GroupActionSupporter[];
}

/** A supporter: their linked reaction roll and, once judged or set by the GM (`marked`), its result. */
export interface GroupActionSupporter {
  actorId: string; name: string;
  roll: { id: number; ts: number; label: string; total: number; crit: boolean };
  success?: boolean;
  marked?: boolean;
}

/**
 * The open Reaction Roll the GM asked for (map state `reactionRolls`, at most one); the host owns it and keeps its Difficulty to
 * itself. `judged`: the host judges the rolls against the hidden Difficulty, else the GM sets each result.
 */
export interface ReactionRoll {
  id: string; createdTs: number;
  trait: 'Strength' | 'Agility' | 'Finesse' | 'Instinct' | 'Presence' | 'Knowledge';
  judged: boolean;
  rolls: ReactionRollEntry[];
}

/** A recorded reaction roll and, once judged or set by the GM (`marked`), its result. */
export interface ReactionRollEntry {
  actorId: string; name: string;
  roll: { id: number; ts: number; label: string; total: number; crit: boolean };
  success?: boolean;
  marked?: boolean;
}

export interface GameState {
  /** The running Tag Team Rolls; omitted by older hosts. */
  tagTeams?: TagTeam[];
  /** The running Group Action Rolls; omitted by older hosts. */
  groupActions?: GroupAction[];
  /** The open Reaction Roll; omitted by older hosts. */
  reactionRolls?: ReactionRoll[];
  effectTextures?: EffectTexture[];
  penWidthCells?: number;
  /** Fear tokens the GM holds (0-12); absent when the host predates the Fear counter. */
  fear?: number;
  /** Read-only campaign countdowns; omitted by older hosts. */
  countdowns?: Countdown[];
  /** The potions being brewed, each tracked by a countdown (`PotionService`); omitted by older hosts. */
  potionProjects?: import('./daggerheart/potion-recipe').PotionProject[];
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
  type: 'hello';
  protocol: number;
  playerId: string;
  playerName: string;
  accountColor?: string;
  serverTime: number;
  sessionName?: string;
  sessionId?: string;
  campaignName?: string;
  paused: boolean;
  campaignId?: string;
  /** Transient, DM-only summaries of the controls rendered in player chat; false for a DM sheet client. */
  chatActionReports?: boolean;
  /** The DM turned on physical (3D tray) dice for the table; changes arrive as `diceTable`. */
  physicalDice?: boolean;
}

export interface HandoutFile { id: string; name: string; folder: string; ext: string; size: number }

/**
 * The host-linked copy of an active party member's sheet (identity, level, core tracks, effects), which workflows
 * stage another character's changes from. `lockedHp` is the HP the character's effects lock.
 */
export interface LinkedActor {
  id: string; name: string; level: number;
  hp: { on: number; slots: number }; stress: { on: number; slots: number }; hope: { on: number; slots: number };
  armorTrack: { on: number; slots: number }; permanentHp: number; lockedHp: number;
  effects: Array<{ id: string; key: string; source?: string; sourceActorId?: string; group?: string; protected?: boolean }>;
  /** The character's spent limited uses. */
  spentUses?: import('./automation/schema').SpentUse[];
}

/** Copies of linked actors; `full` replaces every copy (on joining), `removed` names actors no longer linked. */
export interface LinkedActorsMessage { type: 'linkedActors'; full: boolean; actors: LinkedActor[]; removed: string[] }

import type { AudioMessage } from './audio';
import type { DiceThrow } from './dice3d/types';

export type ServerMessage =
  | { type: 'catalogChanged' }
  | { type: 'sheetChanged'; actorId: string; version?: string }
  | Hello
  | { type: 'cardStock'; actorId: string }
  /** The campaign's party inventory changed; `revision` is its new revision (`GET /api/party-inventory`). */
  | { type: 'partyInventory'; revision: number }
  /** The campaign's dice presets: on joining and after every change (docs/ONLINE_PLAY.md, "Dice presets"). */
  | ({ type: 'dicePresets' } & import('./dice-presets/model').DicePresetList)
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
  /** The DM cleared the whole chat history. */
  | { type: 'chatCleared' }
  | { type: 'chatUpdate'; message: ChatMessage }
  | { type: 'handouts'; folders: string[]; files: HandoutFile[] }
  | { type: 'handoutShow'; id: string; name: string }
  | ({ type: 'roll' } & RollMessage)
  /** A physical throw: every browser simulates it from `startTick`; the roll card follows once the roller's dice stopped. */
  | ({ type: 'diceThrow' } & DiceThrow)
  /** The DM turned physical dice for the table on or off. */
  | { type: 'diceTable'; enabled: boolean }
  /** The host picked this page to stream its tray to the DM app (`diceFrames`, see `dice3d/frame-stream.ts`), or stopped it. */
  | { type: 'diceStream'; on: boolean }
  /** The faces of the dice this page asked for (`throwRequest`, see `dice3d/physical-roll.ts`). */
  | { type: 'throwResult'; requestId: string; values: number[] }
  | ({ type: 'rollUpdate'; id: number; ts: number } & Partial<Pick<RollMessage, 'outcome' | 'featureUses' | 'rewardClaimed' | 'deathResult' | 'featureRoll' | 'total' | 'expression' | 'rolls' | 'breakdown' | 'helpAlly' | 'preset' | 'usedOptions'>>)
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

/** A DM-only marker color of an adversary token (host `AdversaryMarkerColors`). */
export interface MarkerColor { key: string; name: string; hex: string }

/** One adversary the DM applied a player's damage roll to (DM chat page only, host `AdversaryDamage.Applied`). */
export interface DmAppliedDamage {
  entry: string; tokenId: string; name: string; color?: MarkerColor;
  /** HP marked, the HP from Stress included; `adjust`: the DM's HP less the thresholds' HP. */
  hp: number; adjust?: number;
  /** Stress marked; `stressHp`: Stress past the free Stress marked 1 HP instead. */
  stress?: number; stressHp?: boolean;
  defeated: boolean; label: string;
}
