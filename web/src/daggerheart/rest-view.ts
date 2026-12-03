import { el } from '../login';
import { CharacterSheet, TRAIT_ORDER } from './data';
import type { DiceRoll, RestKind } from './engine';
import { activeCardSources } from './copycat';
import type { Actor } from '../protocol';
import type { FeatureRequest } from '../api';
import { chooseAncestryFeature } from './ancestry-choice';
import {
  RestOptions, RestPick, RestResult, canTakeLongMovesInShortRest, moveBlocker, passiveOn, resolveRest, restChangesAncestry, restPassives, restSlots, restSummary,
  shortRestBlocker, mutagenChoices,
} from './rest';
import { runV2RestRule, v2RestChoices, v2RestId, v2RestQuestions, v2RestRule, v2RestTargetQuestion, type RestQuestion } from './rest-v2';
import type { ActorSnapshot } from '../automation-v2/evaluate';
import { loadAncestryCatalog, readsAncestryCatalog } from './ancestry-catalog';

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
  castBeforeRest?: (key: string, actionId: string) => Promise<void>, actors?: () => Actor[],
  commit?: (rest: NonNullable<FeatureRequest['rest']>, rebase?: (sheet: CharacterSheet) => NonNullable<FeatureRequest['rest']>) => Promise<void>,
  v2?: RestDialogV2): void {
  const o: RestOptions = {};
  /** Task Z2: the other characters' host-linked copies the rest's v2 rules may act on. */
  const others = () => v2?.actors?.() ?? {};
  const picks: RestPick[] = [];
  const backdrop = el('div', { class: 'dh dh-rolldlg-backdrop' });
  const body = el('div', { class: 'dh-rest-body dh-roll-options' });
  const error = el('div', { class: 'error', role: 'alert' });
  const go = el('button', { class: 'primary', type: 'button' }, kind === 'long' ? 'Take long rest' : 'Take short rest');
  const cancel = el('button', { type: 'button' }, 'Cancel');
  const close = () => { backdrop.remove(); document.removeEventListener('keydown', onKey); };
  const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !pending) close(); };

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
        const opt = el('option', { value: m.id }, why ? `${m.label} (${why})` : m.label);
        opt.disabled = !!why && m.id !== pick.move;
        return opt;
      });
      const select = el('select', {}, el('option', { value: '' }, 'None'), ...options);
      select.value = pick.move;
      select.addEventListener('change', () => {
        pick.move = select.value; pick.ally = false; delete pick.ancestry; delete pick.mutagens; delete pick.choices;
        const move = slot.moves.find((m) => m.id === pick.move);
        if (move?.ancestryChoice) {
          const ancestry = picks.slice(0, i).reduce((name, p) => p.ancestry?.ancestry ?? name, c.ancestry);
          const feature = picks.slice(0, i).reduce((name, p) => p.ancestry?.feature ?? name, c.ancestryFeature);
          go.disabled = true;
          void chooseAncestryFeature(host, ancestry, move.ancestryChoice === 'ancestry', feature).then((picked) => {
            if (picked) { pick.ancestry = picked.choice; o.ancestries = picked.entries; }
            else pick.move = '';
            draw();
          }).catch((e: Error) => { pick.move = ''; draw(); error.textContent = e.message; });
        } else if (move && !o.ancestries && readsCatalog(move.id)) {
          // Task I6: a v2 move that reads the ancestry catalog (`ancestries()`, `replaceAncestry`) asks its questions once it is loaded.
          go.disabled = true;
          void loadAncestryCatalog().then((entries) => { o.ancestries = entries; draw(); })
            .catch((e: Error) => { pick.move = ''; draw(); error.textContent = e.message; });
        } else draw();
      });
      const move = slot.moves.find((m) => m.id === pick.move);
      const mutagens: HTMLElement[] = [];
      if (move?.mutagens) {
        const choices = mutagenChoices(preview, move.mutagens);
        const selection = pick.mutagens ??= { increase: 'Agility', decrease: 'Strength', benefits: [] };
        for (const [field, label] of [['increase', `Increase (+${choices.traitBonus})`], ['decrease', `Decrease (-${choices.traitBonus})`]] as const) {
          const traits = el('select', { ariaLabel: label }, ...TRAIT_ORDER.map(name => el('option', { value: name }, name)));
          traits.value = selection[field];
          traits.addEventListener('change', () => {
            selection[field] = TRAIT_ORDER.find(name => name === traits.value)!;
            draw();
          });
          mutagens.push(el('label', {}, label, traits));
        }
        mutagens.push(el('div', { class: 'muted' }, `Choose up to ${choices.maxBenefits} benefit${choices.maxBenefits > 1 ? 's (two costs 1 locked HP until your next rest)' : ''}.`));
        for (const benefit of choices.benefits) {
          mutagens.push(check(benefit.effect.name, () => selection.benefits.includes(benefit.id), selected => {
            selection.benefits = selected ? [...selection.benefits, benefit.id] : selection.benefits.filter(id => id !== benefit.id);
          }, !selection.benefits.includes(benefit.id) && selection.benefits.length >= choices.maxBenefits, benefit.effect.text));
        }
      }
      // Task J5: the choices of a v2 downtime action (its `choose` steps), asked before the rest and answered by option ID.
      const asked = questionSheet(i);
      const v2Rule = move?.id.startsWith('act:') ? v2RestRule(asked, move.id.slice(4)) : undefined;
      const questions = v2Rule && (o.ancestries || !readsAncestryCatalog(v2Rule.rule)) ? v2RestQuestions(asked, v2Rule, pick.choices, o.ancestries) : [];
      if (questions.length) pick.choices = prunedAnswers(questions, pick.choices);
      for (const question of questions) {
        const answer = pick.choices?.[question.as] ?? [];
        const set = (ids: string[]) => { (pick.choices ??= {})[question.as] = ids; draw(); };
        if (question.min === 1 && question.max === 1) {
          const menu = el('select', { ariaLabel: question.prompt }, el('option', { value: '' }, 'Choose...'),
            ...question.options.map(option => el('option', { value: option.id }, option.label)));
          menu.value = answer[0] ?? '';
          menu.addEventListener('change', () => set(menu.value ? [menu.value] : []));
          mutagens.push(el('label', {}, question.prompt, menu));
        } else {
          mutagens.push(el('div', { class: 'muted' }, `${question.prompt} (${question.min === question.max ? question.min : `${question.min}-${question.max}`})`));
          for (const option of question.options)
            mutagens.push(check(option.label, () => answer.includes(option.id), selected => set(selected ? [...answer, option.id] : answer.filter(id => id !== option.id)),
              !answer.includes(option.id) && answer.length >= question.max));
        }
      }
      const ally = move?.ally ? (() => {
        const t = el('select', {}, el('option', { value: 'self' }, 'Self'), el('option', { value: 'ally' }, 'An ally (chat only)'));
        t.value = pick.ally ? 'ally' : 'self';
        t.addEventListener('change', () => { pick.ally = t.value === 'ally'; draw(); });
        return t;
      })() : null;
      return el('div', { class: 'dh-rest-slot' }, el('span', { class: 'muted' }, slot.label), select, ...(ally ? [ally] : []),
        ...(pick.ancestry ? [el('span', { class: 'muted' }, `${pick.ancestry.ancestry} - ${pick.ancestry.feature}`)] : []),
        ...(mutagens.length ? [el('div', { class: 'dh-mutagen-choices' }, ...mutagens)] : []));
    });
    const longInShort = kind === 'short' && canTakeLongMovesInShortRest(preview);
    const passives = restPassives(preview, kind);
    const invalid = picks.some((p, i) => p.move && (moveBlocker(kind, picks, i, p.move)
      || slots[i].moves.find(m => m.id === p.move)?.mutagens
        && (!p.mutagens?.benefits.length || p.mutagens.increase === p.mutagens.decrease)
      || unanswered(questionSheet(i), p, o.ancestries)))
      // Task Z2: a switched-on v2 choice whose targets are not chosen within its bounds.
      || restPassives(preview, kind).some(p => {
        const question = passiveOn(preview, kind, o, p.id) ? targetQuestion(preview, p.id) : undefined;
        const count = (o.targets?.[p.id] ?? []).filter(id => question?.candidates.some(actor => actor.id === id)).length;
        return !!question && (count < question.min || count > question.max);
      });
    body.replaceChildren(
      el('div', { class: 'muted' }, kind === 'long'
        ? 'Each character gets 2 downtime moves; the same move cannot be chosen twice. Long rest: all rest abilities refresh.'
        : 'Each character gets 2 downtime moves; the same move cannot be chosen twice. Short rest: short-rest abilities refresh.'),
      ...(longInShort ? [el('div', { class: 'muted' }, 'You may choose one long-rest move during this short rest.')] : []),
      ...(blocker ? [el('div', { class: 'error' }, blocker)] : []),
      ...rows,
      ...(passives.length ? [el('div', { class: 'dh-rest-passives' }, ...passives.map((p) => {
        const source = activeCardSources(c).find(s => p.id.startsWith(`${s.key}|`));
        const benefit = source?.auto?.rest?.passives?.find(b => p.id.endsWith(`|${b.id}`));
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
        if (!benefit?.chooseAlly || !passiveOn(preview, kind, o, p.id)) return toggle;
        const target = el('select', { ariaLabel: 'Recovery ally' }, el('option', { value: '' }, 'Choose an ally'),
          ...(actors?.() ?? []).map(actor => el('option', { value: actor.id }, actor.name)));
        target.value = o.allies?.[p.id] ?? '';
        target.addEventListener('change', () => { (o.allies ??= {})[p.id] = target.value; });
        return el('div', {}, toggle, target);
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
      for (const source of activeCardSources(c)) for (const benefit of source.auto?.rest?.passives ?? []) {
        const id = `${source.key}|${benefit.id}`;
        if (!benefit.castBeforeRest || !passiveOn(c, kind, o, id)) continue;
        if (!castBeforeRest) throw new Error('Update the host to cast this spell during downtime.');
        await castBeforeRest(source.key, benefit.castBeforeRest);
        if (!c.effects.some(e => e.name === benefit.excludesEffect)) throw new Error(`${source.name} was not granted. Reopen downtime after the sheet refreshes.`);
        delete o.passives?.[id];
      }
      // Task Z2: a switched-on v2 choice that casts an action first (restConfig cast): the action runs and commits as the sheet's
      // button runs it, the rest is then read on the refreshed sheet, and the cast must have made the choice unavailable (v1: the
      // effect it excludes is held), as v1's dialog requires.
      for (const choice of v2RestChoices(c, kind)) {
        const id = v2RestId(choice);
        if (!choice.config.cast || !passiveOn(c, kind, o, id)) continue;
        if (!v2?.cast) throw new Error('Update the host to cast this spell during downtime.');
        await v2.cast(choice.source.key, choice.config.cast);
        if (v2RestChoices(c, kind).some(item => item.source.key === choice.source.key && item.rule.id === choice.rule.id))
          throw new Error(`${choice.source.name} was not granted. Reopen downtime after the sheet refreshes.`);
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
          if (!die || die.expression !== expression) throw new Error('The character changed during downtime. Reopen the rest to roll again.');
          return die.value;
        };
        const result = resolveRest(next, kind, committedPicks, committedOptions, rollsRecorded ? replayRoll : undefined, { actors: others() });
        if (rollsRecorded && rollIndex !== recordedRolls.length)
          throw new Error('The character changed during downtime. Reopen the rest to roll again.');
        if (!rollsRecorded) {
          recordedRolls = (result.dice ?? []).map(({ expression, value }) => ({ expression, value }));
          rollsRecorded = true;
        }
        return {
          request: { kind, picks: committedPicks, options: committedOptions, sheet: next, result,
            report: restSummary(next, kind, committedPicks, result) },
          result,
        };
      };
      const { request: rest, result } = buildRest(c);
      const summary = rest.report;
      const hostRest = Object.values(o.passives ?? {}).some(Boolean) && Object.keys(o.allies ?? {}).length > 0
        || activeCardSources(c).some(s => s.auto?.actions?.some(a => a.downtime?.table?.forage && chosen.some(p => p.move === `act:${s.key}|${a.id}`)))
        || c.inventory.some(i => !i.custom && i.automation?.actions?.some(a => a.downtime?.craft && chosen.some(p => !p.ally && p.move === `act:item:${i.name}|${a.id}`)))
        || c.effects.some(e => e.consumeLongRestMove || e.dmManaged)
        || activeCardSources(c).some(s => s.auto?.rest?.modifiers?.some(m => m.repairAllies && chosen.some(p => !p.ally && p.move === m.move)))
        // Task RD1: a v2 downtime move whose consumable the host crafts or forages (restConfig craft, forage).
        || chosen.some(p => { const move = p.move.startsWith('act:') ? v2RestRule(c, p.move.slice(4)) : undefined;
          return !!move && (!!move.config.forage || !!move.config.craft && !p.ally); })
        // Task Z2: v2 rest rules that changed other characters, which the host applies in the rest's transaction.
        || !!result.allies?.length;
      // Task I6: a changed ancestry is committed through the host's rest request, which refuses it visibly here.
      if (commit && restChangesAncestry(c, rest.sheet)) await commit(rest, sheet => buildRest(sheet).request);
      else if (commit && hostRest) await commit(rest, sheet => buildRest(sheet).request);
      else if (!commit && hostRest) throw new Error('Update the host to resolve this rest benefit.');
      else Object.assign(c, rest.sheet);
      close();
      if (!commit || !hostRest && !restChangesAncestry(c, rest.sheet)) onDone(summary, result);
    } catch (e) {
      error.textContent = e instanceof Error ? e.message : 'Resting failed.';
    } finally {
      pending = false;
      go.disabled = cancel.disabled = false;
    }
  });
  cancel.addEventListener('click', () => { if (!pending) close(); });
  backdrop.addEventListener('click', (ev) => { if (!pending && ev.target === backdrop) close(); });
  backdrop.append(el('div', { class: 'dh-rolldlg dh-restdlg dh-option-rolldlg' }, el('h4', {}, kind === 'long' ? 'Long rest - downtime moves' : 'Short rest - downtime moves'), body, error, el('div', { class: 'acts' }, cancel, go)));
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
