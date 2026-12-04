import { sharedPlural, sharedText } from './text-catalog';

// Configurable automation texts. Catalog entries may carry an optional `texts` object; every field replaces only the
// displayed wording at one site. Costs are never part of a template: the app keeps appending them itself.

export interface ActionTexts {
  /** Sheet button text. Cost is appended automatically as " (<cost>)". */
  button?: string;
  /** Tooltip prefix when the button is disabled; the specific blocker reason is still shown after it. */
  blocked?: string;
  /** Roll-card / chat button text. Cost and actor suffixes are appended automatically. */
  chatButton?: string;
  /** Title of the roll sent by this action (roll dialog heading and chat roll label). */
  roll?: string;
  /** "ACTION USED" card title. */
  reportTitle?: string;
  /** "ACTION USED" lines replacing the generated effect lines. "spent <cost>" stays first; "{effects}" inserts the generated lines. */
  report?: string[];
  /** Bold feature name of a roll-dialog option or mitigation row. Default: the owning feature/item name. */
  name?: string;
  /** Roll-dialog option row description shown after the feature name. Value/dice/cost are appended automatically. */
  option?: string;
  /** Extra non-cost note in the option row, replacing the generated effect wording. */
  optionNote?: string;
  /** Label of the applied contribution in the chat roll breakdown. */
  applied?: string;
  /**
   * Task TX3b: the breakdown label of the doubling entry of a damage roll this option doubles (a before-roll rule whose
   * `outgoingDamage` has `multiplier: 2`, which is the rule's explicit doubling flag), e.g. "Smite".
   */
  doubled?: string;
  /** Task TX3b: the breakdown label of the Combo Dice a combo option (`outgoingDamage combo`) rolls, e.g. "Combo Strike rolls". */
  combo?: string;
}

export type TextVars = Record<string, string | number | undefined>;

export const TEXT_FIELDS: ReadonlyArray<keyof ActionTexts> =
  ['button', 'blocked', 'chatButton', 'roll', 'reportTitle', 'report', 'name', 'option', 'optionNote', 'applied', 'doubled', 'combo'];

export const TEXT_PLACEHOLDERS: readonly string[] = ['actor', 'target', 'source', 'origin', 'label', 'amount', 'dice', 'result',
  'trait', 'traitValue', 'effect', 'item', 'qty', 'uses', 'usesMax', 'effects'];

const TOKEN = /\{\{|\}\}|\{([A-Za-z_][A-Za-z0-9_]*)\}/g;

/** Replaces `{name}` placeholders. `{{` and `}}` are literal braces; unknown or undefined placeholders stay literal. */
export function formatText(template: string, vars: TextVars = {}): string {
  return template.replace(TOKEN, (token, name?: string) => {
    if (token === '{{') return '{';
    if (token === '}}') return '}';
    const value = Object.prototype.hasOwnProperty.call(vars, name!) ? vars[name!] : undefined;
    return value === undefined ? token : String(value);
  });
}

export function damageRollLabel(label: string): string {
  return /\bdamage\b/i.test(label) ? label : `${label} damage`;
}

// Task TX0: count-dependent wording, shared by every generated text (mirrored by TextTemplates.java on the host).

/** `one` for exactly 1, `many` otherwise. */
export function plural(n: number, one: string, many: string): string {
  return n === 1 ? one : many;
}

/** "1 die" / "2 dice". */
export function countText(n: number, one: string, many: string): string {
  return `${n} ${plural(n, one, many)}`;
}

/** English plural of a name by the regular rules ("Fate Spirit" -> "Fate Spirits", "Entity" -> "Entities", "Lynx" -> "Lynxes"). */
export function pluralName(name: string): string {
  if (/[^aeiou]y$/i.test(name)) return `${name.slice(0, -1)}ies`;
  if (/(s|x|z|ch|sh)$/i.test(name)) return `${name}es`;
  return `${name}s`;
}

/** The core tracks with a noun in texts.json (`track.<id>`, plural). */
const TRACKS: readonly string[] = ['hope', 'stress', 'armor', 'hp', 'scars', 'permanentHp', 'gold', 'companionStress'];

/**
 * The noun of a core track for `n` (texts.json `track.<id>`: "Armor Slot" for 1, "Armor Slots" otherwise); an unknown track is
 * named by its key.
 */
export function trackNoun(track: string, n: number): string {
  return TRACKS.includes(track) ? sharedPlural(`track.${track}`, n) : track;
}

/** "2 Armor Slots", "1 Hope" (texts.json `cost.part`). */
export function trackCountText(track: string, n: number): string {
  return sharedText('cost.part', { amount: n, resource: trackNoun(track, n) });
}

/** Why a core track cannot pay a cost: "Not enough Hope", "Not enough free Stress", "Not enough gold (5 coins needed)". */
export function notEnoughTrackText(track: string, needed?: number): string {
  if (track === 'gold') return needed === undefined ? sharedText('blocked.notEnoughGold') : sharedPlural('blocked.notEnoughGoldNeeded', needed, { needed });
  if (track === 'hope') return sharedText('blocked.notEnoughHope');
  return sharedText('blocked.notEnoughFree', { resource: trackNoun(track, 2) });
}

/** Player-facing reason an exhausted limited-use ability is blocked, by its counter's refresh period (`blocked.noUses.*`). */
export function noUsesLeftText(per: string | undefined): string {
  return sharedText(`blocked.noUses.${per === 'session' || per === 'scene' || per === 'longRest' ? per : 'rest'}`);
}

/** The name of a refresh period in counter texts ("long rest"; texts.json `period.<id>`). */
export function periodText(per: string): string {
  return sharedText(`period.${per}`);
}

/** Names of all placeholders used by a template, in order of appearance. */
export function templatePlaceholders(template: string): string[] {
  const names: string[] = [];
  for (const m of template.matchAll(TOKEN)) if (m[1]) names.push(m[1]);
  return names;
}

/** Diagnostics for a texts object: unknown placeholders, wrong types and unknown fields. */
export function validateTexts(texts: unknown, where: string): string[] {
  if (texts === undefined) return [];
  if (!texts || typeof texts !== 'object' || Array.isArray(texts)) return [`${where}: texts must be an object`];
  const problems: string[] = [];
  for (const [field, value] of Object.entries(texts)) {
    if (!(TEXT_FIELDS as readonly string[]).includes(field)) { problems.push(`${where}: unknown texts field "${field}"`); continue; }
    const templates = field === 'report' ? Array.isArray(value) && value.every(v => typeof v === 'string') ? value as string[] : null
      : typeof value === 'string' ? [value] : null;
    if (!templates) { problems.push(`${where}: texts.${field} must be ${field === 'report' ? 'an array of strings' : 'a string'}`); continue; }
    for (const name of templates.flatMap(templatePlaceholders)) {
      if (!TEXT_PLACEHOLDERS.includes(name) || name === 'effects' && field !== 'report') {
        problems.push(`${where}: texts.${field} uses unknown placeholder {${name}}`);
      }
    }
  }
  return problems;
}

/** Diagnostics for every `texts` object found anywhere in a catalog document, naming the entry and field path. */
export function validateCatalogTexts(file: string, value: unknown, path = ''): string[] {
  if (Array.isArray(value)) return value.flatMap((v, i) => validateCatalogTexts(file, v, `${path}[${i}]`));
  if (!value || typeof value !== 'object') return [];
  // Task TX3c: a step's own texts (a death move's, the companion's) are not rule texts; the schema and the validators check them.
  const step = ['deathMove', 'companion'].includes((value as { type?: unknown }).type as string);
  return Object.entries(value).flatMap(([key, child]) => key === 'texts' && !step
    ? validateTexts(child, `${file} ${path}.texts`.trim())
    : validateCatalogTexts(file, child, path ? `${path}.${key}` : key));
}

/**
 * Applies `texts.report` to generated action lines. With `leadingCost` the first generated line is the run's "spent <cost>" line
 * (the caller knows it put it there; task TX2a: no comparison of the shown text) and it stays first; empty results are dropped.
 * Returns the generated lines unchanged without a configured report.
 */
export function applyReportLines(texts: ActionTexts | undefined, generated: string[], vars: TextVars, leadingCost = false): string[] {
  if (!texts?.report) return generated;
  const keepCost = leadingCost && generated.length > 0;
  const rest = keepCost ? generated.slice(1) : generated;
  const lines = texts.report.flatMap(line => line.trim() === '{effects}' ? rest : [formatText(line, vars)]).filter(line => line.trim());
  return keepCost ? [generated[0], ...lines] : lines;
}
