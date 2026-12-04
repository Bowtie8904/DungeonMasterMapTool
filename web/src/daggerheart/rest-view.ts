import { el } from '../core/dom';
import { sharedText } from './text-catalog';
import type { CharacterSheet } from './data';
import type { DiceRoll, RestKind } from './engine';
import type { FeatureRequest } from '../api';
import {
  RestOptions, RestPick, RestResult, canTakeLongMovesInShortRest, moveBlocker, passiveOn, resolveRest, restChangesAncestry, restPassives, restSlots, restSummary,
  reportedRestDice, shortRestBlocker,
} from './rest';
import { runV2RestRule, v2RestChoices, v2RestId, v2RestQuestions, v2RestRule, v2RestTargetQuestion, type RestQuestion } from './rest-v2';
import type { ActorSnapshot } from '../automation-v2/evaluate';
import { loadAncestryCatalog, readsAncestryCatalog } from './ancestry-catalog';
import { isKey } from '../keys';

/**
 * Task Z2: what the rest dialog needs for v2 rest rules beyond the sheet: the other characters' host-linked copies (`actors`, by actor
 * ID, the resting character excluded) and `cast`, which runs and commits an action rule of a source as the sheet's button would (a
 * rest choice's `restConfig.cast`).
 */
export interface RestDialogV2 {
  actors?: () => Record<string, ActorSnapshot>;
  cast?: (sourceKey: string, ruleId: string) => Promise<void>;
}

/** Downtime choices do not change the sheet until confirmation, including any host-backed casting. */
export function openRestDialog(host: HTMLElement, c: CharacterSheet, kind: RestKind, onDone: (summary: string, result: RestResult) => void,
  commit?: (rest: NonNullable<FeatureRequest['rest']>, rebase?: (sheet: CharacterSheet) => NonNullable<FeatureRequest['rest']>) => Promise<void>,
  v2?: RestDialogV2): void {
  const o: RestOptions = {};
  /** Task Z2: the other characters' host-linked copies the rest's v2 rules may act on. */
  const others = () => v2?.actors?.() ?? {};
  const picks: RestPick[] = [];
  const backdrop = el('div', { class: 'dh dh-rolldlg-backdrop' });
  const body = el('div', { class: 'dh-rest-body dh-roll-options' });
  const error = el('div', { class: 'error', role: 'alert' });
  const go = el('button', { class: 'primary', type: 'button' }, sharedText(kind === 'long' ? 'restDialog.go.long' : 'restDialog.go.short'));
  const cancel = el('button', { type: 'button' }, sharedText('dialog.cancel'));
  const close = () => { backdrop.remove(); document.removeEventListener('keydown', onKey); };
  const onKey = (e: KeyboardEvent) => { if (isKey(e, 'Escape') && !pending) close(); };

  const check = (label: string, get: () => boolean | undefined, set: (v: boolean) => void, disabled = false, description?: string): HTMLElement => {
    const input = el('input', { type: 'checkbox' });
    input.checked = !!get();
    input.disabled = disabled;
    input.addEventListener('change', () => { set(input.checked); draw(); });
    return el('label', { class: 'dh-roll-option' }, input, el('span', {}, label,
      ...(description ? [el('small', { class: 'muted' }, description)] : [])));
  };

  /** Whether the v2 downtime move `id` reads the ancestry catalog (task I6). */
  const readsCatalog = (id: string): boolean => {
    const rule = id.startsWith('act:') ? v2RestRule(c, id.slice(4)) : undefined;
    return !!rule && readsAncestryCatalog(rule.rule);
  };
  /**
   * Task I6: the sheet the questions of slot `i` are read on: the earlier v2 moves of this rest with their answers applied, so a
   * later move asks what an earlier one changed (Only Skin Deep after Change Shape offers the new ancestry's features).
   */
  const questionSheet = (i: number): CharacterSheet => {
    const sheet = structuredClone(c);
    for (const earlier of picks.slice(0, i)) {
      const rule = earlier.choices && earlier.move.startsWith('act:') ? v2RestRule(sheet, earlier.move.slice(4)) : undefined;
      try {
        if (rule) runV2RestRule(sheet, rule, undefined, () => 1, { skipCondition: false, answers: earlier.choices, ancestries: o.ancestries });
      } catch { /* the rest reports an earlier move that fails */ }
    }
    return sheet;
  };

  /** Task Z2: the target question of the v2 rest choice `id`, if it asks one. */
  const targetQuestion = (sheet: CharacterSheet, id: string) => {
    const rule = v2RestRule(sheet, id);
    return rule && rule.rule.trigger.type === 'event' ? v2RestTargetQuestion(sheet, rule, others()) : undefined;
  };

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
        const opt = el('option', { value: m.id }, why ? sharedText('restDialog.blockedMove', { move: m.label, reason: why }) : m.label);
        opt.disabled = !!why && m.id !== pick.move;
        return opt;
      });
      const select = el('select', {}, el('option', { value: '' }, sharedText('restDialog.none')), ...options);
      select.value = pick.move;
      select.addEventListener('change', () => {
        pick.move = select.value; pick.ally = false; delete pick.choices;
        const move = slot.moves.find((m) => m.id === pick.move);
        if (move && !o.ancestries && readsCatalog(move.id)) {
          // Task I6: a v2 move that reads the ancestry catalog (`ancestries()`, `replaceAncestry`) asks its questions once it is loaded.
          go.disabled = true;
          void loadAncestryCatalog().then((entries) => { o.ancestries = entries; draw(); })
            .catch((e: Error) => { pick.move = ''; draw(); error.textContent = e.message; });
        } else draw();
      });
      const move = slot.moves.find((m) => m.id === pick.move);
      const mutagens: HTMLElement[] = [];
      // Task J5: the choices of a v2 downtime action (its `choose` steps), asked before the rest and answered by option ID.
      const asked = questionSheet(i);
      const v2Rule = move?.id.startsWith('act:') ? v2RestRule(asked, move.id.slice(4)) : undefined;
      const questions = v2Rule && (o.ancestries || !readsAncestryCatalog(v2Rule.rule)) ? v2RestQuestions(asked, v2Rule, pick.choices, o.ancestries) : [];
      if (questions.length) pick.choices = prunedAnswers(questions, pick.choices);
      for (const question of questions) {
        const answer = pick.choices?.[question.as] ?? [];
        const set = (ids: string[]) => { (pick.choices ??= {})[question.as] = ids; draw(); };
        if (question.min === 1 && question.max === 1) {
          const menu = el('select', { ariaLabel: question.prompt }, el('option', { value: '' }, sharedText('restDialog.choose')),
            ...question.options.map(option => el('option', { value: option.id }, option.label)));
          menu.value = answer[0] ?? '';
          menu.addEventListener('change', () => set(menu.value ? [menu.value] : []));
          mutagens.push(el('label', {}, question.prompt, menu));
        } else {
          mutagens.push(el('div', { class: 'muted' }, sharedText('restDialog.question', { prompt: question.prompt,
            count: question.min === question.max ? question.min : sharedText('restDialog.range', { min: question.min, max: question.max }) })));
          for (const option of question.options)
            mutagens.push(check(option.label, () => answer.includes(option.id), selected => set(selected ? [...answer, option.id] : answer.filter(id => id !== option.id)),
              !answer.includes(option.id) && answer.length >= question.max));
        }
      }
      const ally = move?.ally ? (() => {
        const t = el('select', {}, el('option', { value: 'self' }, sharedText('restDialog.target.self')),
          el('option', { value: 'ally' }, sharedText('restDialog.target.ally')));
        t.value = pick.ally ? 'ally' : 'self';
        t.addEventListener('change', () => { pick.ally = t.value === 'ally'; draw(); });
        return t;
      })() : null;
      return el('div', { class: 'dh-rest-slot' }, el('span', { class: 'muted' }, slot.label), select, ...(ally ? [ally] : []),
        ...(mutagens.length ? [el('div', { class: 'dh-mutagen-choices' }, ...mutagens)] : []));
    });
    const longInShort = kind === 'short' && canTakeLongMovesInShortRest(preview);
    const passives = restPassives(preview, kind);
    const invalid = picks.some((p, i) => p.move && (moveBlocker(kind, picks, i, p.move)
      || unanswered(questionSheet(i), p, o.ancestries)))
      // Task Z2: a switched-on v2 choice whose targets are not chosen within its bounds.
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
        // Task Z2: a v2 rest choice that asks for other characters (a prompted selectTargets step), asked while it is on.
        const question = targetQuestion(preview, p.id);
        if (question && passiveOn(preview, kind, o, p.id)) {
          const answer = o.targets?.[p.id] ?? [];
          const set = (ids: string[]) => { (o.targets ??= {})[p.id] = ids; draw(); };
          if (question.max <= 1) {
            const target = el('select', { ariaLabel: question.prompt }, el('option', { value: '' }, question.prompt),
              ...question.candidates.map(actor => el('option', { value: actor.id }, actor.name)));
            target.value = answer[0] ?? '';
            target.addEventListener('change', () => set(target.value ? [target.value] : []));
            return el('div', {}, toggle, target);
          }
          return el('div', {}, toggle, el('div', { class: 'muted' }, question.prompt), ...question.candidates.map(actor =>
            check(actor.name, () => answer.includes(actor.id), selected => set(selected ? [...answer, actor.id] : answer.filter(id => id !== actor.id)),
              !answer.includes(actor.id) && answer.length >= question.max)));
        }
        return toggle;
      }))] : []),
    );
    go.disabled = !!blocker || invalid;    error.textContent = '';
  }

  let pending = false;
  go.addEventListener('click', async () => {
    if (pending) return;
    pending = true;
    go.disabled = cancel.disabled = true;
    try {
      // Task Z2: a switched-on v2 choice that casts an action first (restConfig cast): the action runs and commits as the sheet's
      // button runs it, the rest is then read on the refreshed sheet, and the cast must have made the choice unavailable (v1: the
      // effect it excludes is held), as v1's dialog requires.
      for (const choice of v2RestChoices(c, kind)) {
        const id = v2RestId(choice);
        if (!choice.config.cast || !passiveOn(c, kind, o, id)) continue;
        if (!v2?.cast) throw new Error(sharedText('restDialog.error.hostCast'));
        await v2.cast(choice.source.key, choice.config.cast);
        if (v2RestChoices(c, kind).some(item => item.source.key === choice.source.key && item.rule.id === choice.rule.id))
          throw new Error(sharedText('restDialog.error.notGranted', { source: choice.source.name }));
        delete o.passives?.[id];
      }
      const chosen = picks.map((p) => ({ ...p }));
      const committedPicks = structuredClone(chosen);
      const committedOptions = structuredClone(o);
      let recordedRolls: Array<Pick<NonNullable<RestResult['dice']>[number], 'expression' | 'value'>> = [];
      let rollsRecorded = false;
      const buildRest = (sheet: CharacterSheet) => {
        const next = structuredClone(sheet);
        let rollIndex = 0;
        const replayRoll: DiceRoll = expression => {
          const die = recordedRolls[rollIndex++];
          if (!die || die.expression !== expression) throw new Error(sharedText('restDialog.error.changed'));
          return die.value;
        };
        const result = resolveRest(next, kind, committedPicks, committedOptions, rollsRecorded ? replayRoll : undefined, { actors: others() });
        if (rollsRecorded && rollIndex !== recordedRolls.length)
          throw new Error(sharedText('restDialog.error.changed'));
        if (!rollsRecorded) {
          recordedRolls = (result.dice ?? []).map(({ expression, value }) => ({ expression, value }));
          rollsRecorded = true;
        }
        return {
          // Task TX4: the posted report's dice carry their structured lines.
          request: { kind, picks: committedPicks, options: committedOptions, sheet: next, result: { ...result, dice: reportedRestDice(result) },
            report: restSummary(next, kind, committedPicks, result) },
          result,
        };
      };
      const { request: rest, result } = buildRest(c);
      const summary = rest.report;
      const hostRest = c.effects.some(e => e.dmManaged)
        // Task RD1: a v2 downtime move whose consumable the host crafts or forages (restConfig craft, forage).
        || chosen.some(p => { const move = p.move.startsWith('act:') ? v2RestRule(c, p.move.slice(4)) : undefined;
          return !!move && (!!move.config.forage || !!move.config.craft && !p.ally); })
        // Task Z2: v2 rest rules that changed other characters, which the host applies in the rest's transaction.
        || !!result.allies?.length;
      // Task I6: a changed ancestry is committed through the host's rest request, which refuses it visibly here.
      if (commit && restChangesAncestry(c, rest.sheet)) await commit(rest, sheet => buildRest(sheet).request);
      else if (commit && hostRest) await commit(rest, sheet => buildRest(sheet).request);
      else if (!commit && hostRest) throw new Error(sharedText('restDialog.error.hostRest'));
      else Object.assign(c, rest.sheet);
      close();
      if (!commit || !hostRest && !restChangesAncestry(c, rest.sheet)) onDone(summary, result);
    } catch (e) {
      error.textContent = e instanceof Error ? e.message : sharedText('restDialog.error.failed');
    } finally {
      pending = false;
      go.disabled = cancel.disabled = false;
    }
  });
  cancel.addEventListener('click', () => { if (!pending) close(); });
  backdrop.addEventListener('click', (ev) => { if (!pending && ev.target === backdrop) close(); });
  backdrop.append(el('div', { class: 'dh-rolldlg dh-restdlg dh-option-rolldlg' }, el('h4', {}, sharedText(kind === 'long' ? 'restDialog.title.long' : 'restDialog.title.short')), body, error, el('div', { class: 'acts' }, cancel, go)));
  document.addEventListener('keydown', onKey);
  host.ownerDocument.body.append(backdrop);
  draw();
  go.focus();
}

/** Task J5: the answers with the ones that are no longer an available option dropped (an earlier answer can change a later question). */
function prunedAnswers(questions: RestQuestion[], answers: Record<string, string[]> | undefined): Record<string, string[]> {
  return Object.fromEntries(questions.map(question => [question.as,
    (answers?.[question.as] ?? []).filter(id => question.options.some(option => option.id === id)).slice(0, Math.max(question.max, 0))]));
}

/** Task J5: whether the pick is a v2 downtime move with a question that has not got an answer the rest would accept. */
function unanswered(c: CharacterSheet, pick: RestPick, ancestries?: RestOptions['ancestries']): boolean {
  const rule = pick.move.startsWith('act:') ? v2RestRule(c, pick.move.slice(4)) : undefined;
  if (rule && !ancestries && readsAncestryCatalog(rule.rule)) return true;
  return !!rule && v2RestQuestions(c, rule, pick.choices, ancestries).some(question => {
    const count = (pick.choices?.[question.as] ?? []).length;
    return count < question.min || count > question.max;
  });
}
