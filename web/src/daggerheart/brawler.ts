import { CharacterSheet } from './data';
import { automationSources, type Automation } from './engine';
import { sourceInstances, type SourceState } from './automation-state';
import { stanceCatalog } from './creation-declarations';

/** The martial stances of the character's sources, v1 (`stances`) and v2 (the stance declaration, `stanceCatalog`). */
export function martialStances(c: CharacterSheet): NonNullable<Automation['stances']> {
  return automationSources(c).flatMap(a => stanceCatalog(a));
}

/**
 * Saves the character's known stances: the sheet's list (v1, and the seed of a v2 record that does not exist yet) and the
 * `knownStances` state of every v2 source that declares stances, whose record is authoritative once it exists (a later sync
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

export function missingStanceChoices(c: CharacterSheet): number {
  const foundationLevel = c.levelUps?.find(l => l.advancements.some(a => a.multiclass?.subclass === 'Brawler: Martial Artist'))?.level ?? 1;
  return Math.max(0, 2 + c.level - foundationLevel - (c.knownStances?.length ?? 0));
}

export function stanceProblems(catalog: NonNullable<Automation['stances']>, names: string[], count: number, tier: number, known: string[] = []): string[] {
  return names.length !== count || new Set(names).size !== count
    || names.some(name => known.includes(name) || !catalog.some(s => s.name === name && s.tier <= tier))
    ? [`Choose ${count} different, unknown stance${count === 1 ? '' : 's'} from tier ${tier} or below.`] : [];
}

export function comboDie(c: CharacterSheet): number {
  const increases = (c.levelUps ?? []).flatMap(l => l.advancements).filter(a => a.type === 'combo').length;
  return [4, 6, 8, 10, 12][Math.min(4, increases)];
}

