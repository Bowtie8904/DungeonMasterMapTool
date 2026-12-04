import { hostFetch } from '../api';
import { currentSession } from '../core/session';
import type { CharacterSheet, DomainCard, Spell } from './data';

export interface CopycatCandidate {
  actorId: string;
  actorName: string;
  card: DomainCard;
}

export const copycatCost = (level: number): number => Math.ceil(level / 2);

/** Whether the actor's automation may run: not when the DM disabled it (`SheetSession.disabledActors`). */
export function actorAutomationAvailable(id?: string): boolean { return !id || !currentSession().disabledActors.has(id); }
/** Whether a borrowed card's source actor is enabled, so the card still works. */
export function copiedCardAvailable(card: DomainCard): boolean {
  return !!card.borrowedCard && !currentSession().disabledActors.has(card.borrowedCard.sourceActorId);
}

/**
 * Whether a card borrows other cards (Copycat): its automation has a `borrowCard` step, which the validator allows only
 * directly in an action rule. Only such a card keeps a `borrowedCard`.
 */
export function borrowsCards(card: Pick<DomainCard, 'automation'>): boolean {
  return !!card.automation?.rules?.some(rule => rule.trigger?.type === 'action' && rule.steps?.some(step => step.type === 'borrowCard'));
}

/** Borrowed cards contribute rules, but never occupy a slot or count toward Touched. */
export function activeCards(c: CharacterSheet): DomainCard[] {
  return c.loadout.flatMap(card => card.borrowedCard && copiedCardAvailable(card)
    ? [card, card.borrowedCard.card] : [card]);
}

export function activeCardSources(c: CharacterSheet): Array<{ key: string; name: string; auto?: DomainCard['automation'] }> {
  return c.loadout.flatMap(card => {
    const sources = [{ key: `card:${card.name}`, name: card.name, auto: card.automation },
      ...(card.spells ?? []).map(spell => ({ key: `card:${card.name}/${spell.name}`, name: spell.name, auto: spell.automation }))];
    if (card.borrowedCard && copiedCardAvailable(card)) {
      const borrowed = card.borrowedCard.card;
      sources.push({ key: `card:Copycat/${borrowed.name}`, name: borrowed.name, auto: borrowed.automation },
        ...(borrowed.spells ?? []).map(spell => ({ key: `card:Copycat/${borrowed.name}/${spell.name}`, name: spell.name, auto: spell.automation })));
    }
    return sources;
  });
}

/**
 * An effect's `group` is an ID, so its borrowed-card namespace cannot contain a "/": it becomes
 * `Copycat_<card>_<group>` (characters other than letters, digits, "_" and "-" replaced by "_", at most 128), as the host's
 * `CopycatCards.borrowedGroup`. Only the effect's own field is rewritten.
 */
export const borrowedGroup = (prefix: string, group: string): string => `${prefix}_${group}`.replace(/[^A-Za-z0-9_-]/g, '_').slice(0, 128);

/** Whether `key` is the v2 source key of the Copycat row `copycat`'s borrowed card or of one of its spells. */
export const isBorrowedCardKey = (copycat: DomainCard, key: string): boolean =>
  !!copycat.instanceId && (key === `${copycat.instanceId}/borrowed` || key.startsWith(`${copycat.instanceId}/borrowed/`));

/**
 * Keep the borrowed card's effects, roll tags and v2 effect groups separate from owned cards. Its resources and pools need no
 * renaming: a v2 borrowed source runs scoped by its `poolScope` (dispatch.ts).
 */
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
  const discover = (value: unknown): void => {
    if (Array.isArray(value)) { value.forEach(discover); return; }
    if (!value || typeof value !== 'object') return;
    const obj = value as Record<string, unknown>;
    if (obj.effect && typeof obj.effect === 'object') {
      const effect = obj.effect as { name?: string };
      if (effect.name) replacements.set(effect.name, `${prefix}: ${effect.name}`);
    }
    Object.values(obj).forEach(discover);
  };
  discover(borrowed.automation);
  borrowed.spells?.forEach(spell => discover(spell.automation));
  const rewrite = (value: unknown): unknown => {
    if (typeof value === 'string') {
      // A roll selector (`source:<selector>`) names the source tag.
      if (value.startsWith('source:')) return `source:${rewrite(value.slice('source:'.length)) as string}`;
      for (const [from, to] of replacements) if (from.startsWith('card:')) {
        for (const kind of ['featureAction', 'option']) if (value.startsWith(`${kind}:${from}:`))
          return value.replace(`${kind}:${from}:`, `${kind}:${to}:`);
      }
      return replacements.get(value) ?? value;
    }
    if (Array.isArray(value)) return value.map(rewrite);
    if (value && typeof value === 'object') {
      const out = Object.fromEntries(Object.entries(value).map(([key, entry]) => [replacements.get(key) ?? key, rewrite(entry)])) as Record<string, unknown>;
      const effect = (value as { effect?: unknown }).effect;
      if (typeof effect === 'object' && effect !== null && typeof (effect as { group?: unknown }).group === 'string'
          && typeof out.effect === 'object' && out.effect !== null)
        (out.effect as { group: string }).group = borrowedGroup(prefix, (effect as { group: string }).group);
      return out;
    }
    return value;
  };
  borrowed.automation = rewrite(borrowed.automation) as DomainCard['automation'];
  for (const spell of borrowed.spells ?? []) spell.automation = rewrite(spell.automation) as Spell['automation'];
  return borrowed;
}

export function clearBorrowedCard(c: CharacterSheet, card: DomainCard): void {
  const borrowed = card.borrowedCard;
  if (!borrowed) return;
  const prefix = `Copycat/${borrowed.card.name}`;
  const key = `card:${prefix}`;
  c.effects = c.effects.filter(effect => !effect.name.startsWith(`${prefix}: `)
    && !effect.source?.startsWith(prefix) && !effect.sourceKey?.startsWith(key) && !(effect.sourceKey && isBorrowedCardKey(card, effect.sourceKey)));
  for (const resource of Object.keys(c.resources ?? {})) if (resource.startsWith(`${prefix}/`)) delete c.resources![resource];
  for (const usage of Object.keys(c.usage)) if (usage === key || usage.startsWith(`${key}/`) || usage.startsWith(`${key}:`)) delete c.usage[usage];
  // A borrowed card's saved state (counters, state, entities) goes with it, so the next card starts fresh.
  if (c.automationState) for (const sourceKey of Object.keys(c.automationState.sources)) if (isBorrowedCardKey(card, sourceKey)) delete c.automationState.sources[sourceKey];
  delete card.borrowedCard;
}

/**
 * The cards another character can lend, each once, by ascending level: printed level 1 to `maxLevel` (the `borrowCard`
 * step's), never a card that borrows cards itself.
 */
export function uniqueCopycatCandidates(candidates: CopycatCandidate[], actorId: string, maxLevel: number): CopycatCandidate[] {
  const cards = new Map<string, CopycatCandidate>();
  for (const candidate of candidates) {
    if (candidate.actorId === actorId || borrowsCards(candidate.card)
        || !Number.isInteger(candidate.card.level) || candidate.card.level < 1 || candidate.card.level > maxLevel) continue;
    if (!cards.has(candidate.card.name)) cards.set(candidate.card.name, candidate);
  }
  return [...cards.values()].sort((a, b) => a.card.level - b.card.level || a.card.name.localeCompare(b.card.name));
}

export async function fetchCopycatCandidates(actorId: string, maxLevel: number): Promise<CopycatCandidate[]> {
  const response = await hostFetch(`/api/copycat/${encodeURIComponent(actorId)}`, { credentials: 'same-origin' });
  const body = await response.json();
  if (!response.ok) throw new Error(body.error ?? 'Could not load Copycat cards.');
  return uniqueCopycatCandidates(body.cards ?? [], actorId, maxLevel);
}
