import { describe, expect, it } from 'vitest';
import { AUTOMATION_STATE_VERSION, syncAutomationState } from '../daggerheart/automation-state';
import { emptyCharacter, type CharacterSheet, type DomainCard, type Feature } from '../daggerheart/data';
import { availableRollTriggers, runAction, sheetActions, type Automation as V1Automation } from '../daggerheart/engine';
import { runSheetRule, sheetActor, sheetContext, sheetSources, v2Actions } from './dispatch';
import type { Automation } from './schema';

const feature = (name: string, automation: unknown): Feature =>
  ({ source: 'Class', name, text: '', automation: automation as V1Automation });
const card = (name: string, automation: unknown): DomainCard =>
  ({ level: 1, domain: 'Grace', type: 'Ability', name, text: '', recall: 0, automation: automation as V1Automation });

const surge: Automation = { rules: [
  { id: 'setup', trigger: { type: 'passive' }, steps: [{ type: 'resource', id: 'charge', label: 'Charge', initial: 0, max: 3 }] },
  { id: 'surge', label: 'Surge', trigger: { type: 'action' }, steps: [
    { type: 'spend', resource: { track: 'hope' }, amount: 1 },
    { type: 'change', resource: { resource: 'charge' }, operation: 'gain', amount: 1, as: 'gained' },
  ] },
  { id: 'loaded', label: 'Loaded', trigger: { type: 'action' }, condition: { expr: 'resources.charge > 0' }, steps: [] },
] };
const rally = { actions: [{ id: 'rally', label: 'Rally', cost: { hope: 1 } }] };

function sheet(): CharacterSheet {
  const c = emptyCharacter('Hero');
  c.mancer = { done: true };
  c.features = [feature('Rally', rally), feature('Surge', surge), feature('Broken', { rules: [{ id: 'x', trigger: { type: 'action' }, steps: [] }] })];
  c.loadout = [card('Glow', { rules: [{ id: 'glow', label: 'Glow', trigger: { type: 'action' }, steps: [{ type: 'report', text: 'Glowing' }] }] })];
  expect(syncAutomationState(c)).toBeUndefined();
  return c;
}

const key = (c: CharacterSheet, name: string) => [...c.features, ...c.loadout].find(row => row.name === name)!.instanceId!;

describe('v2 sheet dispatch', () => {
  it('uses the persisted source key for active effects when building actor snapshots', () => {
    const c = emptyCharacter('Hero');
    c.effects = [{ id: 'effect-1', name: 'Ward', kind: 'buff', source: 'Rally',
      sourceKey: 'feature-123', until: 'rest' }];
    expect(sheetActor(c, 'self').effects).toEqual([{ id: 'effect-1', key: 'Ward', source: 'feature-123' }]);
  });

  it('enumerates valid v2 sources, reports invalid ones, and leaves v1 sources to the v1 engine', () => {
    const c = sheet();
    const { sources, problems } = sheetSources(c);
    expect(sources.map(source => [source.name, source.category, source.key])).toEqual([
      ['Surge', 'classes', key(c, 'Surge')], ['Glow', 'domain-cards', key(c, 'Glow')]]);
    expect(problems).toEqual([{ source: key(c, 'Broken'), name: 'Broken',
      message: 'Invalid v2 automation: /rules/0/label: User-invoked rules require a label' }]);
    expect(v2Actions(c).actions.map(({ source, rule }) => `${source.name}:${rule.id}`)).toEqual(['Surge:surge', 'Glow:glow']);
  });

  it('runs a v2 action against a staged copy and never mutates the sheet', async () => {
    const c = sheet();
    const before = structuredClone(c);
    const result = await runSheetRule(c, key(c, 'Surge'), 'surge');
    if (result.status !== 'completed') throw new Error(JSON.stringify(result));
    expect(result.results).toEqual({ gained: 1 });
    expect(result.state.actors.self.tracks.hope.current).toBe(1);
    expect(result.state.sources[key(c, 'Surge')].resources).toEqual({ charge: 1 });
    expect(c).toEqual(before);
    // Committed state feeds the next run's conditions.
    const ctx = sheetContext(c, { sources: sheetSources(c).sources });
    expect(ctx.state.sources[key(c, 'Surge')]?.resources?.charge ?? 0).toBe(0);
    c.automationState = { version: AUTOMATION_STATE_VERSION, sources: result.state.sources };
    expect(v2Actions(c).actions.map(({ rule }) => rule.id)).toContain('loaded');
  });

  it('fails runs of invalid, unknown, or unsynced sources with actionable diagnostics', async () => {
    const c = sheet();
    expect(await runSheetRule(c, key(c, 'Broken'), 'x')).toEqual({ status: 'failed', diagnostics: [{ path: '', code: 'source',
      source: key(c, 'Broken'), message: 'Invalid v2 automation: /rules/0/label: User-invoked rules require a label' }] });
    expect(await runSheetRule(c, 'feat-ffffffff', 'x')).toMatchObject({ status: 'failed',
      diagnostics: [{ code: 'source', message: 'No runnable v2 source "feat-ffffffff" on this sheet' }] });
    expect(await runSheetRule(c, key(c, 'Surge'), 'missing')).toMatchObject({ status: 'failed',
      diagnostics: [{ code: 'reference', message: '"Surge" has no rule "missing"' }] });

    const unsynced = emptyCharacter('New');
    unsynced.features = [feature('Surge', surge)];
    expect(sheetSources(unsynced)).toEqual({ sources: [], problems: [{ source: 'features/0', name: 'Surge',
      message: 'This v2 source has no instance ID yet; sync the sheet automation state before running it' }] });
  });

  it('reports every v2 source when the saved automation state cannot be read', () => {
    const c = sheet();
    c.automationState = { version: 99, sources: {} } as unknown as CharacterSheet['automationState'];
    const { sources, problems } = sheetSources(c);
    expect(sources).toEqual([]);
    expect(problems.map(problem => problem.name)).toEqual(['Surge', 'Broken', 'Glow']);
    expect(problems[0].message).toBe('Saved automation state is invalid or from a newer version, so v2 sources cannot run');
  });

  it('keeps v1 actions and roll triggers working beside v2 sources', () => {
    const c = sheet();
    expect(sheetActions(c.features[1].automation)).toEqual([]);
    expect(availableRollTriggers(c, { source: 'trait:Presence', hope: 3, fear: 9, total: 12 })).toEqual([]);
    expect(runAction(c, 'feat:Rally', c.features[0].automation!, sheetActions(c.features[0].automation)[0], 'Rally')).toBeTruthy();
    expect(c.hope.on).toBe(1);
  });
});
