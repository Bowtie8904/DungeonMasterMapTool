// The "In plain words" summary reads every behaviour of the test catalogs (the test-step-zoo entries hold every step type) without
// throwing and without leaking JSON or `undefined`, and representative test entries read as snapshots.
import { describe, expect, it } from 'vitest';
import { STEPS } from './descriptors';
import { describeTrigger, ruleSentence, summarizeRule, summarizeSteps, summaryLines, summaryNames, type SummaryLine } from './summary';
import { rulesOf, type EntryFile } from '../test-support/catalog-rules';
import { testCatalogFiles } from '../test-support/test-catalogs';

const catalogFiles = testCatalogFiles;

const LEAKS = [/undefined/, /\[object/, /NaN/, /\{"/, /^\s*$/];

/** A lowercase kebab-case token ("mitigation-wings"): the shape of an internal id. */
const KEBAB = /^[a-z0-9]+(-[a-z0-9]+)+$/;

/** The internal ids an entry declares (counters, resources, pools, saved values, behaviours, effect keys, modes, creature kinds) and its display labels. */
function idsAndLabels(file: EntryFile): { ids: Set<string>; labels: Set<string> } {
  const ids = new Set<string>();
  const labels = new Set<string>();
  const visit = (value: unknown, key?: string): void => {
    if (Array.isArray(value)) return value.forEach(item => visit(item, key));
    if (value === null || typeof value !== 'object') {
      if (typeof value === 'string' && (key === 'label' || key === 'name')) labels.add(value);
      return;
    }
    const node = value as Record<string, unknown>;
    const add = (item: unknown) => { if (typeof item === 'string') ids.add(item); };
    if (['resource', 'bindPool', 'counter', 'state'].includes(node.type as string)) add(node.id);
    if (node.type === 'resource' || node.type === 'bindPool') add(node.pool);
    if (node.type === 'setMode') { add(node.group); add(node.mode); }
    if (node.type === 'createEntity' || node.type === 'selectEntities') add(node.kind);
    if (node.trigger !== undefined && node.steps !== undefined) add(node.id);
    if (typeof node.key === 'string' && typeof node.kind === 'string' && typeof node.stacking === 'string') add(node.key);
    for (const [child, item] of Object.entries(node)) visit(item, child);
  };
  visit(file.entry);
  return { ids, labels };
}

const flatten = (lines: SummaryLine[]): SummaryLine[] => lines.flatMap(line => [line, ...flatten(line.children ?? [])]);

describe('plain-words summary', () => {
  it('summarizes every test catalog behaviour without throwing, JSON or undefined', () => {
    const problems: string[] = [];
    let rules = 0;
    for (const file of catalogFiles())
      for (const { rule, automation } of rulesOf(file)) {
        rules++;
        const where = `${file.category}/${file.stem} ${String(rule.id)}`;
        let lines: string[];
        try {
          lines = summaryLines(rule, { names: summaryNames(automation) });
        } catch (error) {
          problems.push(`${where}: threw ${(error as Error).message}`);
          continue;
        }
        for (const line of [...lines, ruleSentence(rule)])
          if (LEAKS.some(pattern => pattern.test(line))) problems.push(`${where}: "${line}"`);
      }
    expect(rules).toBeGreaterThan(Object.keys(STEPS).length);
    expect(problems).toEqual([]);
  });

  it('words every step of the test catalogs (every step type) with its own sentence, not just the step name', () => {
    const fallbacks = new Map<string, string>();
    for (const file of catalogFiles())
      for (const { rule } of rulesOf(file))
        for (const line of flatten(summarizeSteps(rule.steps))) {
          const type = Object.entries(STEPS).find(([, step]) => line.text === `${step.name}.`)?.[0];
          if (type && !fallbacks.has(type)) fallbacks.set(type, `${file.category}/${file.stem} ${String(rule.id)}`);
        }
    expect(Object.fromEntries(fallbacks)).toEqual({});
  });

  it('never shows an internal id: counters, resources, saved values, pools, behaviours, effects and modes are named by their labels', () => {
    const problems: string[] = [];
    for (const file of catalogFiles()) {
      const { ids, labels } = idsAndLabels(file);
      for (const { rule, automation } of rulesOf(file))
        for (const line of summaryLines(rule, { names: summaryNames(automation) }))
          for (const match of line.matchAll(/“([^”]*)”|"([^"]*)"/g)) {
            const token = match[1] ?? match[2];
            if ((KEBAB.test(token) || ids.has(token)) && !labels.has(token))
              problems.push(`${file.category}/${file.stem} ${String(rule.id)}: “${token}” in "${line.trim()}"`);
          }
    }
    expect(problems).toEqual([]);
  });

  it('describes uses without a label by their count and period, and labelled things by their label', () => {
    const automation = { rules: [
      { id: 'uses-rule', trigger: { type: 'passive' }, steps: [{ type: 'counter', id: 'mitigation-wings', max: 1, per: 'longRest' },
        { type: 'resource', id: 'favor-points', label: 'Favor', initial: 0 }, { type: 'state', id: 'element', valueType: 'string', initial: 'fire' }] },
      { id: 'act', label: 'Call the Storm', trigger: { type: 'action' }, steps: [{ type: 'use', counter: 'mitigation-wings' },
        { type: 'spend', resource: { resource: 'favor-points' }, amount: 1 }, { type: 'setState', state: 'element', value: 'ice' },
        { type: 'removeEffect', key: 'storm-ward' }] },
    ], presentation: { stateFields: [{ state: 'element', label: 'Element' }] } };
    expect(summaryLines(automation.rules[1], { names: summaryNames(automation) })).toEqual(['When you use it:',
      '  1. Use it once (1 use per long rest).', '  2. Spend 1 “Favor”.', '  3. Set “Element” to ice.', '  4. Remove an effect.',
      '  Chat report: posts (no title yet) to the chat, listing what it did.']);
  });

  it('closes with whether and what the behaviour posts to the chat', () => {
    const action = { id: 'a', trigger: { type: 'action' }, texts: { reportTitle: 'Blood Puppet' },
      steps: [{ type: 'requestRoll', roll: { kind: 'spellcast' } }] };
    const last = (rule: unknown) => summaryLines(rule).at(-1);
    expect(last(action)).toBe('  Chat report: posts “Blood Puppet” to the chat, listing what it did. '
      + 'The roll it asks for gets its own roll card and is shown on the report again.');
    expect(last({ ...action, presentation: { noReport: true } })).toBe('  Chat report: none, nothing is posted to the chat when it is used.');
    expect(last({ ...action, presentation: { explicitReport: true } })).toBe('  Chat report: posts “Blood Puppet” to the chat, '
      + 'with only what it spends and its “Tell the table” lines (nothing is posted when there is nothing to say).');
    expect(last({ ...action, texts: { reportTitle: 'Blood Puppet', report: ['It hurts.'] }, steps: [{ type: 'roll', dice: { count: 1, sides: 6 } }] }))
      .toBe('  Chat report: posts “Blood Puppet” to the chat, with its own report lines. The dice it rolls are shown on the report.');
    expect(last({ id: 'w', trigger: { type: 'watch', condition: { expr: 'actor.hp == 0' } }, texts: { reportTitle: 'Down' }, steps: [] }))
      .toBe('  Chat report: posts “Down” to the chat, listing what it did.');
    expect(ruleSentence({ ...action, presentation: { noReport: true } })).toMatch(/Chat report: none/);
    // Kinds without a report of their own say nothing about one: an always-on bonus, a roll option, a roll reward, a rest choice.
    for (const rule of [{ trigger: { type: 'passive' }, steps: [] }, { trigger: { type: 'roll', phase: 'before', on: 'attack' }, steps: [] },
      { trigger: { type: 'roll', phase: 'after', on: 'action', activation: 'automatic' }, steps: [{ type: 'rollReward', hope: 1 }] },
      { trigger: { type: 'action', timing: 'rest' }, steps: [] }])
      expect(summarizeRule(rule).report).toBeUndefined();
  });

  it('reads amounts with their nouns in the right number, and names the character who changes first', () => {
    const automation = { rules: [{ id: 'decl', trigger: { type: 'passive' }, steps: [
      { type: 'counter', id: 'uses', max: 2, per: 'rest' }, { type: 'bindPool', id: 'pool', pool: 'favor', access: 'write' }] }] };
    const names = summaryNames(automation);
    const say = (step: Record<string, unknown>) => summarizeSteps([step], { names })[0].text;
    expect(say({ type: 'spend', resource: { track: 'armor' }, amount: 1 })).toBe('Spend 1 Armor Slot.');
    expect(say({ type: 'spend', resource: { track: 'armor' }, amount: 2 })).toBe('Spend 2 Armor Slots.');
    expect(say({ type: 'spend', resource: { resource: 'pool' }, amount: 1 })).toBe('Spend 1 point of the shared pool.');
    expect(say({ type: 'spend', resource: { track: 'stress' }, amount: { expr: 'actor.level' } })).toBe('Spend Stress equal to your level.');
    expect(say({ type: 'change', resource: { track: 'stress' }, operation: 'clear', amount: 'all' })).toBe('Clear all Stress.');
    expect(say({ type: 'change', resource: { resource: 'pool' }, operation: 'set', amount: 0 })).toBe('Set the shared pool to 0.');
    expect(say({ type: 'use', counter: 'uses' })).toBe('Use it once (2 uses per rest).');
    expect(say({ type: 'counter', id: 'uses', max: 1, per: 'longRest' })).toBe('Has 1 use, refilled every long rest.');
    expect(say({ type: 'modify', stat: 'thresholds', value: { expr: 'actor.tier' } })).toBe('Add your tier to both damage thresholds.');
    expect(say({ type: 'rollModifier', value: -2 })).toBe('Subtract 2 from the roll.');
    expect(say({ type: 'repostRoll', where: true, count: 1, prompt: 'Pick' })).toBe('Remove 1 die ("Pick") and post the roll again.');
    const steps = [{ type: 'selectTargets', prompt: 'Allies', from: 'connectedParty', min: 1, max: 2, as: 'targets' },
      { type: 'forEach', collection: { expr: 'results.targets' }, item: 'target', steps: [
        { type: 'change', resource: { track: 'hope' }, operation: 'gain', amount: 3, target: { expr: 'locals.target' } }] }];
    const picked = summarizeSteps(steps, { names: summaryNames({ rules: [{ id: 'act', trigger: { type: 'action' }, steps }] }) });
    expect(picked.map(line => line.text)).toEqual(['Ask the player to pick 1 to 2 characters from the connected party ("Allies").', 'For each picked character:']);
    expect(picked[1].children?.[0].text).toBe('That character gains 3 Hope.');
  });

  it('never throws on broken or unknown input', () => {
    for (const rule of [undefined, null, 3, 'x', [], {}, { trigger: 'x', steps: 'y' }, { trigger: { type: 'roll' }, steps: [null, 1, { type: 'nope' }, { type: 'spend' }] },
      { trigger: { type: 'event', event: 'nope' }, condition: { expr: 'actor.level >= 5' }, steps: [{ type: 'branch', condition: { x: 1 }, then: 'no' }] },
      { trigger: { type: 'watch' }, steps: [{ type: 'table', dice: { count: { expr: 'x' } }, outcomes: [null, { min: 'a' }] }] }]) {
      const lines = summaryLines(rule);
      expect(lines.length).toBeGreaterThan(0);
      for (const line of lines) expect(LEAKS.some(pattern => pattern.test(line)), line).toBe(false);
    }
  });

  it('reads a roll option the way a player would say it', () => {
    const rule = { id: 'r', trigger: { type: 'roll', phase: 'before', on: 'attack', activation: 'optional' },
      steps: [{ type: 'spend', resource: { track: 'hope' }, amount: 1 }, { type: 'rollModifier', dice: { count: 1, sides: 6 } }] };
    expect(summaryLines(rule)).toEqual(['Before you make an attack roll, you may choose to:', '  1. Spend 1 Hope.', '  2. Add 1d6 to the roll.']);
    expect(ruleSentence(rule)).toBe('Before you make an attack roll, you may choose to: Spend 1 Hope. Add 1d6 to the roll.');
    expect(summarizeRule({ ...rule, condition: { expr: 'results.x' } }).condition).toBe('only if an earlier step\'s result');
    // A formula with a pattern reads in words, a short custom one is quoted.
    expect(summarizeRule({ ...rule, condition: { expr: 'actor.tier >= 2 && !hasEffect("Wolf Form")' } }).condition)
      .toBe('only if your tier is at least 2 and you do not hold “Wolf Form”');
    expect(summarizeRule({ ...rule, condition: { expr: 'min(1, 2) > 0' } }).condition).toBe('only if the formula “min(1, 2) > 0”');
    expect(describeTrigger({ type: 'roll', phase: 'after', on: 'source:card:Fireball', activation: 'optional', audience: 'ally' }))
      .toBe('After an ally makes the roll of “Fireball”, you may choose to');
  });

  const REPRESENTATIVE = ['ancestries/test-ancestry', 'ancestries/test-step-zoo-ancestry', 'classes/test-class-elemental-path-foundation',
    'consumables/test-buff-draught', 'domain-cards/test-pool-card', 'domain-cards/test-step-zoo-card', 'items/test-step-zoo-item', 'weapons/test-linked-lantern'];
  it.each(REPRESENTATIVE)('summarizes %s', name => {
    const file = catalogFiles().find(item => `${item.category}/${item.stem}` === name)!;
    const text = rulesOf(file).filter(found => !found.nested).map(({ rule, automation }) => summaryLines(rule, { names: summaryNames(automation) }).join('\n')).join('\n\n');
    expect(text).toMatchSnapshot();
  });
});
