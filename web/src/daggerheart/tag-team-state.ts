// The derived phases of a Tag Team Roll (map state `tagTeams`), read the same way by the host and the browser, how a roll
// is recognised as a Tag Team roll, and the picked result such a roll counts with once the team picked it.
import type { RollMessage, TagTeam, TagTeamParticipant, TagTeamRoll } from '../protocol';

/** The source tag the Tag Team option of a participant's effect gives its roll (`option:effect:<effect id>:tag-team`). */
const TAG_TEAM_OPTION = /^option:effect:tagteam-[a-z0-9]+-\d+:tag-team$/;

/** Whether a roll with these comma-separated source tags is a Tag Team roll. */
export function isTagTeamRoll(m: { source?: string }): boolean {
  return (m.source ?? '').split(',').some(tag => TAG_TEAM_OPTION.test(tag));
}

/** Some participant has not rolled yet. */
export const tagTeamRolling = (team: TagTeam): boolean => team.participants.some(p => !p.roll);
/** Every participant rolled and no roll is picked. */
export const tagTeamPicking = (team: TagTeam): boolean => !tagTeamRolling(team) && !team.chosen;
/** At least one roll is linked (Cancel is no longer possible, End is). */
export const tagTeamHasRoll = (team: TagTeam): boolean => team.participants.some(p => p.roll);
/** The participants whose roll can deal damage (a weapon attack, or a source whose after-roll automation rolls damage). */
export const tagTeamDamaging = (team: TagTeam): TagTeamParticipant[] => team.participants.filter(p => p.roll?.damaging);
/** The picked roll succeeded (or had no difficulty) and some roll can deal damage: those participants roll damage. */
export const tagTeamNeedsDamage = (team: TagTeam): boolean => !!team.chosen && team.success !== false && tagTeamDamaging(team).length > 0;
/** A damaging participant's damage is in or skipped. */
export const tagTeamDamageDone = (p: TagTeamParticipant): boolean => !!p.damage || p.damageSkipped === true;
/** Every damaging participant's damage is in or skipped. */
export const tagTeamDamageReady = (team: TagTeam): boolean => tagTeamDamaging(team).every(tagTeamDamageDone);
/** The sum of the linked damage rolls. */
export const tagTeamDamageTotal = (team: TagTeam): number => team.participants.reduce((sum, p) => sum + (p.damage?.total ?? 0), 0);

/** The damage type the combined damage is dealt as: the players' choice, else the first linked damage's type. */
export function tagTeamDamageType(team: TagTeam): 'physical' | 'magic' {
  return team.damageType ?? team.participants.find(p => p.damage)?.damage?.type ?? 'physical';
}

/** Whether the linked damage rolls have different types, so the players choose one. */
export function tagTeamTypesDiffer(team: TagTeam): boolean {
  return new Set(team.participants.flatMap(p => p.damage ? [p.damage.type] : [])).size > 1;
}

/** Whether the actor takes part in one of the running Tag Team Rolls. */
export function inTagTeam(teams: readonly TagTeam[] | undefined, actorId: string): boolean {
  return (teams ?? []).some(team => team.participants.some(p => p.actorId === actorId));
}

/** The participant whose roll was picked. */
export const tagTeamChosen = (team: TagTeam): TagTeamParticipant | undefined => team.participants.find(p => p.actorId === team.chosen);

let live: readonly TagTeam[] = [];

/**
 * The running Tag Team Rolls as the host last reported them (map state `tagTeams`): a posted Tag Team roll counts with the
 * picked roll's result once its team picked one. The page sets them on every state change ({@link setLiveTagTeams}).
 */
export const liveTagTeams = (): readonly TagTeam[] => live;

export function setLiveTagTeams(teams: readonly TagTeam[] | undefined): void {
  live = teams ?? [];
}

/** The running team that picked a roll and linked the posted roll `m`, with its picked roll. */
export function tagTeamPick(m: Pick<RollMessage, 'id' | 'ts' | 'source'>, teams: readonly TagTeam[] | undefined):
  { team: TagTeam; picked: TagTeamRoll } | undefined {
  if (!teams?.length || !isTagTeamRoll(m)) return undefined;
  for (const team of teams) {
    const linked = team.participants.some(p => p.roll && String(p.roll.id) === String(m.id) && p.roll.ts === m.ts);
    const picked = linked ? tagTeamChosen(team)?.roll : undefined;
    if (picked) return { team, picked };
  }
  return undefined;
}

/**
 * The posted roll `m` as it counts once its Tag Team picked a roll: the picked roll's Hope and Fear faces, total, outcome and
 * difficulty replace its own, so after-roll rules and the weapon damage follow the team's result. `m` itself for any other
 * roll, and before the pick.
 */
export function withTagTeamResult(m: RollMessage, teams: readonly TagTeam[] | undefined): RollMessage {
  const found = tagTeamPick(m, teams);
  if (!found || m.kind !== 'duality') return m;
  const { picked } = found;
  const rolls = Array.isArray(m.rolls) ? [picked.hope, picked.fear, ...m.rolls.slice(2)] : [picked.hope, picked.fear];
  const face = (label: string) => label === 'Hope die' ? picked.hope : label === 'Fear die' ? picked.fear : undefined;
  const breakdown = m.breakdown?.map(detail => {
    const value = face(detail.label);
    return value === undefined ? detail : { ...detail, rolls: [value], total: value };
  });
  // A critical is read from equal faces; a Hope or Fear outcome is kept as the picked roll's (a feature may have set it).
  const { outcome: _outcome, difficulty: _difficulty, ...rest } = m;
  return { ...rest, rolls, total: picked.total, ...breakdown && { breakdown },
    ...picked.outcome !== 'crit' && { outcome: picked.outcome }, ...picked.difficulty !== undefined && { difficulty: picked.difficulty } };
}

/** A key that changes when the team of a Tag Team roll picks, so chat controls built for the earlier result are rebuilt. */
export function tagTeamResultKey(m: Pick<RollMessage, 'id' | 'ts' | 'source'>, teams: readonly TagTeam[] | undefined): string | undefined {
  const found = tagTeamPick(m, teams);
  return found ? `tagteam:${found.team.id}:${found.team.chosen}` : undefined;
}
