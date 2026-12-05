import { CharacterSheet } from './data';
import { automationSources } from './engine';
import { sourceInstances } from './automation-state';
import { stanceCatalog, type Stance } from './creation-declarations';
import { type SourceState } from '../automation/state';
import { sharedPlural } from './text-catalog';

/** The martial stances of the character's sources (their stance declaration, `stanceCatalog`). */
export function martialStances(c: CharacterSheet): Stance[] {
  return automationSources(c).flatMap(a => stanceCatalog(a));
}

/**
 * Saves the character's known stances: the sheet's list (the seed of a record that does not exist yet) and the
 * `knownStances` state of every source that declares stances, whose record is authoritative once it exists (a later sync
 * never overwrites it, so a level-up must write it).
 */
export function setKnownStances(c: CharacterSheet, names: string[] | undefined): void {
  c.knownStances = names;
  for (const instance of sourceInstances(c)) {
    const automation = instance.automation as { rules?: unknown } | undefined;
    if (!Array.isArray(automation?.rules) || !stanceCatalog(automation).length) continue;
    const sources = (c.automationState ??= { version: 1, sources: {} }).sources;
    const record: SourceState = sources[instance.key] ??= { source: { kind: instance.kind, name: instance.name } };
    record.state = { ...record.state, knownStances: [...names ?? []] };
  }
}

export function stanceProblems(catalog: Stance[], names: string[], count: number, tier: number, known: string[] = []): string[] {
  return names.length !== count || new Set(names).size !== count
    || names.some(name => known.includes(name) || !catalog.some(s => s.name === name && s.tier <= tier))
    ? [sharedPlural('mancer.problem.stances', count, { count, tier })] : [];
}

export function comboDie(c: CharacterSheet): number {
  const increases = (c.levelUps ?? []).flatMap(l => l.advancements).filter(a => a.type === 'combo').length;
  return [4, 6, 8, 10, 12][Math.min(4, increases)];
}

