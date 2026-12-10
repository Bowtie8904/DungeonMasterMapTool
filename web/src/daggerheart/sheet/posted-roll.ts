// A roll in chat as a sheet sees it: `event.roll` for after-roll rules, rebuilt from the roll this sheet sent or from the
// message and the roller's identity the host stored on it.
import { keptRolls } from '../../chat';
import type { RollDetail, RollMessage } from '../../protocol';
import type { RollContextData, RollData, RollDie } from '../../automation/evaluate';
import { rollEventContext, rollEventData, rollKind } from '../../automation/roll-event';
import { type RollMeta } from '../../automation/runtime';
import { DICE_RESOURCE_NOTE, type PostedRollRef } from '../automation/surfaces';
import { companionAvailable, companionWeapon } from '../companion';
import type { CharacterSheet } from '../data';
import { rollWeaponNamed, weaponWithProfile } from '../engine';
import { sheetRollEvent } from '../sheet-roll-event';
import { liveTagTeams, tagTeamResultKey, withTagTeamResult } from '../tag-team-state';
import type { SentSheetRoll } from './sheet-bus';

/** A roll already in chat, as its roller's sheet sees it. */
export interface PostedRoll {
  /** Roll id and time; after-roll claims are per source/rule/roll. */
  key: string;
  /** After-roll `event.roll`. */
  roll: RollData;
  meta: RollMeta;
  /** The message identity, faces and total that host-applied changes of this roll name (`CommitRun.roll`). */
  ref: PostedRollRef;
  /** The roll message, which a repeat of the roll posts again. */
  message: RollMessage;
  /**
   * Set when the roll counts with another result than its own (a Tag Team roll after its team's pick); it changes with that
   * result, so the chat controls built for the roll's own result are not reused.
   */
  result?: string;
}


const DIE_TERMS = /([+-]?)(\d*)d(\d+)/gi;
const DUALITY_POOLS = new Map([['Hope die', 'hope'], ['Fear die', 'fear']]);
/** The label prefix of Combo Dice entries in rolls posted before the host marked them (`markedEntries`; stored chat). */
const LEGACY_COMBO_LABEL_PREFIX = 'Combo Strike';
/**
 * Whether a posted breakdown entry holds Combo Dice: its `comboDice` marker in a roll whose entries the host marked
 * (`markedEntries`); in an older roll (stored chat history) the label prefix it had.
 */
const isComboDetail = (m: Pick<RollMessage, 'markedEntries'>, detail: Pick<RollDetail, 'label' | 'comboDice'>): boolean =>
  m.markedEntries === true ? detail.comboDice === true : detail.label.startsWith(LEGACY_COMBO_LABEL_PREFIX);

/**
 * Dice of a posted roll from its breakdown (a plain roll without one is its own single entry). Each dice term of a detail's
 * expression claims its own faces in order, with that term's sides and keep/drop rule (as the chat card shows them). Faces
 * no term accounts for are left out rather than given invented sides. `index` is each die's position among the message's
 * faces (`rolls`), which the host's posted-roll edits address.
 */
function postedDice(m: RollMessage, kind: string): { dice: RollDie[]; index: number[] } {
  const values = Array.isArray(m.rolls) ? m.rolls.filter((v): v is number => typeof v === 'number') : [];
  const details = m.breakdown?.length ? m.breakdown
    : m.kind === 'duality' ? [] : [{ label: m.label ?? 'Roll', expression: m.expression, rolls: values }];
  const out: RollDie[] = [];
  const index: number[] = [];
  let offset = 0;
  let extra = 0;
  for (const detail of details) {
    const kept = keptRolls(detail.expression, detail.rolls);
    // Help Ally stores which of its pooled advantage dice it dropped (HelpAllyRules.refreshPool).
    const dropped = (detail as { dropped?: unknown }).dropped;
    // The option tag the host kept from the contribution.
    const option = typeof (detail as { option?: unknown }).option === 'string' ? (detail as { option: string }).option : '';
    // The pool whose dice the contribution rolled: the "Dice resource" note that rollModifier.diceResource writes.
    const notes = (detail as { notes?: unknown }).notes;
    const resource = (Array.isArray(notes) ? notes as { label?: unknown; impact?: unknown }[] : [])
      .find(note => note?.label === DICE_RESOURCE_NOTE && typeof note.impact === 'string')?.impact as string | undefined ?? '';
    const pool = (m.kind === 'duality' ? DUALITY_POOLS.get(detail.label) : undefined)
      ?? (isComboDetail(m, detail) ? 'combo' : kind === 'damage' ? 'damage' : 'dice');
    let claimed = 0;
    for (const term of detail.expression.matchAll(DIE_TERMS)) {
      const sides = Number(term[3]);
      const count = Math.min(Number(term[2] || 1), detail.rolls.length - claimed);
      for (let n = 0; n < count; n++) {
        const i = claimed++;
        out.push({ face: detail.rolls[i], sides, kept: kept[i] && !(Array.isArray(dropped) && dropped.includes(i)), source: detail.label,
          // A subtracted die (a disadvantage die) is not a die the host edits.
          pool: term[1] === '-' ? 'subtracted' : pool, ...option && { option }, ...resource && { resource } });
        index.push(offset + i);
      }
    }
    // Dice a feature maximized in an option-tagged entry are kept dice at their maximum. They have no face in `rolls`;
    // the host addresses them after the faces, in breakdown order (`RepostedRolls`).
    const maximized = (detail as { maximized?: unknown }).maximized;
    if (option && Array.isArray(maximized)) for (const sides of maximized) {
      if (typeof sides !== 'number' || !Number.isInteger(sides) || sides < 2 || sides > 1000) continue;
      out.push({ face: sides, sides, kept: true, source: detail.label, pool: 'maximized', option });
      index.push(values.length + extra++);
    }
    offset += detail.rolls.length;
  }
  return { dice: out, index };
}

/**
 * The after-roll `event.roll` of a roll in chat. Saved request details preserve this sheet's identity data;
 * otherwise it is reconstructed from the message. The host supplies roll results. Death moves
 * and malformed rolls give undefined.
 */
export function postedRoll(c: CharacterSheet, m: RollMessage, sent?: SentSheetRoll, viewer?: string, viewerPlayer?: string): PostedRoll | undefined {
  if (m.deathMove) return undefined;
  if (viewer && m.actorId && m.actorId !== viewer) return foreignRoll(m, viewerPlayer);
  const tags = sent?.request.source?.split(',').filter(Boolean) ?? sent?.input.tags ?? m.source?.split(',').filter(Boolean) ?? [];
  const profile = tags.find(tag => tag.startsWith('weaponProfile:'))?.slice('weaponProfile:'.length);
  // An unavailable companion's attack is no weapon of the roll.
  const companion = companionAvailable(c) ? companionWeapon(c) : undefined;
  const weapon = sent?.input.weapon ? weaponWithProfile(sent.input.weapon, profile)
    : !m.weapon ? undefined : rollWeaponNamed(c, m.weapon, { profile, thrown: tags.includes('thrown') }) ?? (companion?.name === m.weapon ? companion : undefined);
  const rollSource = sent?.input.rollSource ?? sent?.request.rollSource ?? m.rollSource;
  return finishedRoll(m, sheetRollEvent(c, { tags, ...weapon && { weapon }, ...rollSource && { rollSource } }));
}

/**
 * Another character's roll as this sheet sees it (ally and any after-roll triggers): `event.roll` comes from the message
 * and the roller's sheet-derived identity the host stored on it (`rollIdentity`), never from this sheet. The roller is the
 * workflow actor `roller`, so `self`-audience rules do not match it.
 */
function foreignRoll(m: RollMessage, viewerPlayer?: string): PostedRoll | undefined {
  const tags = m.source?.split(',').filter(Boolean) ?? [];
  const identity = m.rollIdentity;
  const weapon = identity?.weapon;
  const roll = rollEventContext({ kind: rollKind(tags), tags,
    ...weapon && { weapon: { name: weapon.name, range: weapon.range, damageType: weapon.damageType, own: weapon.own } },
    ...m.rollSource && { damageSource: m.rollSource.name }, ...identity?.spellCard && { spellCard: identity.spellCard } });
  // The roller's weapon is never one of this sheet's sources, so `sourceWeapon` does not match (as on the host).
  const meta: RollMeta = { actor: `roller:${m.actorId}`,
    ...weapon?.slot && { weapon: { slot: weapon.slot, ...weapon.classifiers?.length && { classifiers: weapon.classifiers } } },
    // Audience `otherPlayer`: the message was posted by another player than the viewing one.
    ...viewerPlayer && m.fromId && m.fromId !== viewerPlayer && { otherPlayer: true } };
  return finishedRoll(m, { roll, meta });
}

/**
 * The posted roll with its `event.roll`. A Tag Team roll whose team picked a roll counts with the picked roll's result
 * (`withTagTeamResult`: faces, total, outcome, difficulty); its `ref` still names the message's own faces and total, which
 * host-applied changes address.
 */
function finishedRoll(posted: RollMessage, event: { roll: RollContextData; meta: RollMeta }): PostedRoll | undefined {
  const teams = liveTagTeams();
  const m = withTagTeamResult(posted, teams);
  const own = (message: RollMessage) => Array.isArray(message.rolls) ? message.rolls.filter((v): v is number => typeof v === 'number') : [];
  const values = own(m);
  if (m.kind === 'duality' && values.length < 2) return undefined;
  const { dice, index } = postedDice(m, event.roll.kind);
  const duality = m.kind === 'duality' ? { hope: values[0], fear: values[1] } : undefined;
  const fallback = duality && !dice.length ? (['hope', 'fear'] as const).map((pool, i) => ({ face: values[i],
    sides: Number(/d(\d+)/.exec(m.expression.split('+')[i] ?? '')?.[1] ?? 12), kept: true,
    source: pool === 'hope' ? 'Hope die' : 'Fear die', pool })) : dice;
  const ref: PostedRollRef = { id: posted.id, ts: posted.ts, rolls: own(posted), total: posted.total, dice: duality && !dice.length ? [0, 1] : index };
  const team = tagTeamResultKey(posted, teams);
  try {
    return { key: `${m.id}:${m.ts}`, meta: event.meta, ref, message: posted, ...team && { result: team },
      roll: rollEventData(event.roll, { total: m.total, dice: fallback, faces: values,
        ...duality && { duality, ...m.difficulty !== undefined && { difficulty: m.difficulty }, ...m.outcome && { outcome: m.outcome } } }) };
  } catch {
    return undefined;
  }
}
