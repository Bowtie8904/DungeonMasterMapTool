// The user-visible texts the runtime generates for a source, per surface: sheet action buttons with their costs and blockers,
// limited-use counters, resource labels, effect counters, before-roll option and after-roll trigger labels, chat buttons and
// costs, and the labels of the other labeled rules (claims, mitigation, rest choices). One test card holds a rule per surface
// (`test-runtime-texts-card`); the expected texts are built from the texts in use (the test texts, whose wording is the key and
// its placeholders), so each case checks which key the runtime picks, how it fills the placeholders, picks a plural form and joins.
// The wording itself is the texts file's business, never this test's.

import { describe, expect, it } from 'vitest';
import { testEntry } from '../test-support/test-catalogs';
import { emptyCharacter, type CharacterSheet } from '../daggerheart/data';
import { sheetContext } from '../daggerheart/automation/dispatch';
import { sharedJoin, sharedPlural, sharedText } from '../daggerheart/text-catalog';
import type { RuntimeSource } from './runtime';
import type { Automation, Rule } from './schema';
import { rollEventContext, rollEventData } from './roll-event';
import { costText, ruleChatButtonText, ruleCost, sourceView } from '../daggerheart/automation/surfaces';
import { installFakeDom } from '../test-support/fake-dom';
import { isRollRewardRule } from './validate';

type Entry = { name: string; automation: Automation };
const CARD = (): Entry => testEntry<Entry>('domain-cards', 'test-runtime-texts-card');

/**
 * Rules whose label no surface shows (a watch rule and the automatic events the sheet applies itself). Every rule that runs has a
 * label, as the name of its run; the surfaces list the labels players see.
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

function character(setup: (c: CharacterSheet) => void = () => undefined): CharacterSheet {
  const c = emptyCharacter('Reader');
  c.mancer = { done: true };
  c.hope.on = c.hope.slots;
  setup(c);
  return c;
}

/** What a player sees of the card: its sheet row (sourceView) and the labels of its other rules. */
async function texts(c: CharacterSheet, automation = CARD().automation): Promise<Record<string, unknown>> {
  const name = CARD().name;
  const source: RuntimeSource = { key: 'card', kind: 'card', id: name, name, category: 'domain-cards', automation };
  const ctx = sheetContext(c, { sources: [source] });
  const labels = { actor: c.name };
  const out: Record<string, unknown> = {};
  const view = await sourceView(ctx, source, labels);
  for (const action of view.actions) out[`action:${action.rule.id}`] = action.blocker ? { button: action.text, blocker: action.blocker } : action.text;
  for (const resource of view.resources) out[`resource:${resource.id}`] = resource.label;
  for (const counter of view.counters) out[`counter:${counter.id}`] = counter.text;
  for (const counter of view.effectCounters) out[`effectCounter:${counter.label}`] = counter.text;
  for (const rule of automation.rules) {
    const trigger = rule.trigger;
    if (trigger.type === 'roll') {
      const kind = trigger.phase === 'before' ? 'option' : 'trigger';
      // A roll reward bonus is no chat button: it folds into the reward claim, so it has no texts.chatButton.
      out[`${kind}:${rule.id}`] = { label: rule.label ?? source.name, ...kind === 'trigger' && { button: isRollRewardRule(rule)
        ? rule.label ?? source.name : ruleChatButtonText(source, rule, labels) },
        cost: await cost(ctx, source, rule, { roll: kind === 'option' ? BEFORE : AFTER }) };
    } else if (trigger.type !== 'action' && trigger.type !== 'passive' && rule.label && !UNSHOWN_LABEL(trigger))
      out[`${trigger.type}:${rule.id}`] = { label: rule.label, cost: await cost(ctx, source, rule) };
  }
  return out;
}

/** "n <track>" with the track's plural form for n, as a cost part. */
const trackPart = (track: string, amount: number) => sharedText('cost.part', { amount, resource: sharedPlural(`track.${track}`, amount) });
const resourcePart = (amount: number) => sharedText('cost.part', { amount, resource: 'Test Texts Tokens' });
const withCost = (text: string, cost: string) => sharedText('cost.withCost', { text, cost });

describe('runtime texts per surface', () => {
  it('fills the placeholders, plural forms and joins of every surface', async () => {
    installFakeDom();
    expect(await texts(character())).toEqual({
      // A button with a cost of two parts: the cost parts joined, a track in its plural form, a resource by its label.
      'action:action-paid': withCost('Test Texts Paid Action', [trackPart('hope', 2), resourcePart(1)].join(sharedJoin('cost.join'))),
      // A cost the source cannot pay: the button keeps its cost, the blocker names the resource.
      'action:action-blocked': { button: withCost('Test Texts Blocked Action', resourcePart(3)),
        blocker: sharedText('blocked.notEnough', { resource: 'Test Texts Tokens' }) },
      // No cost: the plain button text.
      'action:action-free': 'Test Texts Free Action',
      'resource:tokens': 'Test Texts Tokens',
      'counter:source': sharedText('counter.text', { uses: 2, usesMax: 2, period: sharedText('period.longRest') }),
      'effectCounter:Test Texts Effect Counter': sharedText('effectCounter.inactive'),
      // A single Hope: the singular form.
      'option:option-before': { label: 'Test Texts Option', cost: trackPart('hope', 1) },
      // The chat button fills the rule's own placeholders ({actor}).
      'trigger:trigger-after': { label: 'Test Texts Trigger', button: 'Test Texts Trigger for Reader', cost: trackPart('hope', 3) },
      'claim:claim-share': { label: 'Test Texts Claim', cost: trackPart('hope', 1) },
    });
  });

  it('words the blockers of a used-up counter and of a track that cannot pay', async () => {
    installFakeDom();
    const button = withCost('Test Texts Paid Action', [trackPart('hope', 2), resourcePart(1)].join(sharedJoin('cost.join')));
    const used = await texts(character(c => {
      c.automationState = { version: 1, sources: { card: { source: { kind: 'card', name: CARD().name },
        counters: { source: { used: 2, per: 'longRest' } } } } };
    }));
    expect(used['counter:source']).toBe(sharedText('counter.text', { uses: 0, usesMax: 2, period: sharedText('period.longRest') }));
    // The counter's refresh period picks the reason.
    expect(used['action:action-paid']).toEqual({ button, blocker: sharedText('blocked.noUses.longRest') });
    // 2 Hope to pay with 1 left: the track's own reason.
    const poor = await texts(character(c => { c.hope.on = 1; }));
    expect(poor['action:action-paid']).toEqual({ button, blocker: sharedText('blocked.notEnoughHope') });
  });
});
