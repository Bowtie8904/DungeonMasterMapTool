// Golden of the user-visible texts the v2 runtime generates for every maintained catalog entry (the v2 replacement of
// the retired v1 `texts-golden`): sheet action buttons with their costs and blockers, limited-use counters, resource labels,
// before-roll option and after-roll trigger labels, chat buttons and costs, and the labels of the other labeled rules (damage
// mitigation, rest choices, claims). The snapshot is generated from the current runtime; a change to it is a visible change of
// what players see, so review it and update the snapshot (`npx vitest run -u <this file>`) only when the change is intended.

import { describe, expect, it } from 'vitest';
import { liveCatalogText, catalogFiles } from '../test-support/catalog-fixtures';
import { emptyCharacter } from '../daggerheart/data';
import { sheetContext } from '../daggerheart/automation/dispatch';
import type { RuntimeSource } from './runtime';
import type { Automation, Rule } from './schema';
import { rollEventContext, rollEventData } from './roll-event';
import { costText, ruleChatButtonText, ruleCost, sourceView } from '../daggerheart/automation/surfaces';
import { installFakeDom } from '../test-support/fake-dom';
import { isRollRewardRule } from './validate';

const files = catalogFiles();

const KIND: Record<string, RuntimeSource['kind']> = {
  classes: 'feature', ancestries: 'heritage', communities: 'heritage', transformations: 'feature', 'domain-cards': 'card',
  weapons: 'weapon', armor: 'armor', items: 'item', consumables: 'item',
};

interface Owner { path: string; name: string; automation: Automation; spell: boolean }

/** Every v2 automation source of an entry: its own, its features' and its spells', depth first (the loader's order). */
function sourcesOf(entry: Record<string, unknown>, path: string, out: Owner[] = [], spell = false): Owner[] {
  const automation = entry.automation as Automation | undefined;
  if (automation && typeof automation === 'object' && Array.isArray(automation.rules))
    out.push({ path, name: String(entry.name ?? ''), automation, spell });
  for (const key of ['features', 'spells'] as const) {
    const children = entry[key];
    if (Array.isArray(children)) children.forEach((child, i) => {
      if (child && typeof child === 'object') sourcesOf(child as Record<string, unknown>, `${path}/${key}/${i}`, out, key === 'spells');
    });
  }
  return out;
}

/**
 * Rules whose label no surface of this golden shows (a watch rule and the automatic events the sheet applies itself). Every
 * rule that runs has a label since, as the name of its run; the golden keeps listing the labels players see on these surfaces.
 */
const UNSHOWN_LABEL = (trigger: Rule['trigger']) => trigger.type === 'watch' || trigger.type === 'event'
  && ['armor.cleared', 'damage.after', 'effect.expired', 'entities.summoned'].includes(trigger.event);

/** A neutral before-roll context (an action attack roll) and its posted roll (15 with Hope against 12), for roll rules' costs. */
const BEFORE = rollEventContext({ kind: 'action', tags: ['action', 'attack'] });
const AFTER = rollEventData(BEFORE, { total: 15, duality: { hope: 9, fear: 6 }, difficulty: 12 });

async function cost(ctx: ReturnType<typeof sheetContext>, source: RuntimeSource, rule: Rule, event?: Record<string, unknown>): Promise<string> {
  // A cost that reads more of its event than this neutral roll (a damage event, a claim) is shown as such, not guessed.
  try { return costText(await ruleCost(ctx, source, rule, event)); } catch { return '(depends on the triggering event)'; }
}

/** What a player sees of one source: its sheet row (sourceView) and the labels of its other rules. */
async function texts(category: string, owner: Owner): Promise<Record<string, unknown>> {
  const c = emptyCharacter('Golden');
  c.mancer = { done: true };
  c.hope.on = c.hope.slots;
  const source: RuntimeSource = { key: 'golden', kind: owner.spell ? 'spell' : KIND[category] ?? 'feature', id: owner.name, name: owner.name,
    category, automation: owner.automation, inventory: category === 'items' || category === 'consumables' };
  const ctx = sheetContext(c, { sources: [source] });
  const labels = { actor: c.name };
  const out: Record<string, unknown> = {};
  try {
    const view = await sourceView(ctx, source, labels);
    for (const action of view.actions) out[`action:${action.rule.id}`] = action.blocker ? { button: action.text, blocker: action.blocker } : action.text;
    for (const resource of view.resources) out[`resource:${resource.id}`] = resource.label;
    for (const counter of view.counters) out[`counter:${counter.id}`] = counter.text;
    for (const counter of view.effectCounters) out[`effectCounter:${counter.label}`] = counter.text;
  } catch (error) {
    out.view = `error: ${(error as Error).message}`;
  }
  for (const rule of owner.automation.rules) {
    const trigger = rule.trigger;
    if (trigger.type === 'roll') {
      const kind = trigger.phase === 'before' ? 'option' : 'trigger';
      // A roll reward bonus is no chat button: it folds into the reward claim, so it has no texts.chatButton;
      // the golden keeps the line it always listed for it.
      out[`${kind}:${rule.id}`] = { label: rule.label ?? source.name, ...kind === 'trigger' && { button: isRollRewardRule(rule)
        ? rule.label ?? source.name : ruleChatButtonText(source, rule, labels) },
        cost: await cost(ctx, source, rule, { roll: kind === 'option' ? BEFORE : AFTER }) };
    } else if (trigger.type !== 'action' && trigger.type !== 'passive' && rule.label && !UNSHOWN_LABEL(trigger))
      out[`${trigger.type}:${rule.id}`] = { label: rule.label, cost: await cost(ctx, source, rule) };
  }
  return out;
}

describe('golden v2 texts', () => {
  it('keeps the labels and costs players see unchanged for every maintained entry', async () => {
    installFakeDom();
    const result: Record<string, unknown> = {};
    for (const file of files) {
      const catalog = JSON.parse(liveCatalogText(file)) as { category?: string; entries?: Array<Record<string, unknown>> };
      const category = catalog.category ?? file.slice(0, -5);
      for (const [i, entry] of (catalog.entries ?? []).entries())
        for (const owner of sourcesOf(entry, `/entries/${i}`)) {
          const shown = await texts(category, owner);
          if (Object.keys(shown).length) result[`${file} ${String(entry.id ?? i)}${owner.path.replace(/^\/entries\/\d+/, '')} (${owner.name})`] = shown;
        }
    }
    expect(Object.keys(result).length).toBeGreaterThan(500);
    await expect(`${JSON.stringify(result, null, 1)}\n`).toMatchFileSnapshot('__snapshots__/runtime-texts-golden.json');
    // Walks every maintained entry; takes ~5 s under full-suite load, above vitest's 5 s default.
  }, 30_000);
});
