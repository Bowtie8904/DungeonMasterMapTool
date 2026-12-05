import { trackNoun } from '../automation/text-source';
import { validateTexts } from '../automation/validate/texts';
import { sharedPlural, sharedText } from './text-catalog';
import { formatText, type TextVars } from '../core/util/text-template';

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
   * The breakdown label of the doubling entry of a damage roll this option doubles (a before-roll rule whose
   * `outgoingDamage` has `multiplier: 2`, which is the rule's explicit doubling flag), e.g. "Smite".
   */
  doubled?: string;
  /** The breakdown label of the Combo Dice a combo option (`outgoingDamage combo`) rolls, e.g. "Combo Strike rolls". */
  combo?: string;
}

export function damageRollLabel(label: string): string {
  return /\bdamage\b/i.test(label) ? label : sharedText('damage.rollLabel', { label });
}

// Count-dependent wording, shared by every generated text (mirrored by TextTemplates.java on the host).

/** `one` for exactly 1, `many` otherwise. */
export function plural(n: number, one: string, many: string): string {
  return n === 1 ? one : many;
}

/** "1 die" / "2 dice". */
export function countText(n: number, one: string, many: string): string {
  return `${n} ${plural(n, one, many)}`;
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

/** Diagnostics for every `texts` object found anywhere in a catalog document, naming the entry and field path. */
export function validateCatalogTexts(file: string, value: unknown, path = ''): string[] {
  if (Array.isArray(value)) return value.flatMap((v, i) => validateCatalogTexts(file, v, `${path}[${i}]`));
  if (!value || typeof value !== 'object') return [];
  // A step's own texts (a death move's, the companion's) are not rule texts; the schema and the validators check them.
  const step = ['deathMove', 'companion'].includes((value as { type?: unknown }).type as string);
  return Object.entries(value).flatMap(([key, child]) => key === 'texts' && !step
    ? validateTexts(child, `${file} ${path}.texts`.trim())
    : validateCatalogTexts(file, child, path ? `${path}.${key}` : key));
}

/**
 * Applies `texts.report` to generated action lines. With `leadingCost` the first generated line is the run's "spent <cost>" line
 * (the caller knows it put it there; no comparison of the shown text) and it stays first; empty results are dropped.
 * Returns the generated lines unchanged without a configured report.
 */
export function applyReportLines(texts: ActionTexts | undefined, generated: string[], vars: TextVars, leadingCost = false): string[] {
  if (!texts?.report) return generated;
  const keepCost = leadingCost && generated.length > 0;
  const rest = keepCost ? generated.slice(1) : generated;
  const lines = texts.report.flatMap(line => line.trim() === '{effects}' ? rest : [formatText(line, vars)]).filter(line => line.trim());
  return keepCost ? [generated[0], ...lines] : lines;
}
