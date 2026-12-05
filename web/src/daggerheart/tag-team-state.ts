// The derived phases of a Tag Team Roll (map state `tagTeams`), read the same way by the host and the browser, and how a
// roll is recognised as a Tag Team roll.
import type { TagTeam, TagTeamParticipant } from '../protocol';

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
/** The participants who attacked. */
export const tagTeamAttackers = (team: TagTeam): TagTeamParticipant[] => team.participants.filter(p => p.roll?.attack);
/** The picked roll succeeded (or had no difficulty) and someone attacked: the attackers roll damage. */
export const tagTeamNeedsDamage = (team: TagTeam): boolean => !!team.chosen && team.success !== false && tagTeamAttackers(team).length > 0;
/** Every attacker's damage is in. */
export const tagTeamDamageReady = (team: TagTeam): boolean => tagTeamAttackers(team).every(p => p.damage);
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

/** Whether the actor takes part in one of the running Tag Teams. */
export function inTagTeam(teams: readonly TagTeam[] | undefined, actorId: string): boolean {
  return (teams ?? []).some(team => team.participants.some(p => p.actorId === actorId));
}

/** The participant whose roll was picked. */
export const tagTeamChosen = (team: TagTeam): TagTeamParticipant | undefined => team.participants.find(p => p.actorId === team.chosen);
