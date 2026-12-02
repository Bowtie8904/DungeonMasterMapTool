import { isCatalogObject, type CatalogObject, type CatalogValue } from './catalog-fields';
import { loadCompendiumFile } from './daggerheart/catalog-loader';

export type VariantFieldKind = 'text' | 'long' | 'number' | 'dice' | 'select';
type Path = Array<string | number>;

/** One flat, human-readable value of an entry; `path` addresses it inside the working copy. */
export interface VariantField {
  section: string;
  label: string;
  kind: VariantFieldKind;
  path: Path;
  value: string | number;
  options?: string[];
}

const DICE = /^\s*\d*d\d+\s*([+-]\s*\d+)?\s*$/i;
export const isDiceFormula = (value: string): boolean => DICE.test(value);

const TRAITS = ['Agility', 'Strength', 'Finesse', 'Instinct', 'Presence', 'Knowledge'];
const RANGES = ['Melee', 'Very Close', 'Close', 'Far', 'Very Far'];
const BURDENS = ['One-Handed', 'Two-Handed'];
const DAMAGE_TYPES = ['physical', 'magical'];
const RARITIES = ['Common', 'Uncommon', 'Rare', 'Legendary'];

const KEY_LABELS: Record<string, string> = {
  value: 'Bonus', amount: 'Amount', dice: 'Dice', damage: 'Damage dice', max: 'Maximum uses', stress: 'Stress cost',
  hope: 'Hope cost', armor: 'Armor slots cost', difficulty: 'Difficulty', proficiency: 'Proficiency bonus',
  extraDice: 'Extra dice', dropLowest: 'Lowest dice dropped', onesAs: 'Ones count as', bonus: 'Bonus', gold: 'Gold cost',
  fail: 'Failure value', success: 'Success value', sides: 'Die sides', initial: 'Starting amount', min: 'Minimum',
  expression: 'Dice', default: 'Default value', hopeDie: 'Hope die size', damageDie: 'Damage die size', expendOn: 'Spent on',
  extraMoves: 'Extra moves', minHope: 'Minimum Hope', minimumHope: 'Minimum Hope', markStress: 'Stress marked',
  gainHope: 'Hope gained', giveFear: 'Fear given', saveArmor: 'Armor slots saved', armorSeverity: 'Armor severity',
};

function humanize(text: string): string {
  const words = text.replace(/^trait[.:]/, '').replace(/[_.:]+/g, ' ').replace(/([a-z])([A-Z])/g, '$1 $2').trim();
  return words ? words[0].toUpperCase() + words.slice(1) : '';
}

function describe(parent: CatalogObject): string {
  if (typeof parent.stat === 'string') return humanize(parent.stat);
  if (typeof parent.roll === 'string') return `${humanize(parent.roll)} roll`;
  if (typeof parent.resource === 'string') return humanize(parent.resource).toUpperCase() === 'HP' ? 'HP' : humanize(parent.resource);
  return '';
}

function sectionOf(chain: CatalogObject[]): string {
  for (let i = chain.length - 1; i >= 0; i--) {
    const label = chain[i].label;
    if (typeof label === 'string' && label.trim()) return label.trim();
  }
  return 'Passive effects';
}

/** The formula of a v2 automation dice object with constant whole numbers (`{count: 1, sides: 4}` is `1d4`), if it is one. */
function v2DiceFormula(value: CatalogObject): string | undefined {
  const keys = Object.keys(value);
  if (!keys.includes('count') || !keys.includes('sides') || keys.some(key => !['count', 'sides', 'bonus'].includes(key))) return undefined;
  if (keys.some(key => !Number.isInteger(value[key]))) return undefined;
  const bonus = (value.bonus as number | undefined) ?? 0;
  return `${value.count}d${value.sides}${bonus > 0 ? `+${bonus}` : bonus < 0 ? `${bonus}` : ''}`;
}

/** Every flat value a DM can sensibly change: statistics, numbers, dice formulas and descriptions. */
export function variantFields(entry: CatalogObject): VariantField[] {
  const fields: VariantField[] = [];
  const add = (field: VariantField): void => { fields.push(field); };
  const select = (current: unknown, options: string[]): string[] =>
    typeof current === 'string' && current && !options.includes(current) ? [...options, current] : options;

  if (typeof entry.text === 'string') add({ section: 'Description', label: 'Description', kind: 'long', path: ['text'], value: entry.text });
  if (typeof entry.rarity === 'string') {
    add({ section: 'Description', label: 'Rarity', kind: 'select', path: ['rarity'], value: entry.rarity, options: select(entry.rarity, RARITIES) });
  }
  if (typeof entry.tier === 'number') add({ section: 'Description', label: 'Tier', kind: 'number', path: ['tier'], value: entry.tier });

  const feature = entry.feature;
  if (isCatalogObject(feature)) {
    if (typeof feature.name === 'string') add({ section: 'Feature', label: 'Feature name', kind: 'text', path: ['feature', 'name'], value: feature.name });
    if (typeof feature.text === 'string') add({ section: 'Feature', label: 'Feature text', kind: 'long', path: ['feature', 'text'], value: feature.text });
  }

  const armor = entry.armor;
  if (isCatalogObject(armor)) {
    const labels: Record<string, string> = { score: 'Armor score', major: 'Major threshold', severe: 'Severe threshold' };
    for (const key of ['score', 'major', 'severe']) {
      if (typeof armor[key] === 'number') add({ section: 'Armor', label: labels[key], kind: 'number', path: ['armor', key], value: armor[key] });
    }
  }

  const weapon = entry.weapon;
  if (isCatalogObject(weapon)) {
    const choice = (key: string, label: string, options: string[]): void => {
      if (typeof weapon[key] === 'string') add({ section: 'Weapon', label, kind: 'select', path: ['weapon', key], value: weapon[key], options: select(weapon[key], options) });
    };
    choice('trait', 'Trait', TRAITS);
    choice('range', 'Range', RANGES);
    const damage = weapon.damage;
    if (isCatalogObject(damage)) {
      if (typeof damage.dice === 'string') add({ section: 'Weapon', label: 'Damage dice', kind: 'dice', path: ['weapon', 'damage', 'dice'], value: damage.dice });
      if (typeof damage.bonus === 'number') add({ section: 'Weapon', label: 'Damage bonus', kind: 'number', path: ['weapon', 'damage', 'bonus'], value: damage.bonus });
      if (typeof damage.type === 'string') {
        add({ section: 'Weapon', label: 'Damage type', kind: 'select', path: ['weapon', 'damage', 'type'], value: damage.type, options: select(damage.type, DAMAGE_TYPES) });
      }
    }
    choice('burden', 'Burden', BURDENS);
  }

  const automation = entry.automation;
  if (isCatalogObject(automation)) {
    const seen = new Map<string, number>();
    const walk = (value: CatalogValue, path: Path, chain: CatalogObject[], inEffect: boolean): void => {
      if (Array.isArray(value)) {
        value.forEach((child, index) => { if (typeof child === 'object') walk(child, [...path, index], chain, inEffect); });
        return;
      }
      if (!isCatalogObject(value)) return;
      const formula = v2DiceFormula(value);
      if (formula !== undefined) {
        // A v2 dice object (`{count, sides, bonus?}`) is one dice formula, as the v1 `"1d4"` string it was converted from.
        const section = sectionOf(chain);
        const base = KEY_LABELS[String(path[path.length - 1])] ?? 'Dice';
        const count = (seen.get(`${section}|${base}`) ?? 0) + 1;
        seen.set(`${section}|${base}`, count);
        add({ section, label: count > 1 ? `${base} (${count})` : base, kind: 'dice', path: [...automationPath, ...path], value: formula });
        return;
      }
      const here = [...chain, value];
      for (const [key, child] of Object.entries(value)) {
        const childPath = [...path, key];
        if (typeof child === 'object' && child !== null) { walk(child, childPath, here, inEffect || key === 'effect'); continue; }
        const kind: VariantFieldKind | '' = typeof child === 'number' ? 'number'
          : typeof child === 'string' && (key === 'text' || key === 'description') ? 'long'
            : typeof child === 'string' && key !== 'name' && DICE.test(child) ? 'dice' : '';
        if (!kind || key === 'version') continue;
        // A v2 step's `diceText` restates its `dice` object (Experience refund); it follows the dice field, never on its own.
        if (key === 'diceText' && isCatalogObject(value.dice) && v2DiceFormula(value.dice) !== undefined) continue;
        const section = sectionOf(here);
        const who = describe(value);
        const base = key === 'text' ? (inEffect ? 'Effect description' : 'Rules text')
          : key === 'description' ? 'Description' : (KEY_LABELS[key] ?? humanize(key));
        const label = who ? `${who}: ${base}` : base;
        const count = (seen.get(`${section}|${label}`) ?? 0) + 1;
        seen.set(`${section}|${label}`, count);
        add({ section, label: count > 1 ? `${label} (${count})` : label, kind, path: [...automationPath, ...childPath], value: child as string | number });
      }
    };
    const automationPath: Path = ['automation'];
    walk(automation, [], [], false);
  }
  return fields;
}

export function readPath(entry: CatalogObject, path: Path): CatalogValue | undefined {
  let current: CatalogValue | undefined = entry;
  for (const key of path) {
    if (current === null || typeof current !== 'object') return undefined;
    current = (current as Record<string | number, CatalogValue>)[key];
  }
  return current;
}

/** Writes a raw form value into the working copy, keeping numbers numeric. Returns false when the value is invalid. */
export function writeField(entry: CatalogObject, field: VariantField, raw: string): boolean {
  let value: string | number = raw;
  if (field.kind === 'number') {
    const parsed = Number(raw);
    if (raw.trim() === '' || !Number.isFinite(parsed)) return false;
    value = parsed;
  } else if (field.kind === 'dice') {
    if (!isDiceFormula(raw)) return false;
    value = raw.trim();
    const current = readPath(entry, field.path);
    if (isCatalogObject(current)) {
      // A v2 dice object: write the formula back as its parts, within the v2 bounds (1-1000 dice of 2-1000 sides).
      const [, count, sides, sign, bonus] = /^\s*(\d*)d(\d+)\s*(?:([+-])\s*(\d+))?\s*$/i.exec(value)!;
      const parts = { count: count ? Number(count) : 1, sides: Number(sides), bonus: bonus ? (sign === '-' ? -1 : 1) * Number(bonus) : 0 };
      if (parts.count < 1 || parts.count > 1000 || parts.sides < 2 || parts.sides > 1000 || Math.abs(parts.bonus) > 1000) return false;
      for (const key of Object.keys(current)) delete current[key];
      current.count = parts.count;
      current.sides = parts.sides;
      if (parts.bonus) current.bonus = parts.bonus;
      // A step that restates the pool as text (Experience refund `diceText`) must keep describing the same dice.
      const parent = readPath(entry, field.path.slice(0, -1));
      if (isCatalogObject(parent) && typeof parent.diceText === 'string')
        parent.diceText = `${parts.count}d${parts.sides}${parts.bonus > 0 ? `+${parts.bonus}` : parts.bonus < 0 ? `${parts.bonus}` : ''}`;
      return true;
    }
  }
  let target = entry as unknown as Record<string | number, CatalogValue>;
  for (const key of field.path.slice(0, -1)) target = target[key] as unknown as Record<string | number, CatalogValue>;
  target[field.path[field.path.length - 1]] = value;
  return true;
}

/**
 * Why a customized copy cannot be saved: a v2 automation block of it (the entry's, or a feature's or spell's) that no
 * longer validates, with the field path and reason; '' when it is valid. v1 automation is not checked here (the host's
 * catalog validation reads it, and an unconvertible v1 source keeps running on v1).
 */
export function variantAutomationProblem(category: string, variant: CatalogObject): string {
  // The live loader's per-source check: only explicit v2 blocks are validated (no on-load conversion).
  const { problems } = loadCompendiumFile({ format: 'dmmap-daggerheart', version: 1, category, entries: [variant] }, category);
  const diagnostics = problems.flatMap(problem => problem.diagnostics);
  return diagnostics.length ? `This change makes the copy's automation invalid, so it cannot be saved: ${diagnostics
    .map(diagnostic => `${diagnostic.path.replace(/^\/entries\/0/, '')}: ${diagnostic.message}`).join('; ')}` : '';
}

/** Replaces a changed dice formula inside descriptive text so "Clear 1d4 HP." follows its formula. */
export function replaceFormula(text: string, previous: string, next: string): string {
  const old = previous.trim();
  if (!old || old === next.trim()) return text;
  const escaped = old.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/\s+/g, '\\s*');
  return text.replace(new RegExp(`(?<![\\w])${escaped}(?![\\w])`, 'gi'), next.trim());
}
