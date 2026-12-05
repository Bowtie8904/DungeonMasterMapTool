// The dice pools a source shows on the sheet (`presentation.dicePools`): each die with its face and its actions.
import { el, setDisabledReason } from '../../core/dom';
import { sharedText } from '../text-catalog';
import { inlineMessage } from '../automation/widgets';
import { runSourceAction } from './sheet-actions';
import { dicePoolLayout, dicePoolViews, hasDicePools, type PoolView } from '../dice-pool-views';
import type { Automation } from '../../automation/schema';
import type { SheetCtx } from './context';

/**
 * The boxes of a source's dice pools (`presentation.dicePools`): each die shows its face and the die
 * effect's own sheet actions as its buttons (`texts.button`, titled by the description), committed like any action.
 */
export function dicePoolBoxes(ctx: SheetCtx, automation: unknown): { label: string; box: HTMLElement }[] {
  const { c, opts } = ctx;
  if (!hasDicePools(automation)) return [];
  const pools = (automation as Automation & { presentation: { dicePools: { label: string }[] } }).presentation.dicePools;
  // The dice are drawn at once from the sheet (their controls disabled until their blockers are read), so a re-render never shows
  // an empty box; the blockers then fill only a box that is still the current one (a later render replaced any other).
  const layout = dicePoolLayout(c, automation);
  const boxes = pools.map((pool, i) => el('div', { class: 'dh-dice-pool', ariaLabel: pool.label }, ...poolDiceElements(ctx, layout[i])));
  const effects = c.effects;
  const current = (box: HTMLElement) => box.isConnected && c.effects === effects;
  void dicePoolViews(c, automation, opts.gmFear?.() ?? 0)
    .then(views => views.forEach((view, i) => { if (boxes[i] && current(boxes[i])) boxes[i].replaceChildren(...poolDiceElements(ctx, view)); }))
    .catch((error: Error) => boxes.forEach(box => { if (current(box)) box.replaceChildren(inlineMessage(sharedText('sheet.error.dice', { problem: error.message }))); }));
  return boxes.map((box, i) => ({ label: pools[i].label, box }));
}

export function poolDiceElements(ctx: SheetCtx, view: PoolView): HTMLElement[] {
  const { c, opts } = ctx;
  if (!view.dice.length) return [el('span', { class: 'muted' }, sharedText('sheet.dicePool.empty'))];
  return view.dice.map(die => el('span', { class: 'dh-pool-die' }, el('strong', {}, String(die.face)), ...die.actions.map(action => {
    const button = el('button', { type: 'button', class: `dh-die-action dh-die-${action.rule.id}`, ariaLabel: action.label }, action.text);
    setDisabledReason(button, action.blocker, action.title);
    if (action.pending || ctx.v2.readOnly?.() === true) button.disabled = true;
    button.addEventListener('click', async () => {
      if (button.disabled) return;
      button.disabled = true;
      try {
        const message = await runSourceAction(c, ctx.v2, { sourceKey: die.sourceKey, ruleId: action.rule.id, changed: action.label, rowLabel: view.label });
        if (message) opts.onLog?.(`${view.label}: ${message}`);
      } catch (error) {
        opts.onLog?.(sharedText('sheet.error.couldNotUse', { label: action.label, problem: (error as Error).message }));
      }
      ctx.render(false);
    });
    return button;
  })));
}
