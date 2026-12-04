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

## Character automation and older data

Character sheets, the Compendium and the DM tools run all class, feature, card, item and effect automation from the catalog files in `dmmap-daggerheart` (automation v2: rules with triggers and steps). The format is described in [Daggerheart data](DAGGERHEART_DATA.md#automation-rules); the full reference is the [automation v2 schema](AUTOMATION_V2_SCHEMA.md).

- **Older characters convert on load; older catalog entries need the one-time migration.** Saved characters from earlier versions (version-1 automation on rows no catalog names) are converted to v2 when they load. Customize copies of the DM compendium are rewritten once, with `.bak` backups beside the catalog file. Any other version-1 entry in the DM's catalog files does not run, on the host or in the browser, until the DM converts the catalogs with the one-time data migration below; the host logs which entries are affected when it loads the file.
- **Automation that cannot be converted does not run.** If a custom card, item, effect or catalog entry holds old automation that is not converted, its actions are unavailable instead of being approximated: the sheet row shows "Its automation is in the retired version-1 format and could not be converted to v2, so its actions are unavailable. Re-add it from the compendium, or have the DM convert the data once (npm run automation:migrate-data).", the browser console names the file, entry and field, and the host reports the same problem when an action of that source is attempted. Everything else keeps working.
- **One-time data migration.** `npm run automation:migrate-data -- "<data folder>" --dry-run` (in the `web` folder, with the app closed) reports what would change in saved characters and the DM's catalog files. Without `--dry-run` it backs up every file it changes and converts them; `--restore "<backup folder>"` puts everything back. See [Migrating your data to v2](DAGGERHEART_DATA.md#migrating-your-data-to-v2).

Automation v2 changes neither the Online Play protocol version nor the DM Link compatibility version.

## Editing entries while hosting

The hosting DM can edit catalog entries during a session with the entry editor of the DM compendium ([user guide](USER_GUIDE.md#19-editing-daggerheart-catalog-entries)); players and their sheets cannot. Each **Save** or **Save as new** drops the host's cached copy of that category, so actions the host runs use the new version at once, and sends `catalogChanged` to every connected client. A player's browser then discards its cached catalog data, reloads its compendium, and flushes and refreshes its open character sheets, so the changed text, numbers and automation show up without anyone reloading the page; tracks, resources, uses and other sheet state are not reset. Players who are offline simply read the new version when they open their sheet. A direct edit of an entry file does not send `catalogChanged`: the DM compendium notices it within a few seconds, but players have to reload their open sheets (see [Live catalog links](DAGGERHEART_DATA.md#live-catalog-links)). Editing adds no message to the protocol and changes neither the Online Play nor the DM Link compatibility version.

## Host capabilities (`hello`)

The host's `hello` message advertises optional boolean capabilities; the browser stores them per connection (`web/src/net.ts`) and resets them on reconnect. The host never reads capabilities from the client. Everything below is the behavior of a newer browser against a host that does not advertise the capability; automation itself is always v2 and runs in the browser, and a capability only says that the host can apply the resulting batch or claim. Unless noted, the browser blocks the action with an "Update the host ..." message.

| Capability | Gates | Without it |
|---|---|---|
| `helpAlly` | Help an Ally action | Blocked ("Update the host to use Help an Ally") |
| `deathMoves` | Death moves | Blocked |
| `deathMoveOptions` | Expanded death moves and the Risk It All follow-up | Only blaze, avoid and risk are accepted; no follow-up buttons |
| `keptDice`, `zeroKeptDice` | Damage pools that drop the lowest die, or maximize a die | The damage roll is blocked |
| `brawlerRolls` | Combo Strike and Exacting (maximum-ones) damage | Blocked |
| `weaponAutomation` | Weapon damage rules (extra dice, rerolls, conversions) | Blocked, naming the rule |
| `druidAutomation` | Damage-die rerolls (`rerollBelow`) | Blocked |
| `seraphAutomation` | Matching-dice damage (Sacred Resonance) | Blocked |
| `rollMultipliers` | Damage multipliers | Blocked |
| `boneValorAutomation` | Bone/Valor rest benefits, damage benefits and card rolls | Those actions fail with an "Update the host" error |
| `domainCardAutomation` (advertised as `domainCardAutomationV3`) | Chat buttons that apply damage actions of domain cards | The buttons are not shown |
| `partyFeatures` | Per-roll ally claims (`actionBenefits` buttons in chat) | The claim buttons are not shown |
| `rollRewards` | Claiming a Hope-roll reward from the roll chat card | The claim button is not shown |
| `chatActionReports` | Browser sends action reports for chat messages | Reports are not sent |
| `sheetSync` | Host-pushed sheet changes | The browser refreshes sheets itself |
| `sheetActionResponses`, `sheetPatches`, `sheetActionRebase` | Sheet-action response header, patch updates against the stored sheet version, rebasing incoming-damage and rest requests | The browser uses full requests without the header, patches or rebase |
| `chatCards`, `transferOffers`, `goldTransfers`, `grabQuantity`, `compendiumChat` | Shared chat cards, inventory links and transfer offers, gold transfers, chosen-quantity grabs, compendium chat links | The matching action is blocked |
| `playerWhispers`, `measurementColors` | Whispers to other players, measurement colors | No player whisper targets; the color picker is disabled |

Advertised by the host but **not checked by any code today**: `splendorAutomation`, `witchAutomation`, `warriorAutomation`, `sorcererAutomation`, `warlockAutomation`, `bloodAutomation`, `guardianRolls`, `dualityDieBonus`, `glancingBlowDamage`, `specialCardActions` and `domainCardAutomationV2`. The browser accepts them in `hello` but does not store or read them. The map flags (`tokenRotation`, `tokenConditions`, `portalControls`, `mapPings`, `drawingTools`, `measurementTools`) enable the matching map tools. Adding a capability field is additive and does not change `OnlineProtocol.VERSION`.

## DM chat page (host-local)

The host also serves a chat page for the DM's own window: `OnlineSessionServer.dmChatUrl()` (`http://127.0.0.1:<port>/?dm-chat=1#<token>`). The token is random for each hosting session, accepted only from the same computer (loopback), sent by the page as `/ws?dm-chat=<token>` or `Authorization: Bearer <token>`, and revoked when hosting stops. It is never part of invites, is not a player and takes no player slot. Over that socket the page receives the DM's chat stream (public messages and whispers to or from the DM, secret rolls with their real values, player action summaries, updates, deletions, card stock) and a 200-message history, and it sends DM commands: chat, `/em` emote as the Gamemaster, rolls (also secret), reaction prompts, gold offers and delete for everyone. Messages, fields, commands and errors: [DM chat page protocol](dm-chat/protocol.md). It changes neither `OnlineProtocol.VERSION` nor the player capabilities.
