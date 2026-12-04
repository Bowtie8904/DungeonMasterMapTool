// The automation rows of the sheet's sources (their v2 actions, resources and state) and what the cards read from a
// source's v2 presentation.
import { el } from '../../core/dom';
import { isAutomation } from '../../automation-v2/schema';
import { UNSUPPORTED_AUTOMATION, unsupportedAutomation } from '../../automation-v2/catalog';
import { sheetSources } from '../../automation-v2/dispatch';
import { v2SourceRow } from './sheet-actions';
import type { Automation } from '../../automation-v2/schema';
import type { SheetCtx } from './context';

/** Whether the v2 source with this automation hides the prose controls of its card (`presentation.hideProseControls`). */
export function v2HidesProse(ctx: SheetCtx, automation: unknown): boolean {
  return sheetSources(ctx.c).sources.some(source =>
    source.automation === automation && source.automation.presentation?.hideProseControls === true);
}

/** The Spellcast Difficulty a v2 source's presentation names for its card's Spellcast roll. */
export function spellcastDifficulty(ctx: SheetCtx, automation: Automation | undefined): number | undefined {
  return isAutomation(automation)
    ? sheetSources(ctx.c).sources.find(source => source.automation === automation)?.automation.presentation?.spellcastDifficulty
    : undefined;
}

/** Re-evaluates the rendered automation rows after a resource changes, without rebuilding the sheet. */
export function refreshActions(ctx: SheetCtx): void {
  ctx.state.actionRefreshers.forEach((fn) => fn());
}

/**
 * The automation row of a source: its actions, resources and state (surfaces). A source whose automation is not a v2 block
 * offers nothing and says so on the sheet.
 */
export function actionRow(ctx: SheetCtx, _key: string, a: Automation | undefined, label: string): HTMLElement | null {
  const { c } = ctx;
  if (isAutomation(a))
    return v2SourceRow(c, ctx.v2, { automation: a, label, register: refresh => ctx.state.actionRefreshers.push(refresh), onAdjusted: () => ctx.render(false) })?.element ?? null;
  return a !== undefined && unsupportedAutomation(a) ? el('div', { class: 'error' }, `${label}: ${UNSUPPORTED_AUTOMATION}`) : null;
}
