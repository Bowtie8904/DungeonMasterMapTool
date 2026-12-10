// Source tags of a player's damage roll that every player can take, like a GM's adversary damage roll
// (automation `requestChatRoll.takeDamage` / `direct`): the chat draws it as an adversary damage card with Take damage.

/** A damage roll every player can take. */
export const TAKE_DAMAGE_TAG = 'takedamage';
/** Its damage is direct damage, which Armor Slots cannot reduce. */
export const DIRECT_DAMAGE_TAG = 'directdamage';
