# Online Play

Online Play lets the DM host a browser session for players. It is separate from DM Link, which lets another DM control the desktop app over a LAN.

1. In the desktop app, open the **Online Play** tab (globe icon at the right of the left sidebar tabs) and start a session.
2. Create player accounts and share the session address with your group. Use a password for every account that can be reached by other people; passwordless accounts can be claimed by anyone who can reach the session.
3. Stop the session when the game is over. The server does not start until you explicitly start it.

Players on the same local network can connect using the address shown by the app. For players outside the network, use a trusted VPN or a secure tunnel to the configured Online Play port. For example, Cloudflare Tunnel can forward to `http://localhost:<port>`; the port is set by `online.port`. Do not expose an unprotected session or forward the port directly from your router.

## Players on different maps

Opening another map or level in the DM view leaves online players where they are unless `online.autoPullPlayers` is on.

- **Pull players to DM map** opens a checklist of campaign players, showing where each one currently is. Tick individual players, or use **Select all**, then choose **Pull**. Only the ticked players move to the DM's current map and level; the others stay where they are, so the party can be split across several maps.
- **Return to players' map** opens the map players are on. When players are spread across several maps, it lists every occupied map and level with the players on it so you can pick one.

Maps that players are on but the DM is not viewing stay live: player moves, portals and lighting keep working there and are saved when the DM switches away, when the map empties, and when the session stops. Shared measurements are only available on maps at least one player can see. With `online.autoPullPlayers` on, every switch pulls all players to the newly opened map.

Online Play is an optional browser interface, not video streaming. Players connect to the host's session while the desktop app remains in control of the game. See [settings](SETTINGS.md#online-play) for server and player preferences, or [DM Link](DM_LINK.md) for remote desktop control.

## Sidebar session and party

While a campaign is selected, the left sidebar keeps the campaign's party list visible above the library tabs. Use the close (×) button next to the campaign name in the Online Play tab to hide the party list without deleting the campaign or forgetting which campaign was last used; the app will not restore it on the next startup. Selecting a campaign again restores this startup behavior. Session state, Start/Stop and the invite link stay in the Online Play tab, together with campaign, player and connected-player management.

The party list shows enabled actors by default. Use the eye toggle to include disabled actors, search by actor or owner, and drag the bottom grip to resize the list; its collapse toggle, disabled-actor choice, density and custom height are remembered. Choose detailed rows or compact chips from **More → Density**. Rows show owner presence, whether the actor has a token on the current map, and available character resources. Hover over the row's map button to locate an existing token or place the actor at the view centre. With a campaign selected, number keys **1–9** locate or place the first nine listed actors alphabetically while the map or party list has focus. **On this map** lists adversary tokens; select one to center it on the map. Disabled actors remain placeable and openable when shown. The last campaign is restored on startup unless you close it.

On the character sheet, the **Loot** tab lists inventory items alphabetically and can be searched by name or description. Weapon traits are written out in full in **Equipment**.

## Tag Team Rolls

**Tag Team Roll…** sits next to **Help ally** in the sheet header. The player picks a partner (Belt of Unity: two) and a way (standard 3 Hope, 2 Hope with a Camaraderie partner, Rings of Alliance, Belt of Unity), and the host spends the cost and the session use. Each player can start one Tag Team Roll per session, more with `tagTeamBonus` features (see [automation](AUTOMATION_V2_SCHEMA.md#tag-team)).

- Every participant gets a "Tag Team Roll with …" effect. Their next action roll, made with their usual buttons, carries its **Tag Team Roll** option (on by default) and joins the Tag Team Roll. The roll card shows a Tag Team Roll badge and has no Gain Hope button.
- The live Tag Team Roll is a panel at the top of the map, seen by every player; only participants get its buttons. Either participant can cancel with a full refund until the first roll, then pick the roll that counts for everyone. With Hope each participant gains a Hope (a critical also clears a Stress); with Fear the host adds 1 Fear per participant.
- Once a roll is picked, each Tag Team roll counts with the picked result: the after-roll buttons on its roll card (such as a spell's damage on a success) and its weapon damage follow the picked roll's total, outcome and critical.
- On a success, every participant whose roll can deal damage (a weapon attack, or a roll of a card or feature whose after-roll automation rolls damage) rolls it from the panel, which offers the roll card's damage buttons, or chooses **No damage**. The panel adds the totals and offers the damage type when they differ. **Deal damage** (or **Done** without damage) grants any unclaimed Hope and closes the panel; the DM applies the damage. **End** closes a Tag Team Roll without refund.
- Chat documents each step on a compact card, also on the DM chat page: the start (Hope spent), a cancel (Hope refunded), the pick (the picked roll, who picked it, the rolls not used and the Hope, Stress or Fear it brings), and the combined damage.
- Tag Team Rolls end at the end of the scene and on New Session. A Tag Team Roll counts as one action roll.

## Reaction Rolls

The DM asks for a reaction roll from the DM chat with `/reaction <trait> <difficulty>`, for example `/reaction agility 14`, or from an adversary's reaction feature, which uses that adversary's Difficulty. The Difficulty is optional and stays hidden from the players. `/reaction end` ends the open reaction roll, and a new reaction prompt replaces it.

- Chat shows a **Reaction Roll** prompt with a roll button for each of the player's characters. The same buttons are on the Reaction Roll panel at the top of the map, above any Group Action and Tag Team Roll. Every player sees the panel.
- The panel lists each character that made the reaction roll from the prompt or the panel, with its trait and total, and Success or Failure once judged: against the hidden Difficulty (a critical always succeeds), or by the DM. Each character's first roll counts; a character that rolled loses its button while the reaction roll is open.
- The DM's panel on the map also shows the hidden Difficulty. Its ✓ and ✗ buttons set a result, **Use Difficulty** goes back to the host's judgement, and **End reaction roll** closes it. After the end, the chat prompt's buttons still open a reaction roll, but it is no longer recorded.
- Reaction rolls end at the end of the scene and on New Session.

## Group Action Rolls

The DM starts a group action from the DM chat with `/group <trait> <difficulty>`, for example `/group agility 14`. Every roll of the group action uses that trait, and the Difficulty stays hidden from the players. The Difficulty is optional: without it, the DM sets each support result. `/group end` ends the running group action. Only one group action runs at a time.

- Chat shows a **Group Action Roll** prompt. While the group action runs, it offers **Support** and, while nobody leads, **Lead** for each of the player's characters that takes no part yet. The same buttons are on the Group Action Roll panel at the top of the map, above any Tag Team Roll. Every player sees the panel.
- **Support** opens the reaction roll of the requested trait at once. The roll joins the group action as a support roll: no Hope or Fear, no Help an Ally, and a critical counts as a success. Each character supports once.
- **Lead** makes the character the leader. A character that supported cannot lead, and a leader cannot support. The leader's player then gets **Roll lead**, for example **Roll lead (Agility, +1)**, and **Step down**. Roll lead opens the action roll of the requested trait. The bonus is +1 for each support roll that succeeded and -1 for each one that failed, and the roll breakdown lists each judged supporter with their +1 or -1.
- The lead roll is a normal action roll with a **Group action** badge (support rolls get a **Group support** badge). It gives Hope or Fear and counts for countdowns as usual, and allies can Help an Ally on it. It ends the group action. A support roll made after the lead roll does not count.
- The panel shows the leader and each support roll (its trait and total) with its Success or Failure (or **Waiting for the GM**), and the current bonus. The DM's panel on the map also shows the hidden Difficulty. Its ✓ and ✗ buttons set a result, **Use Difficulty** goes back to the host's judgement, and **End group action** ends it without a lead roll.
- Group actions end at the end of the scene and on New Session.

## Character automation and older data

Character sheets, the Compendium and the DM tools run all class, feature, card, item and effect automation from the catalog files in `dmmap-daggerheart` (automation v2: rules with triggers and steps). The format is described in [Daggerheart data](DAGGERHEART_DATA.md#automation-rules); the full reference is the [automation v2 schema](AUTOMATION_V2_SCHEMA.md).

- **Old (version-1) automation does not run.** Automation in the retired format (no `rules`) is not converted or run. If a custom card, item, effect or catalog entry still holds it, its actions are unavailable instead of being approximated: the sheet row shows "Its automation is in the unsupported version-1 format, so its actions are unavailable. Rewrite its automation as automation v2 (edit its catalog entry, or remove and re-add it on the sheet).", the browser console names the file, entry and field (`v1-source`), and the host reports the problem when an action of that source is attempted. Everything else keeps working.

Automation v2 changes neither the Online Play protocol version nor the DM Link compatibility version.

## Editing entries while hosting

The hosting DM can edit catalog entries during a session with the entry editor of the DM compendium ([user guide](USER_GUIDE.md#19-editing-daggerheart-catalog-entries)); players and their sheets cannot. Each **Save** or **Save as new** drops the host's cached copy of that category, so actions the host runs use the new version at once, and sends `catalogChanged` to every connected client. A player's browser then discards its cached catalog data, reloads its compendium, and flushes and refreshes its open character sheets, so the changed text, numbers and automation show up without anyone reloading the page; tracks, resources, uses and other sheet state are not reset. Players who are offline simply read the new version when they open their sheet. A direct edit of an entry file does not send `catalogChanged`: the DM compendium notices it within a few seconds, but players have to reload their open sheets (see [Live catalog links](DAGGERHEART_DATA.md#live-catalog-links)). Editing adds no message to the protocol and changes neither the Online Play nor the DM Link compatibility version.

## The `hello` message

The browser client is always served by the host it talks to, so the client never asks which features the host supports and the `hello` message carries no capability flags. It carries the session identity (`protocol`, `playerId`, `playerName`, `accountColor`, `serverTime`, `sessionName`, `sessionId`, `campaignName`, `campaignId`, `paused`) and one role flag: `chatActionReports` is true for a player connection and false for a DM character-sheet connection, which must not send chat action reports. The browser reads it per connection (`web/src/net.ts`) and resets it on reconnect.

## DM chat page (host-local)

The host also serves a chat page for the DM's own window: `OnlineSessionServer.dmChatUrl()` (`http://127.0.0.1:<port>/?dm-chat=1#<token>`). The token is random for each hosting session, accepted only from the same computer (loopback), sent by the page as `/ws?dm-chat=<token>` or `Authorization: Bearer <token>`, and revoked when hosting stops. It is never part of invites, is not a player and takes no player slot. Over that socket the page receives the DM's chat stream (public messages and whispers to or from the DM, secret rolls with their real values, player action summaries, updates, deletions, card stock) and a 200-message history, and it sends DM commands: chat, `/em` emote as the Gamemaster, rolls (also secret), reaction prompts, gold offers and delete for everyone. Messages, fields, commands and errors: [DM chat page protocol](dm-chat/protocol.md). It changes neither `OnlineProtocol.VERSION` nor the player `hello`.
