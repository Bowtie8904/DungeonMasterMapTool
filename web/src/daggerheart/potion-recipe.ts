// Brewing potions (docs/ONLINE_PLAY.md "Brewing potions"): the recipe of a brewed potion (the dialog: potion-dialog.ts). The rules mirror the host's PotionRecipe, which builds the finished potion: each Heal clears 2 Hit Points, each
// Soothe 2 Stress, each Empower gives +2 to the next damage roll and each Enhance +1 to the next action or reaction roll; every
// Bolster doubles them again; any Invert makes them harmful. The countdown is half the ingredients rounded up (contact or gas:
// doubled before rounding), the Difficulty 10 plus the ingredients. Both draw the description from the same shared texts.
import { sharedJoin, sharedText } from './text-catalog';

export const POTION_KINDS = ['heal', 'soothe', 'empower', 'enhance', 'bolster', 'invert'] as const;
export type PotionKind = typeof POTION_KINDS[number];
export const POTION_DELIVERIES = ['ingest', 'contact', 'gas'] as const;
export type PotionDelivery = typeof POTION_DELIVERIES[number];

/** A potion's ingredients by kind and how it is delivered (host `PotionRecipe`). */
export interface PotionRecipe { counts: Partial<Record<PotionKind, number>>; delivery: PotionDelivery }
/** A brew pick of the rest: the potion's name and recipe. */
export interface PotionBrew { name: string; recipe: PotionRecipe }
/** A potion being brewed (map state `potionProjects`), tracked by the countdown `countdownId`. */
export interface PotionProject { countdownId: string; actorId: string; name: string; recipe: PotionRecipe; difficulty: number; kit: string }
/** The source tag of a roll that works on its character's potion in progress (host `PotionService.ROLL_TAG`). */
export const POTION_ROLL_TAG = 'potionProject';

/** The host's answer for a potion name: a problem that refuses it, or the existing potion of that name with the same effects. */
export interface PotionCheck { problem?: string; match?: string }

const count = (recipe: PotionRecipe, kind: PotionKind): number => recipe.counts[kind] ?? 0;

export function potionIngredients(recipe: PotionRecipe): number {
  return POTION_KINDS.reduce((sum, kind) => sum + count(recipe, kind), 0);
}

/** Half the ingredients rounded up; contact or gas doubles the half before rounding. */
export function potionCountdown(recipe: PotionRecipe): number {
  return Math.ceil(potionIngredients(recipe) / 2 * (recipe.delivery === 'ingest' ? 1 : 2));
}

export function potionDifficulty(recipe: PotionRecipe): number {
  return 10 + potionIngredients(recipe);
}

/** Whether it does anything: Bolster and Invert only change the other ingredients. */
export function potionHasEffect(recipe: PotionRecipe): boolean {
  return count(recipe, 'heal') + count(recipe, 'soothe') + count(recipe, 'empower') + count(recipe, 'enhance') > 0;
}

/** The ingredients as the reports name them: "Heal ×2, Bolster". */
export function potionRecipeText(recipe: PotionRecipe): string {
  return POTION_KINDS.filter(kind => count(recipe, kind) > 0).map(kind => {
    const name = sharedText(`potion.kind.${kind}`);
    return count(recipe, kind) === 1 ? name : sharedText('potion.recipe.count', { kind: name, count: count(recipe, kind) });
  }).join(sharedJoin('potion.recipeJoin'));
}

/** What the potion does (host `PotionRecipe.description`). */
export function potionDescription(recipe: PotionRecipe): string {
  const multiplier = 2 ** count(recipe, 'bolster');
  const harm = count(recipe, 'invert') > 0 ? '.harmful.' : '.';
  const person = recipe.delivery === 'ingest' ? 'self' : 'other';
  const amounts: Array<[string, number]> = [['heal', 2 * count(recipe, 'heal') * multiplier], ['soothe', 2 * count(recipe, 'soothe') * multiplier],
    ['empower', 2 * count(recipe, 'empower') * multiplier], ['enhance', count(recipe, 'enhance') * multiplier]];
  const clauses = amounts.filter(([, amount]) => amount > 0).map(([kind, amount]) => sharedText(`potion.clause.${kind}${harm}${person}`, { amount }));
  const effects = clauses.length < 2 ? clauses.join('')
    : clauses.slice(0, -1).join(sharedJoin('potion.effectsJoin')) + sharedJoin('potion.effectsLastJoin') + clauses[clauses.length - 1];
  return sharedText(`potion.lead.${recipe.delivery}`, { effects });
}

/**
 * The name of a potion the player has not named: its ingredients as chosen, "2 Heal Soothe 2 Bolster Potion" (empty without
 * ingredients). Like any name, it stands for one set of effects.
 */
export function potionAutoName(recipe: PotionRecipe): string {
  const parts = POTION_KINDS.filter(kind => count(recipe, kind) > 0).map(kind => {
    const name = sharedText(`potion.kind.${kind}`);
    return count(recipe, kind) === 1 ? name : sharedText('potion.autoName.count', { count: count(recipe, kind), kind: name });
  });
  return parts.length ? sharedText('potion.autoName', { ingredients: parts.join(sharedJoin('potion.autoNameJoin')) }) : '';
}
