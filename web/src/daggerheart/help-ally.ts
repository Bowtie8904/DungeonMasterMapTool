import { el, openDialog } from '../core/dom';
import type { Actor } from '../protocol';
import type { AdvantageDie, CharacterSheet } from './data';
import type { RollRequest } from './sheet/sheet-bus';
import { sharedText } from './text-catalog';
import { choiceField, choicePresentation, type ChoiceOption } from '../core/choice';
import { characterChoice, characterOption, gameChoice, type CharacterIdentities } from './game-choice';

export interface HelpAllyRequest { die?: AdvantageDie; description?: string }
/** The host callback's optional help choice; the sheet never passes one. */
export interface HelpAllyChoice { key: string; name: string }

/**
 * A way to Help an Ally, an action rule with a `helpAlly` step of an active source (`helpChoices`). `name` is the
 * source's name and `label` the rule's; `cost` is its cost text and `blocker` why it cannot run now.
 */
export interface HelpChoice { source: string; rule: string; name: string; label: string; cost: string; die: AdvantageDie;
  spellcastOnly: boolean; blocker?: string }

/** The automation side of the Help an Ally dialog: the sheet's help rules, its `helpDie` declarations and their commit. */
export interface HelpAllyAutomation {
  choices: readonly HelpChoice[];
  /** The largest helper die the sheet's active sources declare (`helpDie`), or 0. */
  die: number;
  /** Runs and commits the help rule for the ally; throws the message to show when the ally was not helped. */
  send: (targetActorId: string, choice: HelpChoice) => Promise<void>;
}

const isV2Choice = (choice: HelpAllyChoice | HelpChoice | undefined): choice is HelpChoice => !!choice && 'rule' in choice;

/**
 * The advantage die of help: the chosen help's own die (d6 for the standard help), raised by the largest die of the
 * `helpDie` declarations, `v2Die` (`largestHelpDie`). The host computes the same die.
 */
export function helpAllyDie(_c: CharacterSheet, choice?: HelpAllyChoice | HelpChoice, v2Die = 0): AdvantageDie {
  const die = isV2Choice(choice) ? choice.die : 6;
  return Math.max(die, v2Die) as AdvantageDie;
}

/** The help effect a helper die came from: its source key is the effect's `effect:<id>` key. */
const helpEffectName = (c: CharacterSheet, source: string) => c.effects.find(effect => `effect:${effect.id}` === source)?.name ?? sharedText('help.source');

/**
 * Adds the helpers' dice of a roll's selected help options (`BeforeRollFold.helperDice`) to an action roll about to be
 * sent: each die is its own contribution, labelled with its help effect's
 * name, rolled when the roll has advantage (beside the roller's own advantage die when the roller asked for it), else listed as
 * consumed without a die. `advantagePool` names those contributions (and the help options' other contributions, `merged`, which a
 * repeat of the roll leaves out) and the help effects, so the host keeps only the highest advantage die and records the help.
 */
export function addHelperDice(c: CharacterSheet, request: RollRequest, dice: readonly { size: number; source: string }[], advantage: boolean,
  merged: readonly { source: { key: string }; contribution: { label: string } }[]): void {
  const labels: string[] = [];
  const sourceKeys: string[] = [];
  for (const die of dice) {
    const label = helpEffectName(c, die.source).slice(0, 120);
    request.contributions = [...request.contributions ?? [], advantage
      ? { label, expression: `1d${die.size}`, notes: [{ label: sharedText('help.source'), impact: sharedText('help.note.highestOnly') }] }
      : { label, expression: '0', notes: [{ label: sharedText('help.source'), impact: sharedText('help.note.cancelled') }] }];
    if (advantage) request.expression += `+1d${die.size}`;
    if (!labels.includes(label)) labels.push(label);
    if (!sourceKeys.includes(die.source)) sourceKeys.push(die.source);
    for (const part of merged)
      if (part.source.key === die.source && !labels.includes(part.contribution.label)) labels.push(part.contribution.label);
  }
  request.advantagePool = { labels, sourceKeys };
}

/**
 * Opens the Help an Ally dialog of the helper `c`: the ally as a character picker of `actors` (shown with `identities`), the help
 * feature, and the help die it grants.
 */
export function openHelpAlly(host: HTMLElement, c: CharacterSheet, actors: () => Actor[],
  send: (targetActorId: string, help: HelpAllyRequest, choice?: HelpAllyChoice) => Promise<void>,
  initial?: HelpAllyChoice | Pick<HelpChoice, 'source' | 'rule'>, v2?: HelpAllyAutomation, identities?: CharacterIdentities): void {
  const choices: HelpChoice[] = [...v2?.choices ?? []];
  // The dialog's game texts are shared texts (help.*).
  const optionText = (choice: HelpChoice) => choice.cost ? sharedText('help.choice', { name: choice.name, label: choice.label, cost: choice.cost })
    : sharedText('help.choiceFree', { name: choice.name, label: choice.label });
  const noHope = c.hope.on < 1 ? sharedText('help.blocked.noHope') : undefined;
  const modes: ChoiceOption[] = [{ id: '', label: sharedText('help.standardOption'), ...noHope && { disabled: noHope } },
    ...choices.map((choice, i) => ({ id: String(i), label: optionText(choice), ...choice.blocker && { disabled: choice.blocker } }))];
  // Never a select: the standard help's ID is '', which a select reads as no choice; cards instead, as long labels make it.
  const mode = gameChoice({ label: sharedText('help.dialog.featureAria'), onChange: () => refresh(), options: modes,
    ...choicePresentation(modes) === 'select' && { presentation: 'cards' as const },
    value: [initial && 'rule' in initial ? String(choices.findIndex(choice => choice.source === initial.source && choice.rule === initial.rule)) : ''] });
  const target = characterChoice({ label: sharedText('help.dialog.allyAria'),
    options: actors().map(actor => characterOption(actor, identities?.(actor.id))) });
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
  cancel.addEventListener('click', () => dialog.close());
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
  const dialog = openDialog({ class: 'dh dh-rolldlg', ariaLabel: sharedText('help.dialog.title'), owner: host.ownerDocument, heading: 'h4',
    title: sharedText('help.dialog.title'), body: [choiceField(sharedText('help.dialog.allyLabel'), target),
      choiceField(sharedText('help.dialog.featureLabel'), mode), guidance, error],
    actions: [cancel, go], cancel, primary: go });
  refresh();
  target.focus();
}
