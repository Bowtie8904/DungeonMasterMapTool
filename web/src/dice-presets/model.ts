// Dice roll presets in the browser: their shape, typing one in chat (`/forage "dark swamp" 2`) and the editor's checks,
// which mirror the host's (src/main/java/dmmt/online/DicePresets.java) with the same `dicePresets.*` texts. The host keeps
// the presets (docs/ONLINE_PLAY.md, "Dice presets") and resolves a typed preset when it is rolled.
import { sharedText } from '../daggerheart/text-catalog';

export const MAX_ARGUMENTS = 9;
export const MAX_DICE = 20;
export const MAX_COMMAND = 24;
export const MAX_NAME = 40;
export const MAX_ARGUMENT_NAME = 24;
export const MAX_VALUE = 48;
export const MAX_FACE = 48;
export const MAX_ROW_NAME = 24;
export const MAX_REPORT = 300;
/** The die sizes a preset rolls (the tray's dice). */
export const PRESET_SIDES = [2, 4, 6, 8, 10, 12, 20] as const;
/** The chat's own commands, which a preset may not take (the host checks the same). */
export const BUILT_IN_COMMANDS = ['r', 'roll', 'sr', 'secret', 'em', 'gold', 'group', 'reaction'] as const;

export interface PresetArgument { name: string; default: string }
/** A side: its text (may use `{n}`), or an item named by a weapon, armor, item or consumable of the compendium. */
export type PresetFace = string | { item: string };
export interface PresetRow {
  name: string;
  /** A number of dice, or `{n}`: as many as argument n says. */
  count: number | string;
  sides: number;
  /** One per side; none for plain numbers. */
  faces?: PresetFace[];
}
export interface DicePreset {
  command: string;
  name: string;
  /** The owner's player id, or `dm`. */
  owner: string;
  /** The owner's name (the host adds it to the list). */
  ownerName?: string;
  arguments: PresetArgument[];
  dice: PresetRow[];
  report?: string;
}
/** The host's `dicePresets` message (and `GET /api/dice-presets`): every preset and a problem of the file, if any. */
export interface DicePresetList { type?: 'dicePresets'; revision: number; presets: DicePreset[]; problem?: string }

/** An item a preset roll came up with, and who claimed it. */
export interface PresetCardItem { name: string; claimedBy?: { actorId: string; name: string } }
/** A preset roll's card (`RollMessage.preset`, built by the host once the dice stopped). */
export interface PresetCard {
  command: string;
  name: string;
  args: string[];
  rows: Array<{ name: string; sides: number; values: number[]; labels?: string[]; items?: number[]; total?: number }>;
  items?: PresetCardItem[];
  report?: string;
  reportParts?: Array<string | { item: number }>;
}

const PLACEHOLDER = /\{([^{}]*)\}/g;

/** A command as typed or stored, lower case, or null when it is not one. */
export function normalizeCommand(text: string): string | null {
  const command = text.trim().toLowerCase();
  return /^[a-z0-9_-]{1,24}$/.test(command) ? command : null;
}

/** Splits typed arguments at spaces; a quoted phrase is one argument (`"dark swamp"`). */
export function splitArguments(text: string): { args: string[] } | { error: string } {
  const args: string[] = [];
  const pattern = /"([^"]*)"|(\S+)/g;
  let match: RegExpExecArray | null;
  while ((match = pattern.exec(text)) !== null) {
    if (match[2]?.includes('"')) return { error: sharedText('dicePresets.roll.unclosedQuote') };
    args.push(match[1] ?? match[2]);
  }
  if (text.replace(/"[^"]*"/g, '').includes('"')) return { error: sharedText('dicePresets.roll.unclosedQuote') };
  return { args };
}

/**
 * A typed preset command (`/forage "dark swamp" 2`): the preset's command with the typed arguments, an error for bad
 * arguments, or null when the text names no preset (it is sent as it is).
 */
export function presetCommand(text: string, presets: readonly DicePreset[]): { preset: string; args: string[] } | { error: string } | null {
  const command = /^\/([^\s]+)(?:\s+([\s\S]*))?$/.exec(text.trim());
  if (!command) return null;
  const name = normalizeCommand(command[1]);
  const preset = name ? presets.find(p => p.command === name) : undefined;
  if (!preset) return null;
  const split = splitArguments(command[2] ?? '');
  if ('error' in split) return split;
  if (split.args.length > preset.arguments.length)
    return { error: sharedText('dicePresets.roll.tooManyArguments', { command: preset.command, count: preset.arguments.length }) };
  if (split.args.some(arg => arg.length > MAX_VALUE)) return { error: sharedText('dicePresets.roll.argumentLength') };
  return { preset: preset.command, args: split.args };
}

/** How a preset is typed: `/forage [terrain=forest] [portion dice=1]`. */
export function presetUsage(preset: DicePreset): string {
  return [`/${preset.command}`, ...preset.arguments.map(a => `[${a.name}${a.default ? `=${a.default}` : ''}]`)].join(' ');
}

/** The argument number a count or placeholder names (`{2}` → 2), or null. */
export function argumentNumber(text: string): number | null {
  const match = /^\{\s*([1-9])\s*\}$/.exec(text.trim());
  return match ? Number(match[1]) : null;
}

/** A die count of 1 to 20 written as digits, or null. */
function countOf(value: string): number | null {
  if (!/^\d{1,2}$/.test(value.trim())) return null;
  const count = Number(value.trim());
  return count >= 1 && count <= MAX_DICE ? count : null;
}

export function faceText(face: PresetFace | undefined): string {
  return face === undefined ? '' : typeof face === 'string' ? face : face.item;
}

export function isItemFace(face: PresetFace | undefined): face is { item: string } {
  return typeof face === 'object' && face !== null;
}

/**
 * The first problem of a preset the editor shows (null when it can be saved), with the host's texts: the command (its
 * form, a built-in, another preset's unless it is `previous`), name, arguments, rows, sides, report and the dice total.
 * Item names are checked against `items` (lower case names) when given.
 */
export function presetProblem(preset: DicePreset, others: readonly DicePreset[], previous?: string, items?: ReadonlySet<string>): string | null {
  const command = normalizeCommand(preset.command);
  if (!command) return sharedText('dicePresets.error.command');
  if ((BUILT_IN_COMMANDS as readonly string[]).includes(command)) return sharedText('dicePresets.error.commandBuiltIn', { command });
  const taken = others.find(other => other.command === command && other.command !== previous);
  if (taken) return sharedText('dicePresets.error.commandTaken', { command, owner: taken.ownerName ?? taken.owner, name: taken.name });
  const name = preset.name.trim();
  if (!name || name.length > MAX_NAME) return sharedText('dicePresets.error.name');
  if (preset.arguments.length > MAX_ARGUMENTS) return sharedText('dicePresets.error.tooManyArguments');
  for (const argument of preset.arguments) {
    if (!argument.name.trim() || argument.name.trim().length > MAX_ARGUMENT_NAME) return sharedText('dicePresets.error.argumentName');
    if (argument.default.trim().length > MAX_VALUE) return sharedText('dicePresets.error.argumentDefault');
  }
  const argumentProblem = (placeholder: string, inside: string) => {
    const n = /^[1-9]$/.test(inside.trim()) ? Number(inside.trim()) : 0;
    return n >= 1 && n <= preset.arguments.length ? null : sharedText('dicePresets.error.unknownArgument', { placeholder });
  };
  if (!preset.dice.length) return sharedText('dicePresets.error.noDice');
  if (preset.dice.length > MAX_DICE) return sharedText('dicePresets.error.tooManyDice');
  const names = new Set<string>();
  let dice = 0;
  for (const row of preset.dice) {
    const rowName = row.name.trim();
    if (!rowName || rowName.length > MAX_ROW_NAME || /[{}]/.test(rowName) || names.has(rowName.toLowerCase())) return sharedText('dicePresets.error.rowName');
    names.add(rowName.toLowerCase());
    if (!(PRESET_SIDES as readonly number[]).includes(row.sides)) return sharedText('dicePresets.error.sides');
    if (typeof row.count === 'string') {
      const n = argumentNumber(row.count);
      if (n === null || n > preset.arguments.length) return sharedText('dicePresets.error.unknownArgument', { placeholder: row.count.trim() });
      const fallback = countOf(preset.arguments[n - 1].default);
      if (fallback === null) return sharedText('dicePresets.error.countDefault', { argument: `{${n}}` });
      dice += fallback;
    } else {
      if (!Number.isInteger(row.count) || row.count < 1 || row.count > MAX_DICE) return sharedText('dicePresets.error.count');
      dice += row.count;
    }
    for (const face of row.faces ?? []) {
      const text = faceText(face).trim();
      if (text.length > MAX_FACE) return sharedText('dicePresets.error.faceLength');
      if (isItemFace(face)) {
        if (!text) return sharedText('dicePresets.error.itemName');
        if (items && !items.has(text.toLowerCase())) return sharedText('dicePresets.error.unknownItem', { item: text });
        continue;
      }
      for (const match of text.matchAll(PLACEHOLDER)) {
        const problem = argumentProblem(match[0], match[1]);
        if (problem) return problem;
      }
    }
  }
  const report = preset.report?.trim() ?? '';
  if (report.length > MAX_REPORT) return sharedText('dicePresets.error.reportLength');
  for (const match of report.matchAll(PLACEHOLDER)) {
    const inside = match[1].trim();
    const argument = /^[1-9]$/.test(inside) && Number(inside) <= preset.arguments.length;
    if (!argument && !names.has(inside.toLowerCase())) return sharedText('dicePresets.error.unknownReference', { placeholder: match[0] });
  }
  if (dice > MAX_DICE) return sharedText('dicePresets.error.tooManyDice');
  return null;
}

/** The preset as it is saved: trimmed texts, lower-case command, no faces when every side is blank. */
export function normalizedPreset(preset: DicePreset): DicePreset {
  const dice = preset.dice.map(row => {
    const faces = row.faces?.map(face => isItemFace(face) ? { item: face.item.trim() } : face.trim());
    const any = faces?.some(face => faceText(face) !== '');
    return { name: row.name.trim(), count: typeof row.count === 'string' ? row.count.trim() : row.count, sides: row.sides, ...any && { faces } };
  });
  const report = preset.report?.trim();
  return {
    command: normalizeCommand(preset.command) ?? preset.command.trim(), name: preset.name.trim(), owner: preset.owner,
    arguments: preset.arguments.map(a => ({ name: a.name.trim(), default: a.default.trim() })), dice, ...report && { report },
  };
}

/** The dice of a preset with its defaults, for the list (`d6 · Find`, `{2}d4 · Portions`). */
export function rowSummary(row: PresetRow): string {
  const count = typeof row.count === 'string' ? row.count.trim() : row.count === 1 ? '' : String(row.count);
  return `${count}d${row.sides} · ${row.name}`;
}

/** Whether a player may change a preset: the DM every one, a player their own. */
export function mayChange(preset: DicePreset, viewer: string): boolean {
  return viewer === 'dm' || preset.owner === viewer;
}

/** A card's arguments as typed (a phrase with spaces in quotes) and dice (`1d6 + 2d4`), for its subtitle. */
export function cardSubtitle(card: PresetCard): string {
  const args = card.args.map(arg => /\s/.test(arg) || !arg ? `"${arg}"` : arg);
  const dice = card.rows.map(row => `${row.values.length}d${row.sides}`).join(' + ');
  return `${[`/${card.command}`, ...args].join(' ')} · ${dice}`;
}

/** Whether a roll's `preset` field is a card this client can draw. */
export function isPresetCard(value: unknown): value is PresetCard {
  const card = value as PresetCard | undefined;
  return !!card && typeof card === 'object' && typeof card.name === 'string' && Array.isArray(card.rows) && Array.isArray(card.args);
}
