import { writeFileSync } from 'node:fs';
import { afterAll, describe, expect, it } from 'vitest';
import { currentSession, startSession } from '../core/session';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { sheetContext } from '../daggerheart/automation/dispatch';
import { ABSENT, ActorRef, EntityRef, evaluate, evaluateValue, EvaluationError, isRecord, Optional, parse, record,
  ResourceHandle, type ActorSnapshot, type EvalEnv, type RuntimeValue } from './evaluate';
import { readFixture, subsetViolation, type EvaluationCase, type Outcome } from '../test-support/evaluation-conformance';
import type { Value } from './schema';

// Shared with the Java host (EvaluationConformanceTest): evaluate.ts must produce each case's `expect`, and the Java
// HostEvaluator the same outcome (or `host` for expressions outside the host evaluation subset). To regenerate the
// TypeScript outcomes after a deliberate evaluate.ts change, run this file with EVALUATION_FIXTURE_OUT=<file> and
// review the written outcomes before copying them into the fixture.
const fixture = readFixture();
const { defaults } = fixture;

/** Fixture JSON to a runtime value (see the fixture's description for the tags). */
function decode(json: unknown): RuntimeValue {
  if (Array.isArray(json)) return Object.freeze(json.map(decode));
  if (typeof json !== 'object' || json === null) return json as RuntimeValue;
  const tagged = json as Record<string, unknown>;
  if (tagged.$absent === true) return ABSENT;
  if ('$present' in tagged) return new Optional(true, decode(tagged.$present));
  if (tagged.$number === '-0') return -0;
  if ('$repeat' in tagged) {
    const [item, count] = tagged.$repeat as [unknown, number];
    return Object.freeze(Array.from({ length: count }, () => decode(item)));
  }
  if (typeof tagged.$entity === 'string') return new EntityRef('src', tagged.$entity);
  return record(Object.fromEntries(Object.entries(tagged).map(([key, value]) => [key, decode(value)])));
}

/** A runtime value as tagged fixture JSON. Handles never appear in a case's result. */
function encode(value: RuntimeValue): unknown {
  if (typeof value === 'number') return Object.is(value, -0) ? { $number: '-0' } : value;
  if (typeof value === 'string' || typeof value === 'boolean') return value;
  if (Array.isArray(value)) return (value as readonly RuntimeValue[]).map(encode);
  if (value instanceof Optional) return value.present ? { $present: encode(value.value!) } : { $absent: true };
  if (isRecord(value)) return Object.fromEntries(Object.entries(value).map(([key, child]) => [key, encode(child)]));
  throw new Error(`A case result must not be a handle: ${String(value)}`);
}

function env(item: EvaluationCase): EvalEnv {
  const actor = defaults.actor;
  const c = { ...emptyCharacter('Fixture'), ...structuredClone(fixture.sheets[item.sheet ?? defaults.sheet]) } as CharacterSheet;
  const ctx = sheetContext(c, { actor });
  const stats = fixture.stats[item.stats ?? defaults.stats] as unknown as ActorSnapshot['stats'];
  const snapshot: ActorSnapshot = { ...ctx.state.actors[actor], stats };
  const roots: Record<string, unknown> = { ...defaults.roots, ...item.roots };
  const character = record({ class: ctx.character.class, subclass: ctx.character.subclass,
    ancestries: Object.freeze([...ctx.character.ancestries]), community: ctx.character.community, ancestry: ctx.character.ancestry ?? '',
    ancestryFeature: ctx.character.ancestryFeature === undefined ? ABSENT : new Optional(true, ctx.character.ancestryFeature) });
  return {
    root: name => name === 'actor' ? new ActorRef(actor) : Object.hasOwn(roots, name) ? decode(roots[name])
      : name === 'character' ? character : undefined,
    actor: id => {
      if (id !== actor) throw new EvaluationError('reference', `Actor "${id}" is not available`);
      return snapshot;
    },
    entity: ref => ({ id: ref.id, kind: 'imp', name: 'Imp', stats: { hp: 3 } }),
    queries: { ...ctx.queries, hasEffect: (key, includeProtected = true) => snapshot.effects.some(effect => effect.key === key && (includeProtected || !effect.protected)) },
    track: track => new ResourceHandle(actor, { track }),
    resource: id => new ResourceHandle(actor, { source: 'src', resource: id }),
  };
}

function outcome(item: EvaluationCase): Outcome {
  currentSession().disabledActors = new Set(item.disabledActors ?? []);
  try {
    const environment = env(item);
    const value = item.expr !== undefined ? evaluate(parse(item.expr), environment) : evaluateValue(item.value as Value, environment);
    return { value: encode(value) };
  } catch (error) {
    if (error instanceof EvaluationError) return { error: { code: error.code, message: error.message } };
    throw error;
  } finally {
    startSession();
  }
}

const generated: Record<string, Outcome> = {};
afterAll(() => {
  const out = process.env.EVALUATION_FIXTURE_OUT;
  if (out) writeFileSync(out, JSON.stringify(generated, null, 1));
});

describe('shared v2 host evaluation conformance', () => {
  it('has uniquely named expression and step-data cases with values and errors', () => {
    const { cases } = fixture;
    expect(new Set(cases.map(item => item.name)).size).toBe(cases.length);
    for (const item of cases) {
      expect((item.expr === undefined) !== (item.value === undefined), item.name).toBe(true);
      expect(['js', 'spec', 'ts'], item.name).toContain(item.verified);
    }
    expect(cases.some(item => 'value' in item.expect)).toBe(true);
    expect(cases.some(item => 'error' in item.expect)).toBe(true);
  });

  it('marks exactly the cases outside the host subset with the host diagnostic', () => {
    for (const item of fixture.cases) {
      const violation = subsetViolation(fixture, item);
      expect(item.host, item.name).toEqual(violation === undefined ? undefined : { error: { code: 'unsupported', message: violation } });
    }
  });

  it.each(fixture.cases.map(item => [item.name, item] as const))('%s', (_name, item) => {
    const result = outcome(item);
    generated[item.name] = result;
    if (!process.env.EVALUATION_FIXTURE_OUT) expect(result).toEqual(item.expect);
  });
});
