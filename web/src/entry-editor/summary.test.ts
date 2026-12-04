// Task CE1: the "In plain words" summary reads every maintained behaviour without throwing and without leaking JSON or
// `undefined`, and representative entries read as snapshots.
import { describe, expect, it } from 'vitest';
import { STEPS } from './descriptors';
import { describeTrigger, resourceNames, ruleSentence, summarizeRule, summarizeSteps, summaryLines, type SummaryLine } from './summary';
import { catalogFiles, rulesOf } from './test-catalog';

const LEAKS = [/undefined/, /\[object/, /NaN/, /\{"/, /^\s*$/];

const flatten = (lines: SummaryLine[]): SummaryLine[] => lines.flatMap(line => [line, ...flatten(line.children ?? [])]);

describe('CE1 plain-words summary', () => {
  it('summarizes every maintained behaviour without throwing, JSON or undefined', () => {
    const problems: string[] = [];
    let rules = 0;
    for (const file of catalogFiles())
      for (const { rule, automation } of rulesOf(file)) {
        rules++;
        const where = `${file.category}/${file.stem} ${String(rule.id)}`;
        let lines: string[];
        try {
          lines = summaryLines(rule, { resources: resourceNames(automation) });
        } catch (error) {
          problems.push(`${where}: threw ${(error as Error).message}`);
          continue;
        }
        for (const line of [...lines, ruleSentence(rule)])
          if (LEAKS.some(pattern => pattern.test(line))) problems.push(`${where}: "${line}"`);
      }
    expect(rules).toBeGreaterThan(2000);
    expect(problems).toEqual([]);
  });

  it('words every maintained step with its own sentence, not just the step name', () => {
    const fallbacks = new Map<string, string>();
    for (const file of catalogFiles())
      for (const { rule } of rulesOf(file))
        for (const line of flatten(summarizeSteps(rule.steps))) {
          const type = Object.entries(STEPS).find(([, step]) => line.text === `${step.name}.`)?.[0];
          if (type && !fallbacks.has(type)) fallbacks.set(type, `${file.category}/${file.stem} ${String(rule.id)}`);
        }
    expect(Object.fromEntries(fallbacks)).toEqual({});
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
    expect(summarizeRule({ ...rule, condition: { expr: 'results.x' } }).condition).toBe('only if the result “x”');
    expect(describeTrigger({ type: 'roll', phase: 'after', on: 'source:card:Fireball', activation: 'optional', audience: 'ally' }))
      .toBe('After an ally makes the roll of “Fireball”, you may choose to');
  });

  const REPRESENTATIVE = ['ancestries/aetheris', 'ancestries/firbolg', 'ancestries/clank', 'armor/reservoir-plate', 'classes/brawler-martial-artist-foundation',
    'classes/druid', 'consumables/boomberry', 'domain-cards/deathrun', 'domain-cards/wild-surge', 'domain-cards/vitality', 'items/airblade-charm',
    'weapons/torch', 'communities/duneborne'];
  it.each(REPRESENTATIVE)('summarizes %s', name => {
    const file = catalogFiles().find(item => `${item.category}/${item.stem}` === name)!;
    const text = rulesOf(file).filter(found => !found.nested).map(({ rule, automation }) => summaryLines(rule, { resources: resourceNames(automation) }).join('\n')).join('\n\n');
    expect(text).toMatchSnapshot();
  });
});
