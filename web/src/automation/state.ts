// The shape and limits of the persisted, source-namespaced automation state that a workflow stages and commits.
// The character sheet's persistence (daggerheart/automation-state.ts) validates and seeds it; the runtime reads and
// writes records of this shape. Contract: docs/AUTOMATION_V2_SCHEMA.md, "Persisted automation state".

import type { Reset } from './schema';

/** Bound for every map, array and entity list in the persisted state. */
export const MAX_STATE_ITEMS = 1000;
export const MAX_STATE_SOURCES = 5000;
export const MAX_ENTITY_STATS = 64;
export const MAX_STATE_STRING = 1024;

export type SourceKind = 'feature' | 'heritage' | 'card' | 'spell' | 'borrowed' | 'weapon' | 'armor' | 'item'
  | 'training' | 'effect' | 'effectFeature';
export type StateScalar = number | boolean | string;
export type StateValue = StateScalar | number[] | boolean[] | string[];

export interface CounterState { used: number; per: Reset }
export interface EntityState { id: string; kind: string; name: string; stats: Record<string, number> }
export interface ModeState { mode: string; effect?: string }

/** State owned by one source instance. Core tracks (HP, Stress, Hope, Armor) are never stored here. */
export interface SourceState {
  /** Informational descriptor refreshed from the sheet; the record key is the identity. */
  source: { kind: SourceKind; name: string };
  resources?: Record<string, number>;
  counters?: Record<string, CounterState>;
  state?: Record<string, StateValue>;
  entities?: EntityState[];
  modes?: Record<string, ModeState>;
}

/** Keys that are never valid IDs or map keys in the persisted state. */
export const RESERVED_KEYS: ReadonlySet<string> = new Set(['__proto__', 'prototype', 'constructor']);

const LOCAL_ID = /^[A-Za-z0-9_-]{1,128}$/;

/** Whether `value` is a valid local ID (an entity's or effect's ID within its source). */
export function isLocalId(value: unknown): value is string {
  return typeof value === 'string' && LOCAL_ID.test(value) && !RESERVED_KEYS.has(value);
}
