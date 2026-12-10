// The core dialogs a sheet opens from several places (header buttons, actions, chat): death moves, Help an Ally and
// incoming damage.
import { openDeathDialog } from '../death-view';
import { sharedText } from '../text-catalog';
import { openHelpAlly, type HelpChoice } from '../help-ally';
import { openDamageDialog } from '../damage-view';
import { openTagTeam } from '../tag-team';
import { sheetSources } from '../automation/dispatch';
import { runHelpAlly, helpChoices, largestHelpDie } from './sheet-actions';
import type { SheetCore } from './options';
import type { DamageType } from '../damage';

export class SheetDialogs {
  constructor(private readonly sheet: SheetCore) {}

  /** The death-move dialog, with the move `initial` chosen (a death-move action). */
  death(initial?: string): void {
    const { c, opts } = this.sheet;
    openDeathDialog(document.body, c, async (move, extras) => {
      if (!opts.onDeathMove) throw new Error(sharedText('sheet.notConnected.deathMove'));
      await opts.onDeathMove(move, extras);
    }, opts.onDeathOptions, initial);
  }

  /**
   * The core Help an Ally dialog. It also lists the sheet's help rules and reads its helper dice, loaded before it opens
   * (the sheet's own state, no host request); a help commits through the commit path with the chosen ally.
   */
  help(choice?: Pick<HelpChoice, 'source' | 'rule'>, host: HTMLElement = this.sheet.root): Promise<void> {
    const { c, opts, v2 } = this.sheet;
    const open = (choices: HelpChoice[], die: number) => openHelpAlly(host, c, () => opts.restActors?.() ?? [], async (target, help) => {
      if (!opts.onHelpAlly) throw new Error(sharedText('sheet.notConnected.helpAlly'));
      await opts.onHelpAlly(target, help);
    }, choice, { choices, die, send: async (target, selected) => {
      const message = await runHelpAlly(c, v2, selected, target);
      if (message) throw new Error(message);
      this.sheet.render();
    } }, opts.identities);
    // A sheet without automation sources opens the dialog at once.
    if (!sheetSources(c).sources.length) { open([], 0); return Promise.resolve(); }
    return Promise.all([helpChoices(c, v2), largestHelpDie(c, v2)]).then(([choices, die]) => open(choices, die));
  }

  /** The Tag Team Roll dialog; it loads the host's options itself and shows their problems in its error line. */
  tagTeam(): void {
    const { opts, root } = this.sheet;
    const tagTeam = opts.tagTeam;
    if (!tagTeam) return;
    openTagTeam(root, { load: () => tagTeam.options(), start: (way, partners) => tagTeam.start(way, partners),
      actors: () => opts.restActors?.() ?? [], busy: () => tagTeam.busy(), ...opts.identities && { identities: opts.identities } });
  }

  /** The incoming-damage dialog, attached to `host` (the sheet, or the page body for a minimised sheet). */
  damage(host: HTMLElement = this.sheet.root, initial?: { damage: number; type: DamageType; direct?: true }): void {
    const { c, opts } = this.sheet;
    openDamageDialog(host, c, (summary, severity, incomingDamage) => {
      opts.onLog?.(summary, undefined, undefined, incomingDamage);
      opts.onChange?.();
      this.sheet.render();
      if (severity >= 3 && opts.onDamageTaken) {
        void opts.onDamageTaken(severity).catch((e: Error) => opts.onLog?.(sharedText('sheet.error.damageLinkedEffects', { problem: e.message })));
      }
    }, initial, opts.onIncomingDamage, (label, value) => opts.onLog?.(sharedText(value === 8 ? 'sheet.wardDie.destroyed' : 'sheet.wardDie.report', { label, value })));
  }
}
