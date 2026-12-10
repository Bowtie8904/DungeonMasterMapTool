import { closeDialog, el, hideDialog, openDialog, showDialog } from '../core/dom';
import { choiceField, choicePortrait, type ChoicePortrait } from '../core/choice';
import { openMenu } from '../core/menu';
import { characterChoice, characterOption, gameChoice, type CharacterIdentities, type CharacterIdentity } from './game-choice';
import { sharedText } from './text-catalog';
import type { CharacterSheet } from './data';
import type { DiceRoll, RestKind } from './engine';
import type { FeatureRequest } from '../api';
import {
  RestOptions, RestPick, RestResult, canTakeLongMovesInShortRest, moveBlocker, passiveOn, resolveRest, restChangesAncestry, restPassives, restSlots, restSummary,
  reportedRestDice, shortRestBlocker,
} from './rest';
import { runRestRule, restChoices, restRuleId, restQuestions, findRestRule, restTargetQuestion, type RestQuestion } from './rest-rules';
import type { ActorSnapshot } from '../automation/evaluate';
import { loadAncestryCatalog, readsAncestryCatalog } from './ancestry-catalog';
import { potionCountdown, potionDifficulty, potionRecipeText, type PotionBrew, type PotionCheck, type PotionProject } from './potion-recipe';
import { openBrewDialog } from './potion-dialog';
import { derivedStat } from './engine';
import { replayRolls, rollPhysically, type RecordedRoll } from './physical-dice';

/**
 * What the rest dialog needs for rest rules beyond the sheet: the other characters' host-linked copies (`actors`, by actor
 * ID, the resting character excluded), `cast`, which runs and commits an action rule of a source as the sheet's button would (a
 * rest choice's `restConfig.cast`), and for the character pickers the resting character's actor ID (`self`) and the actors'
 * portraits (`identities`).
 */
export interface RestDialogAutomation {
  actors?: () => Record<string, ActorSnapshot>;
  cast?: (sourceKey: string, ruleId: string) => Promise<void>;
  self?: string;
  identities?: CharacterIdentities;
  /** The character's potion in progress (map state `potionProjects`): its brewing move then works on it. */
  potionProject?: () => PotionProject | undefined;
  /** The host's check of a potion's name and effects while it is chosen. */
  checkPotion?: (brew: PotionBrew) => Promise<PotionCheck>;
  /** The current value of a countdown (map state `countdowns`), or undefined when it is gone. */
  potionCountdownValue?: (countdownId: string) => number | undefined;
  /** Opens the roll that works on the potion, after a long rest that brewed or worked on one. */
  potionRoll?: (work: { name: string; difficulty: number }) => void;
}

/** Downtime choices do not change the sheet until confirmation, including any host-backed casting. */
export function openRestDialog(host: HTMLElement, c: CharacterSheet, kind: RestKind, onDone: (summary: string, result: RestResult) => void,
  commit?: (rest: NonNullable<FeatureRequest['rest']>, rebase?: (sheet: CharacterSheet) => NonNullable<FeatureRequest['rest']>) => Promise<void>,
  v2?: RestDialogAutomation): void {
  const o: RestOptions = {};
  /** The other characters' host-linked copies the rest's rules may act on. */
  const others = () => v2?.actors?.() ?? {};
  const picks: RestPick[] = [];
  let dialog: HTMLDialogElement | undefined;
  const body = el('div', { class: 'dh-rest-body dh-roll-options' });
  const error = el('div', { class: 'error', role: 'alert' });
  const go = el('button', { class: 'primary', type: 'button' }, sharedText(kind === 'long' ? 'restDialog.go.long' : 'restDialog.go.short'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const close = () => closeDialog(dialog);

  const check = (label: string, get: () => boolean | undefined, set: (v: boolean) => void, disabled = false, description?: string): HTMLElement => {
    const input = el('input', { type: 'checkbox' });
    input.checked = !!get();
    input.disabled = disabled;
    input.addEventListener('change', () => { set(input.checked); draw(); });
    return el('label', { class: 'dh-roll-option' }, input, el('span', {}, label,
      ...(description ? [el('small', { class: 'muted' }, description)] : [])));
  };

  /** Whether the automation downtime move `id` reads the ancestry catalog. */
  const readsCatalog = (id: string): boolean => {
    const rule = id.startsWith('act:') ? findRestRule(c, id.slice(4)) : undefined;
    return !!rule && readsAncestryCatalog(rule.rule);
  };
  /**
   * The sheet the questions of slot `i` are read on: the earlier automation moves of this rest with their answers applied, so a
   * later move asks what an earlier one changed (Only Skin Deep after Change Shape offers the new ancestry's features).
   */
  const questionSheet = (i: number): CharacterSheet => {
    const sheet = structuredClone(c);
    for (const earlier of picks.slice(0, i)) {
      const rule = earlier.choices && earlier.move.startsWith('act:') ? findRestRule(sheet, earlier.move.slice(4)) : undefined;
      try {
        if (rule) runRestRule(sheet, rule, undefined, () => 1, { skipCondition: false, answers: earlier.choices, ancestries: o.ancestries });
      } catch { /* the rest reports an earlier move that fails */ }
    }
    return sheet;
  };

  /** The brewing config of the automation downtime move `id` (`restConfig.brew`), if it brews a potion. */
  const brewOf = (sheet: CharacterSheet, id: string) => id.startsWith('act:') ? findRestRule(sheet, id.slice(4))?.config.brew : undefined;
  /** The potion in progress a brewing move works on. */
  const project = () => v2?.potionProject?.();

  /** The target question of the rest choice `id`, if it asks one. */
  const targetQuestion = (sheet: CharacterSheet, id: string) => {
    const rule = findRestRule(sheet, id);
    return rule && rule.rule.trigger.type === 'event' ? restTargetQuestion(sheet, rule, others()) : undefined;
  };

  /** How many ticks the potion in progress has left (its countdown's value, else its full countdown). */
  function countdownLeft(working: PotionProject): number {
    return v2?.potionCountdownValue?.(working.countdownId) ?? potionCountdown(working.recipe);
  }

  /**
   * The panel under a brewing move: the potion in progress it works on, or the Choose ingredients button (Change once chosen)
   * with the chosen potion's name, ingredients, countdown and Difficulty.
   */
  function brewPanel(sheet: CharacterSheet, pick: RestPick, moveId: string): HTMLElement | null {
    const config = brewOf(sheet, moveId);
    if (!config) return null;
    const working = project();
    if (working) {
      delete pick.brew;
      return el('div', { class: 'dh-brew-pick' },
        el('div', { class: 'dh-brew-line' }, el('strong', {}, working.name),
          el('span', {}, sharedText('potion.kit.left', { left: countdownLeft(working), difficulty: working.difficulty }))),
        el('small', { class: 'muted' }, `${potionRecipeText(working.recipe)} · ${sharedText(`potion.delivery.${working.recipe.delivery}`)}`));
    }
    const choose = el('button', { type: 'button', class: pick.brew ? 'small' : 'small primary' },
      sharedText(pick.brew ? 'potion.rest.change' : 'potion.rest.choose'));
    choose.addEventListener('click', () => {
      void openBrewDialog(host, c, config, Math.max(1, derivedStat(c, 'proficiency')), pick.brew, v2?.checkPotion)
        .then(brew => { if (brew) pick.brew = brew; draw(); });
    });
    if (!pick.brew) return el('div', { class: 'dh-brew-pick' }, el('div', { class: 'dh-brew-line' }, choose,
      el('small', { class: 'muted' }, sharedText('potion.rest.pickHint'))));
    const recipe = pick.brew.recipe;
    return el('div', { class: 'dh-brew-pick' },
      el('div', { class: 'dh-brew-line' }, el('strong', {}, pick.brew.name),
        el('span', {}, `${sharedText('potion.dialog.countdown')} ${potionCountdown(recipe)}`),
        el('span', {}, `${sharedText('potion.dialog.difficulty')} ${potionDifficulty(recipe)}`), choose),
      el('small', { class: 'muted' }, `${potionRecipeText(recipe)} · ${sharedText(`potion.delivery.${recipe.delivery}`)}`));
  }

  function draw(): void {
    const preview = structuredClone(c);
    const slots = restSlots(preview, kind, o);
    picks.length = slots.length;
    const blocker = shortRestBlocker(preview, kind);
    const rows = slots.map((slot, i) => {
      const pick = picks[i] ??= { move: '' };
      if (pick.move && !slot.moves.some((m) => m.id === pick.move)) pick.move = '';
      const options = slot.moves.map((m) => {
        const why = moveBlocker(kind, picks, i, m.id);
        // A brewing move works on the potion in progress instead of starting one.
        const working = brewOf(preview, m.id) ? project() : undefined;
        const label = working ? sharedText('potion.move.work', { source: m.label.split(': ')[0], potion: working.name,
          left: countdownLeft(working), total: potionCountdown(working.recipe) }) : m.label;
        const opt = el('option', { value: m.id }, why ? sharedText('restDialog.blockedMove', { move: label, reason: why }) : label);
        opt.disabled = !!why && m.id !== pick.move;
        return opt;
      });
      const select = el('select', {}, el('option', { value: '' }, sharedText('restDialog.none')), ...options);
      select.value = pick.move;
      select.addEventListener('change', () => {
        pick.move = select.value; delete pick.ally; delete pick.choices; delete pick.brew;
        const move = slot.moves.find((m) => m.id === pick.move);
        if (move && !o.ancestries && readsCatalog(move.id)) {
          // A move that reads the ancestry catalog (`ancestries()`, `replaceAncestry`) asks its questions once it is loaded.
          go.disabled = true;
          void loadAncestryCatalog().then((entries) => { o.ancestries = entries; draw(); })
            .catch((e: Error) => { pick.move = ''; draw(); error.textContent = e.message; });
        } else draw();
      });
      const move = slot.moves.find((m) => m.id === pick.move);
      const mutagens: HTMLElement[] = [];
      // The choices of an automation downtime action (its `choose` steps), asked before the rest and answered by option ID.
      const asked = questionSheet(i);
      const v2Rule = move?.id.startsWith('act:') ? findRestRule(asked, move.id.slice(4)) : undefined;
      const questions = v2Rule && (o.ancestries || !readsAncestryCatalog(v2Rule.rule)) ? restQuestions(asked, v2Rule, pick.choices, o.ancestries) : [];
      if (questions.length) pick.choices = prunedAnswers(questions, pick.choices);
      for (const question of questions) {
        const answer = pick.choices?.[question.as] ?? [];
        const set = (ids: string[]) => { (pick.choices ??= {})[question.as] = ids; draw(); };
        const single = question.min === 1 && question.max === 1;
        const picker = gameChoice({ label: question.prompt, options: question.options, value: answer, max: Math.max(1, question.max),
          min: single ? 1 : 0, placeholder: sharedText('restDialog.choose'), onChange: set });
        mutagens.push(choiceField(single ? question.prompt : sharedText('restDialog.question', { prompt: question.prompt,
          count: question.min === question.max ? question.min : sharedText('restDialog.range', { min: question.min, max: question.max }) }), picker));
      }
      // Whom a move that can be aimed at another character is for: the resting character, or another party character the
      // host tends or repairs in the rest's transaction.
      const allies = move?.ally ? restTargets(others(), v2?.identities) : [];
      if (pick.ally && !allies.some(ally => ally.id === pick.ally)) delete pick.ally;
      const self: RestTarget = { id: '', name: c.name || sharedText('actor.unnamed'), identity: v2?.self ? v2.identities?.(v2.self) : undefined };
      const target = move?.ally ? targetRow(self, allies, pick.ally, ally => { if (ally) pick.ally = ally; else delete pick.ally; draw(); }) : null;
      const brewing = move ? brewPanel(asked, pick, move.id) : null;
      return el('div', { class: 'dh-rest-slot' }, el('span', { class: 'muted' }, slot.label), select, ...(target ? [target] : []),
        ...(mutagens.length ? [el('div', { class: 'dh-mutagen-choices' }, ...mutagens)] : []), ...(brewing ? [brewing] : []));
    });
    const longInShort = kind === 'short' && canTakeLongMovesInShortRest(preview);
    const passives = restPassives(preview, kind);
    // A brewing move starts one potion, and only once it is chosen (while none is in progress).
    const brews = picks.filter(p => p.move && brewOf(preview, p.move) && !project());
    const invalid = picks.some((p, i) => p.move && (moveBlocker(kind, picks, i, p.move)
      || unanswered(questionSheet(i), p, o.ancestries)))
      || brews.some(p => !p.brew) || brews.length > 1
      // A switched-on choice whose targets are not chosen within its bounds.
      || restPassives(preview, kind).some(p => {
        const question = passiveOn(preview, kind, o, p.id) ? targetQuestion(preview, p.id) : undefined;
        const count = (o.targets?.[p.id] ?? []).filter(id => question?.candidates.some(actor => actor.id === id)).length;
        return !!question && (count < question.min || count > question.max);
      });
    body.replaceChildren(
      el('div', { class: 'muted' }, sharedText(kind === 'long' ? 'restDialog.intro.long' : 'restDialog.intro.short')),
      ...(longInShort ? [el('div', { class: 'muted' }, sharedText('restDialog.longInShort'))] : []),
      ...(blocker ? [el('div', { class: 'error' }, blocker)] : []),
      ...rows,
      ...(passives.length ? [el('div', { class: 'dh-rest-passives' }, ...passives.map((p) => {
        const toggle = check(p.label, () => passiveOn(preview, kind, o, p.id), (v) => { (o.passives ??= {})[p.id] = v; });
        // A rest choice that asks for other characters (a prompted selectTargets step), asked while it is on.
        const question = targetQuestion(preview, p.id);
        if (question && passiveOn(preview, kind, o, p.id)) {
          const answer = o.targets?.[p.id] ?? [];
          const set = (ids: string[]) => { (o.targets ??= {})[p.id] = ids; draw(); };
          const picker = characterChoice({ label: question.prompt, value: answer, max: Math.max(1, question.max), min: 0, onChange: set,
            options: question.candidates.map(actor => characterOption(actor, v2?.identities?.(actor.id))) });
          return el('div', {}, toggle, choiceField(question.prompt, picker));
        }
        return toggle;
      }))] : []),
    );
    go.disabled = !!blocker || invalid;    error.textContent = '';
  }

  let pending = false;
  /** The rest's dice thrown by an earlier attempt of this dialog (one that failed to commit), which a retry uses again. */
  let thrownRolls: RecordedRoll[] = [];
  go.addEventListener('click', async () => {
    if (pending) return;
    pending = true;
    go.disabled = cancel.disabled = true;
    // The dialog gets out of the way while the dice roll and the rest commits; a failure brings it back with the error.
    hideDialog(dialog);
    try {
      // A switched-on choice that casts an action first (restConfig cast): the action runs and commits as the sheet's
      // button runs it, the rest is then read on the refreshed sheet, and the cast must have made the choice unavailable (the
      // effect it excludes is held).
      for (const choice of restChoices(c, kind)) {
        const id = restRuleId(choice);
        if (!choice.config.cast || !passiveOn(c, kind, o, id)) continue;
        if (!v2?.cast) throw new Error(sharedText('restDialog.error.hostCast'));
        await v2.cast(choice.source.key, choice.config.cast);
        if (restChoices(c, kind).some(item => item.source.key === choice.source.key && item.rule.id === choice.rule.id))
          throw new Error(sharedText('restDialog.error.notGranted', { source: choice.source.name }));
        delete o.passives?.[id];
      }
      const chosen = picks.map((p) => ({ ...p }));
      const committedPicks = structuredClone(chosen);
      const committedOptions = structuredClone(o);
      const buildRest = (sheet: CharacterSheet, roll: DiceRoll) => {
        const next = structuredClone(sheet);
        const result = resolveRest(next, kind, committedPicks, committedOptions, roll, { actors: others() });
        return {
          // The posted report's dice carry their structured lines.
          request: { kind, picks: committedPicks, options: committedOptions, sheet: next, result: { ...result, dice: reportedRestDice(result) },
            report: restSummary(next, kind, committedPicks, result) },
          result,
        };
      };
      // The rest's dice are thrown physically (the button stays disabled meanwhile); a rebase on the host's newer sheet replays them.
      // A retry after a failed commit reuses the dice already thrown.
      const thrown = await rollPhysically(roll => buildRest(c, roll), thrownRolls);
      thrownRolls = thrown.rolls;
      const rebased = (sheet: CharacterSheet) => {
        const replay = replayRolls(thrown.rolls, () => new Error(sharedText('restDialog.error.changed')));
        const built = buildRest(sheet, replay.roll);
        replay.finish();
        return built.request;
      };
      const { request: rest, result } = thrown.value;
      const summary = rest.report;
      const hostRest = c.effects.some(e => e.dmManaged)
        // A brewing move that starts a potion: the host takes its ingredients and starts its countdown.
        || chosen.some(p => !!p.brew)
        // A downtime move whose consumable the host crafts or forages (restConfig craft, forage).
        || chosen.some(p => { const move = p.move.startsWith('act:') ? findRestRule(c, p.move.slice(4)) : undefined;
          return !!move && (!!move.config.forage || !!move.config.craft && !p.ally); })
        // Rest rules that changed other characters, and core moves aimed at them, which the host applies in the rest's transaction.
        || !!result.allies?.length || !!result.allyMoves?.length;
      // A changed ancestry is committed through the host's rest request, which refuses it visibly here.
      if (commit && restChangesAncestry(c, rest.sheet)) await commit(rest, rebased);
      else if (commit && hostRest) await commit(rest, rebased);
      else if (!commit && hostRest) throw new Error(sharedText('restDialog.error.hostRest'));
      else Object.assign(c, rest.sheet);
      close();
      if (!commit || !hostRest && !restChangesAncestry(c, rest.sheet)) onDone(summary, result);
      // A long rest that brewed or worked on a potion rolls to work on it.
      const brewed = kind === 'long' ? chosen.find(p => p.move && brewOf(c, p.move)) : undefined;
      const working = brewed && (brewed.brew ? { name: brewed.brew.name, difficulty: potionDifficulty(brewed.brew.recipe) } : project());
      if (working) v2?.potionRoll?.({ name: working.name, difficulty: working.difficulty });
    } catch (e) {
      showDialog(dialog);
      error.textContent = e instanceof Error ? e.message : sharedText('restDialog.error.failed');
    } finally {
      pending = false;
      go.disabled = cancel.disabled = false;
    }
  });
  cancel.addEventListener('click', () => { if (!pending) close(); });
  dialog = openDialog({ class: 'dh dh-rolldlg dh-restdlg dh-option-rolldlg', heading: 'h4',
    title: sharedText(kind === 'long' ? 'restDialog.title.long' : 'restDialog.title.short'), owner: host.ownerDocument,
    body: [body, error], actions: [cancel, go], cancel, primary: go });
  draw();
  go.focus();
}

/** A character a downtime move can be aimed at, as the target row shows it: its name and portrait only. */
interface RestTarget { id: string; name: string; identity?: CharacterIdentity }

/** The other characters a core move can be aimed at: those with a host-linked copy, by name. */
function restTargets(actors: Readonly<Record<string, ActorSnapshot>>, identities?: CharacterIdentities): RestTarget[] {
  return Object.values(actors).filter(actor => !actor.sheetless)
    .map(actor => ({ id: actor.id, name: actor.name, identity: identities?.(actor.id) }));
}

const portraitOf = (target: RestTarget): ChoicePortrait =>
  ({ ...target.identity?.image && { image: target.identity.image }, ...target.identity?.color && { color: target.identity.color } });

/**
 * The "For" row of a move that can be aimed at another character: a pill with the current target's portrait and name, which
 * opens a menu of the resting character (first, marked as the player's own) and the other characters. `current` is the chosen
 * other character's ID, undefined for the resting character; `onChange` receives the new one.
 */
function targetRow(self: RestTarget, allies: readonly RestTarget[], current: string | undefined, onChange: (ally: string | undefined) => void): HTMLElement {
  const chosen = allies.find(ally => ally.id === current) ?? self;
  const pill = el('button', { type: 'button', class: 'dh-rest-target-pill' }, choicePortrait(chosen.name, portraitOf(chosen)),
    el('span', { class: 'dh-rest-target-name' }, chosen.name), el('span', { class: 'dh-rest-target-chevron', ariaHidden: 'true' }, '▾'));
  pill.setAttribute('aria-haspopup', 'menu');
  pill.setAttribute('aria-expanded', 'false');
  pill.setAttribute('aria-label', sharedText('restDialog.target.aria', { name: chosen.name }));
  let close: (() => void) | undefined;
  pill.addEventListener('click', () => {
    if (close) { close(); return; }
    pill.setAttribute('aria-expanded', 'true');
    const entry = (target: RestTarget, marker?: string) => ({ label: target.name, icon: choicePortrait(target.name, portraitOf(target)),
      ...marker !== undefined && { marker }, current: target === chosen, choose: () => onChange(target === self ? undefined : target.id) });
    close = openMenu(pill, [entry(self, sharedText('choice.you')), ...allies.map(ally => entry(ally))], {
      class: 'dh-rest-target-menu', ariaLabel: sharedText('restDialog.target.menu'),
      onClose: () => { close = undefined; pill.setAttribute('aria-expanded', 'false'); } });
  });
  return el('div', { class: 'dh-rest-target' }, el('span', { class: 'muted' }, sharedText('restDialog.target.for')), pill);
}

/** The answers with the ones that are no longer an available option dropped (an earlier answer can change a later question). */
function prunedAnswers(questions: RestQuestion[], answers: Record<string, string[]> | undefined): Record<string, string[]> {
  return Object.fromEntries(questions.map(question => [question.as,
    (answers?.[question.as] ?? []).filter(id => question.options.some(option => option.id === id)).slice(0, Math.max(question.max, 0))]));
}

/** Whether the pick is an automation downtime move with a question that has not got an answer the rest would accept. */
function unanswered(c: CharacterSheet, pick: RestPick, ancestries?: RestOptions['ancestries']): boolean {
  const rule = pick.move.startsWith('act:') ? findRestRule(c, pick.move.slice(4)) : undefined;
  if (rule && !ancestries && readsAncestryCatalog(rule.rule)) return true;
  return !!rule && restQuestions(c, rule, pick.choices, ancestries).some(question => {
    const count = (pick.choices?.[question.as] ?? []).length;
    return count < question.min || count > question.max;
  });
}
