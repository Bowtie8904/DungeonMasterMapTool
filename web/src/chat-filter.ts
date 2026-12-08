import { rememberSetting } from './account-settings';
import type { LogEntry } from './chat';
import { isDeathMoveReport, parseActionReport } from './daggerheart/action-summary';
import { parseDamageReport } from './daggerheart/damage-summary';
import { parseRestReport } from './daggerheart/rest-summary';

/**
 * The player's own chat filter (Settings > Chat): which kinds of messages their chat shows. Each kind is seen by everyone
 * ("all"), only when it is the player's own ("mine": sent by them or about one of their characters), or never ("none").
 * Filtering only hides cards; a hidden card keeps its buttons and comes back unchanged when its kind is shown again.
 * Plain chat and whispers to or from the player are always shown.
 */
export type ChatFilterMode = 'all' | 'mine' | 'none';

export interface ChatFilterKind {
  readonly key: string;
  readonly label: string;
  readonly title: string;
  /** Whether "mine" applies (false for kinds only the GM sends). */
  readonly mine: boolean;
  /** The heading the Settings window lists the kind under. */
  readonly group: string;
}

export const CHAT_FILTER_KINDS = [
  { key: 'actionRolls', label: 'Action rolls', title: 'Duality action rolls with a trait.', mine: true , group: 'Rolls' },
  { key: 'reactionRolls', label: 'Reaction rolls', title: 'Reaction rolls.', mine: true , group: 'Rolls' },
  { key: 'spellcastRolls', label: 'Spellcast rolls', title: 'Spellcast rolls.', mine: true , group: 'Rolls' },
  { key: 'attackRolls', label: 'Weapon attack rolls', title: 'Attack rolls with a weapon.', mine: true , group: 'Rolls' },
  { key: 'damageRolls', label: 'Damage rolls', title: 'Damage rolls of weapons, spells and features.', mine: true , group: 'Rolls' },
  { key: 'plainRolls', label: 'Plain dice rolls', title: '/roll and other dice rolls that are no action, reaction or damage roll.', mine: true , group: 'Rolls' },
  { key: 'gmRolls', label: 'GM rolls', title: 'The GM\'s public dice rolls.', mine: false , group: 'GM' },
  { key: 'gmSecretRolls', label: 'GM secret rolls', title: 'The GM\'s secret rolls, shown with hidden results.', mine: false , group: 'GM' },
  { key: 'gmRestFearRolls', label: 'GM rest Fear rolls', title: 'The GM\'s Fear rolls for short rests and long rests.', mine: false , group: 'GM' },
  { key: 'actionReports', label: 'Action reports', title: '"Action used" cards: features and abilities used, benefits claimed, effects ended.', mine: true , group: 'Reports and cards' },
  { key: 'damageReports', label: 'Damage reports', title: '"Damage taken" cards.', mine: true , group: 'Reports and cards' },
  { key: 'restReports', label: 'Rest reports', title: 'Short rest and long rest cards.', mine: true , group: 'Reports and cards' },
  { key: 'helpAlly', label: 'Help an Ally', title: 'Help an Ally cards.', mine: true , group: 'Reports and cards' },
  { key: 'tagTeam', label: 'Tag Team', title: 'Tag Team start, cancel, pick and damage cards.', mine: true , group: 'Reports and cards' },
  { key: 'deathMoves', label: 'Death moves', title: 'Death move rolls and death move reports.', mine: true , group: 'Reports and cards' },
  { key: 'partyInventory', label: 'Party inventory', title: 'Items and gold put into or taken from the party inventory.', mine: true , group: 'Reports and cards' },
  { key: 'offers', label: 'Item & gold offers', title: 'Items, cards and gold posted to everyone in chat.', mine: true , group: 'Reports and cards' },
  { key: 'emotes', label: 'Emotes', title: '/em messages.', mine: true , group: 'Reports and cards' },
  { key: 'sceneBanners', label: 'Scene & session banners', title: '"Scene ended" and "New session" cards.', mine: false , group: 'Reports and cards' },
  { key: 'reactionPrompts', label: 'Reaction prompts', title: 'The GM\'s reaction roll prompts. You can still roll from the map panel.', mine: false , group: 'Prompts' },
  { key: 'groupActionPrompts', label: 'Group Action prompts', title: 'The GM\'s Group Action prompts. You can still join from the map panel.', mine: false , group: 'Prompts' },
] as const satisfies readonly ChatFilterKind[];

export type ChatFilterKey = typeof CHAT_FILTER_KINDS[number]['key'];

const STORAGE_PREFIX = 'dmmt.chatFilter.';

/** The stored mode of one kind (default "all"); "mine" of a kind without own messages reads as "none". */
export function chatFilterMode(key: ChatFilterKey): ChatFilterMode {
  let stored: string | null = null;
  try { stored = localStorage.getItem(STORAGE_PREFIX + key); } catch { /* storage blocked: show everything */ }
  const kind = CHAT_FILTER_KINDS.find(k => k.key === key);
  if (stored === 'none') return 'none';
  if (stored === 'mine') return kind?.mine ? 'mine' : 'none';
  return 'all';
}

export function setChatFilterMode(key: ChatFilterKey, mode: ChatFilterMode): void {
  try { rememberSetting(STORAGE_PREFIX + key, mode); } catch { /* storage blocked: the choice lasts this page only */ }
}

/** The filter kind of an entry, or null when it is always shown (plain chat, whispers). */
export function chatFilterKind(e: LogEntry): ChatFilterKey | null {
  const m = e.m;
  if (e.kind === 'roll') {
    const roll = e.m;
    if (roll.fromId === 'dm') return roll.secret ? 'gmSecretRolls' : roll.toId ? null : 'gmRolls';
    if (roll.toId) return null;
    if (roll.deathMove || roll.deathResult) return 'deathMoves';
    const tags = (roll.source ?? '').split(',');
    if (tags.includes('damage')) return 'damageRolls';
    if (tags.includes('reaction')) return 'reactionRolls';
    if (tags.includes('attack')) return 'attackRolls';
    if (tags.includes('spellcast')) return 'spellcastRolls';
    if (roll.kind === 'duality' || tags.includes('action')) return 'actionRolls';
    return 'plainRolls';
  }
  const chat = e.m;
  if (m.toId) return null;
  if (chat.tagTeamEvent) return 'tagTeam';
  if (chat.partyEvent) return 'partyInventory';
  if (chat.sharedCard) return 'offers';
  if (chat.fromId === 'dm' && (chat.system === 'sceneEnd' || chat.system === 'newSession')) return 'sceneBanners';
  if (chat.fromId === 'dm' && (chat.system === 'shortRestFear' || chat.system === 'longRestFear')) return 'gmRestFearRolls';
  if (chat.emote) return 'emotes';
  if (chat.helpAlly) return 'helpAlly';
  if (parseRestReport(chat.text)) return 'restReports';
  if (parseDamageReport(chat.text)) return 'damageReports';
  const action = parseActionReport(chat.text);
  if (action) return isDeathMoveReport(chat, action.title) ? 'deathMoves' : 'actionReports';
  if (chat.reactionPrompt) return 'reactionPrompts';
  if (chat.fromId === 'dm' && chat.groupActionPrompt) return 'groupActionPrompts';
  return null;
}

/** Who the viewer is: their player ID and the IDs and names of the characters they own. */
export interface ChatViewer {
  playerId: string;
  actorIds: ReadonlySet<string>;
  actorNames: ReadonlySet<string>;
}

/** Whether an entry is the viewer's own: sent by them, or about one of their characters. */
export function isOwnEntry(e: LogEntry, viewer: ChatViewer): boolean {
  const m = e.m;
  if (m.fromId === viewer.playerId) return true;
  if (m.actorId && viewer.actorIds.has(m.actorId)) return true;
  if (e.kind === 'chat') {
    if (e.m.helpAlly && viewer.actorNames.has(e.m.helpAlly.ally)) return true;
    if (e.m.tagTeamEvent?.team.participants.some(p => viewer.actorIds.has(p.actorId))) return true;
  }
  return false;
}

/** Whether the viewer's chat filter shows the entry. */
export function chatEntryShown(e: LogEntry, viewer: ChatViewer, mode: (key: ChatFilterKey) => ChatFilterMode = chatFilterMode): boolean {
  const kind = chatFilterKind(e);
  if (!kind) return true;
  switch (mode(kind)) {
    case 'all': return true;
    case 'none': return false;
    case 'mine': return isOwnEntry(e, viewer);
  }
}
