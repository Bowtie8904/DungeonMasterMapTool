import { el } from '../core/dom';
import type { Actor } from '../protocol';
import type { AdvantageDie, CharacterSheet } from './data';
import type { V2ModifierPart } from './v2-sheet';
import type { RollRequest } from './view';
import { sharedText } from './text-catalog';

export interface HelpAllyRequest { die?: AdvantageDie; description?: string }
/** Task M2: a v1 help action is no longer offered; the type remains for the host callback's optional (always absent) choice. */
export interface HelpAllyChoice { key: string; name: string }

/**
 * Task K1: a v2 way to Help an Ally, an action rule with a `helpAlly` step of an active source (`v2HelpChoices`). `name` is the
 * source's name and `label` the rule's, as v1 lists a help action; `cost` is its cost text and `blocker` why it cannot run now.
 */
export interface V2HelpChoice { source: string; rule: string; name: string; label: string; cost: string; die: AdvantageDie;
  spellcastOnly: boolean; blocker?: string }

/** Task K1: the v2 side of the Help an Ally dialog: the sheet's v2 help rules, its v2 `helpDie` declarations and their commit. */
export interface V2Help {
  choices: readonly V2HelpChoice[];
  /** The largest helper die the sheet's active v2 sources declare (`helpDie`), or 0. */
  die: number;
  /** Runs and commits the v2 help rule for the ally; throws the message to show when the ally was not helped. */
  send: (targetActorId: string, choice: V2HelpChoice) => Promise<void>;
}

const isV2Choice = (choice: HelpAllyChoice | V2HelpChoice | undefined): choice is V2HelpChoice => !!choice && 'rule' in choice;

/**
 * The advantage die of help: the chosen v2 help's own die (d6 for the standard help), raised by (task K1) the largest die of the
 * v2 `helpDie` declarations, `v2Die` (`v2HelpDie`). The host computes the same die.
 */
export function helpAllyDie(_c: CharacterSheet, choice?: HelpAllyChoice | V2HelpChoice, v2Die = 0): AdvantageDie {
  const die = isV2Choice(choice) ? choice.die : 6;
  return Math.max(die, v2Die) as AdvantageDie;
}

/** The help effect a v2 helper die came from (task K1): its source key is the effect's `effect:<id>` key. */
const helpEffectName = (c: CharacterSheet, source: string) => c.effects.find(effect => `effect:${effect.id}` === source)?.name ?? 'Help an Ally';

/**
 * Task K1: adds the v2 helpers' dice of a roll's selected help options (`BeforeRollFold.helperDice`) to an action roll about to be
 * sent, as v1's host added them to its transactional help roll: each die is its own contribution, labelled with its help effect's
 * name, rolled when the roll has advantage (beside the roller's own advantage die when the roller asked for it), else listed as
 * consumed without a die. `advantagePool` names those contributions (and the help options' other contributions, `merged`, which a
 * repeat of the roll leaves out) and the help effects, so the host keeps only the highest advantage die and records the help.
 */
export function addHelperDice(c: CharacterSheet, request: RollRequest, dice: readonly { size: number; source: string }[], advantage: boolean,
  merged: readonly V2ModifierPart[]): void {
  const labels: string[] = [];
  const sourceKeys: string[] = [];
  for (const die of dice) {
    const label = helpEffectName(c, die.source).slice(0, 120);
    request.contributions = [...request.contributions ?? [], advantage
      ? { label, expression: `1d${die.size}`, notes: [{ label: 'Help an Ally', impact: 'Only the highest advantage die counts' }] }
      : { label, expression: '0', notes: [{ label: 'Help an Ally', impact: 'Advantage cancelled or declined; help consumed' }] }];
    if (advantage) request.expression += `+1d${die.size}`;
    if (!labels.includes(label)) labels.push(label);
    if (!sourceKeys.includes(die.source)) sourceKeys.push(die.source);
    for (const part of merged)
      if (part.source.key === die.source && !labels.includes(part.contribution.label)) labels.push(part.contribution.label);
  }
  request.advantagePool = { labels, sourceKeys };
}

export function openHelpAlly(host: HTMLElement, c: CharacterSheet, actors: () => Actor[],
  send: (targetActorId: string, help: HelpAllyRequest, choice?: HelpAllyChoice) => Promise<void>,
  initial?: HelpAllyChoice | Pick<V2HelpChoice, 'source' | 'rule'>, v2?: V2Help): void {
  const dialog = el('dialog', { class: 'dh dh-rolldlg', ariaLabel: sharedText('help.dialog.title') });
  const choices: V2HelpChoice[] = [...v2?.choices ?? []];
  // Task TX2c: the dialog's game texts are shared texts (help.*).
  const optionText = (choice: V2HelpChoice) => choice.cost ? sharedText('help.choice', { name: choice.name, label: choice.label, cost: choice.cost })
    : sharedText('help.choiceFree', { name: choice.name, label: choice.label });
  const mode = el('select', { class: 'dh-help-feature', ariaLabel: sharedText('help.dialog.featureAria') }, el('option', { value: '' }, sharedText('help.standardOption')),
    ...choices.map((choice, i) => el('option', { value: String(i) }, optionText(choice))));
  if (initial && 'rule' in initial) mode.value = String(choices.findIndex(choice => choice.source === initial.source && choice.rule === initial.rule));
  const target = el('select', { ariaLabel: sharedText('help.dialog.allyAria'), required: true }, el('option', { value: '' }, sharedText('help.dialog.chooseAlly')),
    ...actors().map(actor => el('option', { value: actor.id }, actor.name)));
  const guidance = el('p', { class: 'muted' });
  const error = el('div', { class: 'error', role: 'alert' });
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const go = el('button', { type: 'button', class: 'primary' }, sharedText('help.dialog.go'));
  let pending = false;
  const selected = () => mode.value === '' ? undefined : choices[Number(mode.value)];
  const refresh = () => {
    const choice = selected();
    const spellcastOnly = choice?.spellcastOnly;
    guidance.textContent = sharedText(spellcastOnly ? 'help.guidance.spellcast' : 'help.guidance.action', { die: helpAllyDie(c, choice, v2?.die) });
    const blocked = choice ? choice.blocker ?? null : c.hope.on < 1 ? sharedText('help.blocked.noHope') : null;
    error.textContent = blocked ?? '';
    go.disabled = !!blocked || !actors().length;
  };
  mode.addEventListener('change', refresh);
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => { if (pending) event.preventDefault(); });
  dialog.addEventListener('close', () => dialog.remove(), { once: true });
  go.addEventListener('click', async () => {
    if (pending) return;
    if (!actors().some(actor => actor.id === target.value)) { error.textContent = sharedText('help.blocked.chooseAlly'); return; }
    pending = true;
    go.disabled = cancel.disabled = mode.disabled = target.disabled = true;
    try {
      const choice = selected();
      if (choice) {
        if (!v2) throw new Error(sharedText('help.blocked.gone'));
        await v2.send(target.value, choice);
      } else await send(target.value, {});
      dialog.close();
    } catch (e) { error.textContent = (e as Error).message; }
    finally { pending = false; go.disabled = cancel.disabled = mode.disabled = target.disabled = false; }
  });
  dialog.append(el('h4', {}, sharedText('help.dialog.title')), el('label', {}, sharedText('help.dialog.allyLabel'), target),
    el('label', { class: 'dh-help-feature-field' }, sharedText('help.dialog.featureLabel'), mode),
    guidance, error, el('div', { class: 'acts' }, cancel, go));
  host.ownerDocument.body.append(dialog);
  dialog.showModal();
  refresh();
  target.focus();
}
