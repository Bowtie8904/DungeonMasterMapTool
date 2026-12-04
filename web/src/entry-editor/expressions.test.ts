// Task CE2: the two-way formula patterns. Every formula of the maintained catalogs either maps to a pattern that builds back to
// exactly the same formula, or stays a custom formula; the coverage is printed. Patterns read as plain words, and a rule offers a
// pattern exactly where the validator accepts its formula.
import { describe, expect, it } from 'vitest';
import { CatalogValidationError } from '../automation-v2/diagnostics';
import { fillRuleTexts, fillStepTexts } from '../automation-v2/required-texts';
import { REST_EVENTS, TRIGGER_EVENTS, type Rule, type Trigger, type ValueType } from '../automation-v2/schema';
import { validateCatalog } from '../automation-v2/validate';
import { STEPS } from './descriptors';
import { EVENT_FIELD_WORDS, QUANTITY_WORDS } from './expression-words';
import {
  buildCondition, buildNumber, candidateConditions, candidateQuantities, conditionText, describeCondition, describeNumber, EVENT_FIELDS,
  numberText, offeredConditions, offeredQuantities, parseCondition, parseNumber, type ConditionPattern, type FormulaPlace,
  type Namer, type NumberPattern,
} from './expressions';
import { describeExpressionDefault } from './summary';
import { catalogFiles } from '../test-support/entry-catalog';
import type { RuleContext } from './types';

type Json = Record<string, unknown>;

/** Every `{expr}` of the maintained catalogs with the field holding it. */
function maintainedFormulas(): { value: { expr: string }; field: string; where: string }[] {
  const found: { value: { expr: string }; field: string; where: string }[] = [];
  const visit = (value: unknown, field: string, where: string): void => {
    if (Array.isArray(value)) return value.forEach(item => visit(item, field, where));
    if (value === null || typeof value !== 'object') return;
    const node = value as Json;
    if (typeof node.expr === 'string' && Object.keys(node).length === 1) {
      found.push({ value: node as { expr: string }, field, where });
      return;
    }
    for (const [key, child] of Object.entries(node)) visit(child, key, where);
  };
  for (const file of catalogFiles()) visit(file.entry, '', `${file.category}/${file.stem}`);
  return found;
}

const namer: Namer = { resource: id => `resource ${id}`, state: id => `state ${id}`, effect: key => `“${key}”` };
const hasCustom = (pattern: ConditionPattern | NumberPattern): boolean => {
  switch (pattern.kind) {
    case 'custom': return true;
    case 'all': case 'any': return pattern.items.some(hasCustom);
    case 'compare': return hasCustom(pattern.left) || hasCustom(pattern.right);
    case 'choice': return hasCustom(pattern.when) || hasCustom(pattern.then) || hasCustom(pattern.otherwise);
    default: return false;
  }
};
const kindsIn = (pattern: ConditionPattern | NumberPattern, into: Set<string>): Set<string> => {
  if (pattern.kind !== 'custom') into.add(pattern.kind);
  if (pattern.kind === 'all' || pattern.kind === 'any') pattern.items.forEach(item => kindsIn(item, into));
  if (pattern.kind === 'compare') { kindsIn(pattern.left, into); kindsIn(pattern.right, into); }
  if (pattern.kind === 'choice') { kindsIn(pattern.when, into); kindsIn(pattern.then, into); kindsIn(pattern.otherwise, into); }
  return into;
};

describe('CE4 the value of the option picked', () => {
  const cruel = 'coalesce(first(results.trait), "Finesse") == "Finesse" ? actor.stats.traits.Finesse : (actor.stats.traits.Agility)';

  it('reads the converter\'s pick-by-option formula, builds it back exactly and words it by the options\' labels', () => {
    const parsed = parseNumber({ expr: cruel });
    expect(parsed.pattern).toMatchObject({ kind: 'pick', name: 'trait', fallback: 'Finesse', cases: [{ option: 'Finesse' }],
      otherwise: { kind: 'based', of: { kind: 'trait', trait: 'Agility' } } });
    expect(buildNumber(parsed)).toEqual({ expr: cruel });
    expect(describeNumber(parsed.pattern, { choices: { trait: { Finesse: 'Finesse', Agility: 'Agility' } } }, namer))
      .toBe('your Finesse if “Finesse” is picked, otherwise your Agility');
    const sizes = 'coalesce(first(results.dieSize), "4") == "4" ? 4 : (coalesce(first(results.dieSize), "4") == "6" ? 6 : (20))';
    expect(parseNumber(sizes).pattern).toMatchObject({ kind: 'pick', cases: [{ option: '4', value: { kind: 'fixed', value: 4 } }, { option: '6' }] });
    for (const other of [cruel.replace(' : (', ' : '), cruel.replace(' ? ', '  ? '), `${cruel} + 1`,
      'coalesce(first(results.a), "x") == "x" ? 1 : (coalesce(first(results.b), "x") == "y" ? 2 : (3))'])
      expect(parseNumber(other).pattern.kind).not.toBe('pick');
  });

  it('takes the maintained pick formulas from custom', () => {
    const picks = maintainedFormulas().filter(item => parseNumber(item.value).pattern.kind === 'pick');
    console.log(`CE4 pick pattern: ${picks.length} maintained formulas (${[...new Set(picks.map(item => item.where))].join(', ')})`);
    expect(picks.length).toBeGreaterThanOrEqual(3);
  });
});

describe('CE2 formula patterns over the maintained catalogs', () => {
  const formulas = maintainedFormulas();

  it('maps every maintained formula back to itself exactly, or keeps it as a custom formula', () => {
    const lossy: string[] = [];
    for (const { value, where } of formulas) {
      const condition = parseCondition(value);
      const number = parseNumber(value);
      if (condition.pattern.kind !== 'custom' && JSON.stringify(buildCondition(condition)) !== JSON.stringify(value))
        lossy.push(`${where}: condition ${value.expr} -> ${JSON.stringify(buildCondition(condition))}`);
      if (number.pattern.kind !== 'custom' && JSON.stringify(buildNumber(number)) !== JSON.stringify(value))
        lossy.push(`${where}: number ${value.expr} -> ${JSON.stringify(buildNumber(number))}`);
      // The bare-text form builds back the same text; a custom formula keeps its text.
      expect(buildCondition(parseCondition(value.expr))).toBe(value.expr);
      expect(buildNumber(parseNumber(value.expr))).toBe(value.expr);
    }
    expect(formulas.length).toBeGreaterThan(1000);
    expect(lossy).toEqual([]);
  });

  it('reports how many maintained formulas map to patterns, per pattern kind', () => {
    const top = new Map<string, number>();
    const inside = new Map<string, number>();
    const add = (map: Map<string, number>, key: string) => map.set(key, (map.get(key) ?? 0) + 1);
    let full = 0;
    let partial = 0;
    for (const { value } of formulas) {
      const condition = parseCondition(value).pattern;
      const pattern: ConditionPattern | NumberPattern = condition.kind !== 'custom' ? condition : parseNumber(value).pattern;
      add(top, pattern.kind === 'custom' ? 'custom' : `${condition.kind !== 'custom' ? 'condition' : 'number'}:${pattern.kind}`);
      if (pattern.kind === 'custom') continue;
      if (hasCustom(pattern)) partial++; else full++;
      for (const kind of kindsIn(pattern, new Set())) add(inside, kind);
    }
    // Condition fields hold yes/no formulas; the others hold numbers, but also targets, lists, words and dice filters.
    const CONDITION_FIELDS = new Set(['condition', 'when', 'while', 'where', 'filter', 'given', 'critical']);
    const conditionFields = formulas.filter(item => CONDITION_FIELDS.has(item.field));
    const conditionMapped = conditionFields.filter(item => parseCondition(item.value).pattern.kind !== 'custom').length;
    const otherFields = formulas.filter(item => !CONDITION_FIELDS.has(item.field));
    const numberMapped = otherFields.filter(item => parseNumber(item.value).pattern.kind !== 'custom').length;
    const distinct = new Set(formulas.map(item => item.value.expr));
    const distinctMapped = [...distinct].filter(expr => parseCondition(expr).pattern.kind !== 'custom' || parseNumber(expr).pattern.kind !== 'custom');
    const percent = (n: number) => `${(100 * n / formulas.length).toFixed(1)}%`;
    console.log([
      `CE2 coverage: ${formulas.length} formulas (${distinct.size} distinct, ${distinctMapped.length} of them mapped)`,
      `  mapped: ${full + partial} (${percent(full + partial)}), fully ${full} (${percent(full)}), with a custom part ${partial}`,
      `  condition fields: ${conditionMapped} of ${conditionFields.length} map to a condition pattern`,
      `  other fields (numbers, targets, lists, words): ${numberMapped} of ${otherFields.length} map to a number pattern`,
      '  by top-level pattern:', ...[...top].sort((a, b) => b[1] - a[1]).map(([kind, n]) => `    ${kind}: ${n} (${percent(n)})`),
      '  formulas using each pattern kind:', ...[...inside].sort((a, b) => b[1] - a[1]).map(([kind, n]) => `    ${kind}: ${n}`),
    ].join('\n'));
    expect(full + partial).toBeGreaterThan(formulas.length * 0.6);
  });

  it('never rewrites a formula written differently from the pattern\'s own spelling', () => {
    for (const text of ['actor.tier>=2', 'actor.tier >=  2', '(actor.tier) >= (2)', 'max( 0, actor.level )', '!(hasEffect("X"))',
      'resources . favor', 'contains(event.roll.tags,"attack")', '1.0 * actor.level', 'actor.tier >= 2 && ', 'nonsense(']) {
      const condition = parseCondition({ expr: text });
      const number = parseNumber({ expr: text });
      for (const built of [buildCondition(condition), buildNumber(number)]) expect(built).toEqual({ expr: text });
    }
  });
});

describe('CE2 patterns', () => {
  const words = (expr: string) => {
    const condition = parseCondition({ expr }).pattern;
    if (condition.kind !== 'custom') return describeCondition(condition, {}, namer);
    const number = parseNumber({ expr }).pattern;
    return number.kind === 'custom' ? undefined : describeNumber(number, {}, namer);
  };

  it.each([
    ['event.armor.requested > event.armor.cleared', 'the Armor Slots asked to clear is more than the Armor Slots cleared'],
    ['(event.roll.kind != "damage") && (!event.roll.critical && event.roll.outcome == "fear") && (!event.roll.successKnown || event.roll.critical || event.roll.success)',
      'the kind of roll is not a damage roll and the roll is with Fear and the roll succeeds (or has no known Difficulty)'],
    ['contains(state.knownStances, "Favored") && actor.tier >= 1', 'state knownStances includes “Favored” and your tier is at least 1'],
    ['contains(results.trait, "Agility")', 'the player picked “Agility”'],
    ['event.damage.amount > 0 && event.damage.severity >= 3',
      'the damage is more than 0 and the damage severity (1 minor, 2 major, 3 severe, 4 massive) is at least 3'],
    ['(actor.tracks.stress.max - actor.tracks.stress.marked) >= 1', 'your Stress slots minus marked Stress is at least 1'],
    ['max(0, actor.base.spellcast)', 'your Spellcast trait before bonuses (at least 0)'],
    ['(1) * results.quantity', '1 × an earlier step\'s result'],
    ['ceil((actor.stats.traits.Agility) / 2)', 'your Agility ÷ 2, rounded up'],
    ['actor.level >= 8 ? (4) : (actor.level >= 5 ? (3) : (actor.level >= 2 ? (2) : (1)))',
      '4 if your level is at least 8, otherwise 3 if your level is at least 5, otherwise 2 if your level is at least 2, otherwise 1'],
    ['hasFeature("Backstab") ? (8) : (hasFeature("Ambush") ? (6) : (4))',
      '8 if you have the feature “Backstab”, otherwise 6 if you have the feature “Ambush”, otherwise 4'],
    ['(!hasEffect("Ignition"))', 'you do not hold “Ignition”'],
    ['equipped("armor", source.id) && actor.tracks.armor.max > 0 && actor.tracks.armor.marked >= actor.tracks.armor.max',
      'this armor is equipped and your Armor Slots is more than 0 and your marked Armor Slots is at least your Armor Slots'],
    ['(event.roll.weapon && lower(event.roll.weaponRange) == "melee")', 'the roll uses a weapon and the range of the roll\'s weapon (in any case) is “melee”'],
    ['resources["favor"] >= 1', 'resource favor is at least 1'],
    ['contains(event.roll.tags, optionTag("damage"))', 'the roll uses one of this entry\'s roll options'],
    ['(loadoutCount("Sage") >= 4)', 'the number of your Sage cards in your loadout is at least 4'],
    ['(event.roll.kind != "damage") && ((event.roll.critical || event.roll.total >= 13))',
      'the kind of roll is not a damage roll and the roll is a critical success or totals at least 13'],
    ['(contains(event.roll.tags, "spellcast") || (contains(event.roll.tags, "attack") && event.roll.magic))',
      'the roll is a Spellcast roll or both the roll is an attack and the roll is magic'],
    ['actor.tier * 2', 'your tier × 2'],
    ['1 + resources.x', '1 + resource x'],
  ])('%s', (expr, expected) => {
    expect(words(expr)).toBe(expected);
  });

  it('keeps a group with a custom part as a pattern, the custom part verbatim', () => {
    const pattern = parseCondition({ expr: 'hasEffect("Phantom Retreat", false) && actor.tier >= 2' }).pattern;
    expect(pattern).toMatchObject({ kind: 'all', items: [{ kind: 'custom', expr: 'hasEffect("Phantom Retreat", false)' }, { kind: 'compare' }] });
    expect(describeCondition(pattern, {}, namer)).toBeUndefined();
  });

  it('builds new patterns with the parentheses their precedence needs', () => {
    const tier: NumberPattern = { kind: 'based', of: { kind: 'tier' }, steps: [] };
    const free: NumberPattern = { kind: 'based', of: { kind: 'free', track: 'stress' }, steps: [{ op: 'times', value: 2 }, { op: 'plus', value: 1, before: true }] };
    expect(numberText(free)).toBe('1 + (actor.tracks.stress.max - actor.tracks.stress.marked) * 2');
    const any: ConditionPattern = { kind: 'any', items: [{ kind: 'outcome', outcome: 'success' }, { kind: 'flag', field: 'roll.critical', not: true }] };
    const all: ConditionPattern = { kind: 'all', items: [any, { kind: 'compare', left: tier, operator: '>=', right: { kind: 'fixed', value: 2 } }] };
    expect(conditionText(all)).toBe('((!event.roll.successKnown || event.roll.critical || event.roll.success) || !event.roll.critical) && actor.tier >= 2');
    const choice: NumberPattern = { kind: 'choice', when: { kind: 'compare', left: tier, operator: '>=', right: { kind: 'fixed', value: 3 } },
      then: { kind: 'fixed', value: 8 }, otherwise: { kind: 'choice', when: { kind: 'has', what: 'feature', name: 'X' }, then: { kind: 'fixed', value: -1 }, otherwise: tier } };
    expect(numberText(choice)).toBe('actor.tier >= 3 ? 8 : hasFeature("X") ? -1 : actor.tier');
    // Reading the built formula again gives the same pattern (with the parentheses it now has).
    const unwrapped = (value: unknown): unknown => JSON.parse(JSON.stringify(value, (key, item: unknown) => key === 'wrap' ? undefined : item));
    expect(unwrapped(parseNumber(numberText(free)).pattern)).toEqual(free);
    expect(unwrapped(parseNumber(numberText(choice)).pattern)).toEqual(choice);
    expect(unwrapped(parseCondition(conditionText(all)).pattern)).toEqual(all);
  });

  it('keeps plain values and broken input as they were', () => {
    expect(parseCondition(true)).toEqual({ pattern: { kind: 'always', value: true }, form: 'plain' });
    expect(buildCondition(parseCondition(false))).toBe(false);
    expect(buildNumber(parseNumber(3))).toBe(3);
    for (const value of [null, { expr: 1 }, { expr: 'x', extra: 1 }, [1], 'not a formula ((']) {
      expect(buildCondition(parseCondition(value))).toEqual(value);
      expect(buildNumber(parseNumber(value))).toEqual(value);
    }
  });

  it('has words for every quantity and every event field the validator offers', () => {
    for (const [field, type] of EVENT_FIELDS) {
      const words = EVENT_FIELD_WORDS[field];
      expect(words, field).toBeDefined();
      if (type === 'boolean') expect(words.yes && words.no, field).toBeTruthy();
      else expect(words.name, field).toBeTruthy();
    }
    const place: FormulaPlace = { context: 'action' };
    for (const quantity of candidateQuantities(place))
      if (['level', 'tier', 'fear', 'trait', 'stat', 'track', 'free'].includes(quantity.kind))
        expect(describeNumber({ kind: 'based', of: quantity, steps: [] }, {}, namer), JSON.stringify(quantity)).not.toMatch(/“/);
    expect(Object.values(QUANTITY_WORDS).every(text => text.trim())).toBe(true);
  });

  it('words summary formulas by their pattern, with names from the automation', () => {
    const names = { results: { amount: 'Ask the player for a number' }, choices: { pick: { 'hunter-senses': 'Hunter Senses' } },
      options: {}, resources: { favor: 'Favor' }, states: {}, effects: { wolf: 'Wolf Form' } };
    expect(describeExpressionDefault('max(0, results.amount)', names)).toBe('the result of “Ask the player for a number” (at least 0)');
    expect(describeExpressionDefault('contains(results.pick, "hunter-senses")', names)).toBe('the player picked “Hunter Senses”');
    expect(describeExpressionDefault('contains(results.other, "hunter-senses")', names)).toBe('the player picked a particular option');
    expect(describeExpressionDefault('resources.favor >= 2', names)).toBe('“Favor” is at least 2');
    expect(describeExpressionDefault('!hasEffect("wolf")', names)).toBe('you do not hold “Wolf Form”');
    expect(describeExpressionDefault('min(1, 2)', names)).toBe('the formula “min(1, 2)”');
  });
});

// -------------------------------------------------------------------------------------------------------- contexts

const CHOICE_EVENTS: readonly string[] = [...REST_EVENTS, 'rest.reported', 'damage.before'];
const TRIGGERS: Record<RuleContext, Trigger> = {
  passive: { type: 'passive' }, action: { type: 'action' }, downtime: { type: 'action', timing: 'downtime' },
  rollBefore: { type: 'roll', phase: 'before', on: 'any', activation: 'optional' },
  rollAfter: { type: 'roll', phase: 'after', on: 'any', activation: 'optional' },
  claim: { type: 'claim' }, watch: { type: 'watch', condition: { expr: 'true' }, edge: 'enter' },
  ...Object.fromEntries(TRIGGER_EVENTS.map(event => [`event:${event}`, { type: 'event', event, ...CHOICE_EVENTS.includes(event) && { activation: 'optional' } }])),
} as Record<RuleContext, Trigger>;
const withType = (type: string): Json => ({ type, ...structuredClone(STEPS[type].defaults) as Json });
const SUPPORT: Json = { id: 'support', trigger: { type: 'passive' }, steps: [withType('resource'), withType('state')] };

/** Whether the validator accepts `expr` as the condition of a rule of `context` (with a step that may run there). */
function validatorAccepts(context: RuleContext, expr: string, step: Json): boolean {
  const rule = { id: 'rule', trigger: structuredClone(TRIGGERS[context]), condition: { expr }, steps: [structuredClone(step)] } as unknown as Rule;
  const support = structuredClone(SUPPORT) as unknown as Rule;
  for (const item of [support, rule]) { fillRuleTexts(item, { source: 'Test' }); fillStepTexts(item.steps, { source: 'Test' }); }
  try {
    validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: context === 'event:armor.cleared' ? 'armor' : 'domain-cards',
      entries: [{ id: 'test', name: 'Test', automation: { rules: [support, rule] } }] });
    return true;
  } catch (error) {
    if (error instanceof CatalogValidationError) return false;
    throw error;
  }
}

/** A step the validator accepts in a conditional rule of `context` (the condition `true`). */
function stepFor(context: RuleContext): Json {
  for (const type of ['report', 'let', 'rollModifier', 'grant', 'change', 'applyEffect', 'removeEffect', 'rollDifficulty', 'require', 'damageRules'])
    if (validatorAccepts(context, 'true', withType(type))) return withType(type);
  throw new Error(`No step for ${context}`);
}

describe('CE2 context-aware choices', () => {
  const place = (context: RuleContext): FormulaPlace => ({ context, resources: ['points'], states: { value: 'number' } });

  it.each(Object.keys(TRIGGERS) as RuleContext[])('offers in %s exactly the patterns the validator accepts there', context => {
    const step = stepFor(context);
    const where = place(context);
    const offered = new Set(offeredConditions(where).map(conditionText));
    const mismatches: string[] = [];
    for (const candidate of candidateConditions(where)) {
      const text = conditionText(candidate);
      const accepted = validatorAccepts(context, text, step);
      if (accepted !== offered.has(text)) mismatches.push(`${text}: offered ${offered.has(text)}, validator ${accepted}`);
    }
    expect(mismatches).toEqual([]);
    expect(offered.size).toBeGreaterThan(10);
  });

  it('offers roll results only after a roll, event fields only in their event, and resources only where declared', () => {
    const texts = (context: RuleContext, extra: Partial<FormulaPlace> = {}) => offeredConditions({ ...place(context), ...extra }).map(conditionText);
    const success = '!event.roll.successKnown || event.roll.critical || event.roll.success';
    expect(texts('rollAfter')).toContain(success);
    expect(texts('event:attack.made')).toContain(success);
    for (const context of ['rollBefore', 'passive', 'action', 'event:damage.before'] as RuleContext[]) expect(texts(context)).not.toContain(success);
    expect(texts('rollBefore')).toContain('contains(event.roll.tags, "attack")');
    expect(texts('action')).not.toContain('contains(event.roll.tags, "attack")');
    expect(texts('event:damage.after')).toContain('event.damage.armorMarked >= 1');
    expect(texts('event:damage.before')).not.toContain('event.damage.armorMarked >= 1');
    expect(texts('event:armor.cleared')).toContain('event.armor.requested >= 1');
    expect(texts('action', { resources: [] })).not.toContain('resources.points >= 1');
    expect(texts('action')).toContain('resources.points >= 1');
    expect(offeredQuantities(place('passive')).some(quantity => quantity.kind === 'event')).toBe(false);
  });

  it('offers earlier results and picks where a step before remembered them', () => {
    const results: Record<string, ValueType> = { value: 'number', choice: { array: 'string', maxItems: 2 } };
    const where: FormulaPlace = { ...place('action'), results };
    const offered = offeredConditions(where).map(conditionText);
    expect(offered).toContain('results.value >= 1');
    expect(offered).toContain('contains(results.choice, "")');
    // The validator agrees: a branch after "Remember a value" and "Ask the player to pick" reads both.
    for (const text of ['results.value >= 1', 'contains(results.choice, "")']) {
      const rule = { id: 'rule', trigger: { type: 'action' }, steps: [withType('let'), withType('choose'),
        { type: 'branch', condition: { expr: text }, then: [withType('report')] }] } as unknown as Rule;
      fillRuleTexts(rule, { source: 'Test' });
      fillStepTexts(rule.steps, { source: 'Test' });
      expect(() => validateCatalog({ format: 'dmmap-daggerheart', version: 2, category: 'domain-cards',
        entries: [{ id: 'test', name: 'Test', automation: { rules: [rule] } }] }), text).not.toThrow();
    }
  });
});
