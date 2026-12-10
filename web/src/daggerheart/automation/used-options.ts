// The used-option record a roll carries to its chat card (`RollMessage.usedOptions`): an option's shown name, what its
// run cost the roller, and its source for the hover preview.
import type { Operation, RuntimeContext, RuntimeSource } from '../../automation/runtime';
import type { RollSource, UsedRollOption, UsedRollOptionCost } from '../../protocol';
import { poolLabel, poolOf, samePool, type PoolId } from './surfaces';

/**
 * A resource label without the name of the source that owns it ("Fane of the Wilds tokens" of Fane of the Wilds is "tokens"),
 * since the card's row already names the source; the whole label when nothing would remain.
 */
export function shortResourceLabel(label: string, sourceName: string): string {
  const trimmed = label.trim();
  if (!sourceName || !trimmed.toLowerCase().startsWith(`${sourceName.toLowerCase()} `)) return trimmed;
  return trimmed.slice(sourceName.length).trim() || trimmed;
}

/**
 * What an option's run cost the roller (`ctx.actor`): its spends merged per pool (Hope, Stress and Armor Slots as their own
 * kinds, other resources by their label), then the consumables it used up with what is left. Changes to other characters and
 * spends of other tracks are not costs of the option.
 */
export function usedOptionCosts(ctx: RuntimeContext, source: RuntimeSource, operations: readonly Operation[]): UsedRollOptionCost[] {
  const spends: { pool: PoolId; amount: number }[] = [];
  const items: UsedRollOptionCost[] = [];
  for (const op of operations) {
    if (op.type === 'consumeItem' && typeof op.amount === 'number' && typeof op.after === 'number' && op.amount > 0) {
      items.push({ kind: 'item', amount: op.amount, left: Math.max(0, op.after) });
      continue;
    }
    if (op.type !== 'spend' || typeof op.amount !== 'number' || op.amount <= 0) continue;
    const pool = poolOf(op.resource);
    if (!pool || pool.actor !== ctx.actor) continue;
    if ('track' in pool && pool.track !== 'hope' && pool.track !== 'stress' && pool.track !== 'armor') continue;
    const existing = spends.find(part => samePool(part.pool, pool));
    if (existing) existing.amount += op.amount;
    else spends.push({ pool, amount: op.amount });
  }
  const costs = spends.map(({ pool, amount }): UsedRollOptionCost => 'track' in pool
    ? { kind: pool.track as 'hope' | 'stress' | 'armor', amount }
    : { kind: 'resource', amount, label: shortResourceLabel(poolLabel(ctx, pool, amount), source.name) });
  return [...costs, ...items];
}

/** A used option: its name, its costs when it had any, and its source. */
export function usedOption(name: string, costs: readonly UsedRollOptionCost[], rollSource?: RollSource): UsedRollOption {
  return { name, ...costs.length && { costs: [...costs] }, ...rollSource && { rollSource } };
}
