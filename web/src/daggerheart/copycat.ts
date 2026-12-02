import { hostFetch } from '../api';
import type { CharacterSheet, DomainCard, Spell } from './data';

export interface CopycatCandidate {
  actorId: string;
  actorName: string;
  card: DomainCard;
}

export const copycatCost = (level: number): number => Math.ceil(level / 2);

let disabledActors = new Set<string>();
export function setDisabledCopycatSources(ids: Iterable<string>): void { disabledActors = new Set(ids); }
export function actorAutomationAvailable(id?: string): boolean { return !id || !disabledActors.has(id); }
export function copiedCardAvailable(card: DomainCard): boolean {
  return !!card.borrowedCard && !disabledActors.has(card.borrowedCard.sourceActorId);
}

/** Borrowed cards contribute rules, but never occupy a slot or count toward Touched. */
export function activeCards(c: CharacterSheet): DomainCard[] {
  return c.loadout.flatMap(card => card.name === 'Copycat' && card.borrowedCard && copiedCardAvailable(card)
    ? [card, card.borrowedCard.card] : [card]);
}

export function activeCardSources(c: CharacterSheet): Array<{ key: string; name: string; auto?: DomainCard['automation'] }> {
  return c.loadout.flatMap(card => {
    const sources = [{ key: `card:${card.name}`, name: card.name, auto: card.automation },
      ...(card.spells ?? []).map(spell => ({ key: `card:${card.name}/${spell.name}`, name: spell.name, auto: spell.automation }))];
    if (card.name === 'Copycat' && card.borrowedCard && copiedCardAvailable(card)) {
      const borrowed = card.borrowedCard.card;
      sources.push({ key: `card:Copycat/${borrowed.name}`, name: borrowed.name, auto: borrowed.automation },
        ...(borrowed.spells ?? []).map(spell => ({ key: `card:Copycat/${borrowed.name}/${spell.name}`, name: spell.name, auto: spell.automation })));
    }
    return sources;
  });
}

/**
 * A v2 effect's `group` is an ID, so its borrowed-card namespace cannot contain the "/" a v1 group gets (task J3): it becomes
 * `Copycat_<card>_<group>` (characters other than letters, digits, "_" and "-" replaced by "_", at most 128), as the host's
 * `CopycatCards.borrowedGroup`. Only the effect's own field is rewritten.
 */
export const borrowedGroup = (prefix: string, group: string): string => `${prefix}_${group}`.replace(/[^A-Za-z0-9_-]/g, '_').slice(0, 128);

/** Whether `key` is the v2 source key of the Copycat row `copycat`'s borrowed card or of one of its spells. */
export const borrowedV2Key = (copycat: DomainCard, key: string): boolean =>
  !!copycat.instanceId && (key === `${copycat.instanceId}/borrowed` || key.startsWith(`${copycat.instanceId}/borrowed/`));

/** Keep the borrowed card's pools, effects and roll tags separate from owned cards. */
export function prepareBorrowedCard(card: DomainCard): DomainCard {
  const borrowed = structuredClone(card);
  delete borrowed.borrowedCard;
  delete borrowed.catalog;
  const prefix = `Copycat/${card.name}`;
  const replacements = new Map<string, string>();
  replacements.set(`card:${card.name}`, `card:${prefix}`);
  for (const spell of card.spells ?? []) {
    replacements.set(`card:${spell.name}`, `card:${prefix}/${spell.name}`);
    replacements.set(`card:${card.name}/${spell.name}`, `card:${prefix}/${spell.name}`);
  }
  const discover = (value: unknown, v2: boolean): void => {
    if (Array.isArray(value)) { value.forEach(item => discover(item, v2)); return; }
    if (!value || typeof value !== 'object') return;
    const obj = value as Record<string, unknown>;
    for (const resource of (obj.resources as Array<{ id: string }> | undefined) ?? []) replacements.set(resource.id, `${prefix}/${resource.id}`);
    if (obj.effect && typeof obj.effect === 'object') {
      const effect = obj.effect as { name?: string; group?: string };
      if (effect.name) replacements.set(effect.name, `${prefix}: ${effect.name}`);
      if (effect.group && !v2) replacements.set(effect.group, `${prefix}/${effect.group}`);
    }
    if (obj.dicePool && typeof obj.dicePool === 'object') {
      const pool = obj.dicePool as { id?: string };
      if (pool.id) replacements.set(pool.id, `${prefix}/${pool.id}`);
    }
    Object.values(obj).forEach(item => discover(item, v2));
  };
  const isV2 = (automation: unknown): boolean => typeof automation === 'object' && automation !== null && 'rules' in automation;
  discover(borrowed.automation, isV2(borrowed.automation));
  borrowed.spells?.forEach(spell => discover(spell.automation, isV2(spell.automation)));
  const rewrite = (value: unknown, v2: boolean): unknown => {
    if (typeof value === 'string') {
      // A v2 roll selector (`source:<v1 selector>`, task N2) names the same source tag as its v1 form.
      if (value.startsWith('source:')) return `source:${rewrite(value.slice('source:'.length), v2) as string}`;
      for (const [from, to] of replacements) if (from.startsWith('card:')) {
        for (const kind of ['featureAction', 'option']) if (value.startsWith(`${kind}:${from}:`))
          return value.replace(`${kind}:${from}:`, `${kind}:${to}:`);
      }
      return replacements.get(value) ?? value;
    }
    if (Array.isArray(value)) return value.map(item => rewrite(item, v2));
    if (value && typeof value === 'object') {
      const out = Object.fromEntries(Object.entries(value).map(([key, entry]) => [replacements.get(key) ?? key, rewrite(entry, v2)])) as Record<string, unknown>;
      const effect = (value as { effect?: unknown }).effect;
      if (v2 && typeof effect === 'object' && effect !== null && typeof (effect as { group?: unknown }).group === 'string'
          && typeof out.effect === 'object' && out.effect !== null)
        (out.effect as { group: string }).group = borrowedGroup(prefix, (effect as { group: string }).group);
      return out;
    }
    return value;
  };
  borrowed.automation = rewrite(borrowed.automation, isV2(borrowed.automation)) as DomainCard['automation'];
  for (const spell of borrowed.spells ?? []) spell.automation = rewrite(spell.automation, isV2(spell.automation)) as Spell['automation'];
  return borrowed;
}

export function clearBorrowedCard(c: CharacterSheet, card: DomainCard): void {
  const borrowed = card.borrowedCard;
  if (!borrowed) return;
  const prefix = `Copycat/${borrowed.card.name}`;
  const key = `card:${prefix}`;
  c.effects = c.effects.filter(effect => !effect.name.startsWith(`${prefix}: `)
    && !effect.source?.startsWith(prefix) && !effect.sourceKey?.startsWith(key) && !(effect.sourceKey && borrowedV2Key(card, effect.sourceKey)));
  for (const resource of Object.keys(c.resources ?? {})) if (resource.startsWith(`${prefix}/`)) delete c.resources![resource];
  for (const usage of Object.keys(c.usage)) if (usage === key || usage.startsWith(`${key}/`) || usage.startsWith(`${key}:`)) delete c.usage[usage];
  // Task J3: a v2 borrowed card's saved state (counters, state, entities) goes with it, so the next card starts fresh.
  if (c.automationState) for (const sourceKey of Object.keys(c.automationState.sources)) if (borrowedV2Key(card, sourceKey)) delete c.automationState.sources[sourceKey];
  delete card.borrowedCard;
}

export function uniqueCopycatCandidates(candidates: CopycatCandidate[], actorId: string): CopycatCandidate[] {
  const cards = new Map<string, CopycatCandidate>();
  for (const candidate of candidates) {
    if (candidate.actorId === actorId || candidate.card.name === 'Copycat'
        || !Number.isInteger(candidate.card.level) || candidate.card.level < 1 || candidate.card.level > 8) continue;
    if (!cards.has(candidate.card.name)) cards.set(candidate.card.name, candidate);
  }
  return [...cards.values()].sort((a, b) => a.card.level - b.card.level || a.card.name.localeCompare(b.card.name));
}

export async function fetchCopycatCandidates(actorId: string): Promise<CopycatCandidate[]> {
  const response = await hostFetch(`/api/copycat/${encodeURIComponent(actorId)}`, { credentials: 'same-origin' });
  const body = await response.json();
  if (!response.ok) throw new Error(body.error ?? 'Could not load Copycat cards.');
  return uniqueCopycatCandidates(body.cards ?? [], actorId);
}
