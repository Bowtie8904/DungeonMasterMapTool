# DM chat

The DM app's chat is the browser chat page shown in a WebView inside the DM window. This page describes the host side the page talks to, the page itself, the bridge between page and DM app, and the DM window's embedding. It is served by the Online Play server (`online/OnlineSessionServer.java`) of the same app, so it is not versioned separately: no `OnlineProtocol.VERSION` or `RemoteCompatibility` change, and players are unaffected.

The page is for the DM's own window on the hosting computer. It is not a player and takes no player slot. Over its socket it receives the DM's chat stream (public messages and whispers to or from the DM, secret rolls with their real values, player action summaries, updates, deletions, card stock) and a 200-message history, and it sends DM commands: chat, `/em` emote as the Gamemaster, rolls (also secret), reaction and group action prompts, gold offers and delete for everyone.

## Player `hello` and the DM chat hello

The browser client is always served by the host it talks to, so the client never asks which features the host supports and the player `hello` message carries no capability flags. It carries the session identity (`protocol`, `playerId`, `playerName`, `accountColor`, `serverTime`, `sessionName`, `sessionId`, `campaignName`, `campaignId`, `paused`) and one role flag: `chatActionReports` is true for a player connection and false for a DM character-sheet connection, which must not send chat action reports. The browser reads it per connection (`web/src/net.ts`) and resets it on reconnect.

The DM chat page does not get this `hello`; it gets `dmChatHello` (below).

## Grant and authentication

- `OnlineSessionServer.dmChatUrl()` returns `http://127.0.0.1:<port>/?dm-chat=1#<token>`. It throws `IllegalStateException` while not hosting.
- The token is 32 random bytes (base64url), created when hosting starts and dropped when it stops. A new session gets a new token. It is only in the URL hash, so it never reaches the server as part of the page request, history or logs. The page reads `location.hash` and presents it:
  - WebSocket: `ws://127.0.0.1:<port>/ws?dm-chat=<token>`.
  - HTTP: `Authorization: Bearer <token>`.
- Accepted only from loopback (`127.0.0.1`, `::1`). The token is compared in constant time (`MessageDigest.isEqual`) and never logged.
- It is not part of invites, `/api/session`, the roster, `maxPlayers` or login claims. The connection is no player: it has no `playerId`, cannot use player HTTP routes (sheets, preferences, features, card sharing or grabbing) and cannot send player socket messages.
- Refusals:
  - The socket upgrade gets 401 without a valid token (and without a player login).
  - A socket that carries `dm-chat` with a wrong token is closed with 1008 "DM chat access denied", even next to a valid player cookie. It never falls back to the player.
  - When hosting stops, the page gets `{"type":"kicked","reason":"Session ended"}` and a 1001 close. A message on a socket whose token no longer matches closes it with 1008 "The DM chat session has expired.".
  - HTTP with a wrong or revoked token gets 403. With no token, it gets 401.

## Server to page

The page receives, in order:

1. `dmChatHello`: `{type, protocol, serverTime, sessionId, sessionName, campaignId, campaignName, dmColor, historyLimit: 200}`.
2. `roster`: the same message players get (`dmColor`, `players[]` with `playerId`, `playerName`, `connections`, `pingMs`, `chatIdentity`, `color`, `pronouns`). It is re-sent on every roster change. The recipient list is Everyone plus `players` with `connections > 0` (no "Gamemaster" entry).
3. `dmHistory`: `{type, messages: [...]}`, exactly `dmHistory(200)`. That is the last 200 history entries, filtered to public messages plus whispers to or from the DM (never player-to-player), oldest first. Secret rolls keep `secretReal`. Each entry has `dmActions` (the "Player actions (n)" summary, `[{playerId, name, actions:[{label, disabled, detail}]}]`, empty when none), and a damage roll the DM applied has `dmDamage` (see `dmDamage` below). Every `fromArtwork` (`/a/<hash>.img`) in it is registered, so portraits load. `dmHistory` is sent again when the hosted campaign changes; it replaces the log.
4. `dicePresets`: the campaign's [dice presets](ONLINE_PLAY.md#dice-presets) (`{revision, presets, problem?}`), sent again after every change, so the page recognizes typed presets and suggests them.

After that, the page gets live events: the events delivered to the DM through `Host.dmMessage`, with the same filter and order and with `secretReal` unmasked:

| `type` | Meaning |
|---|---|
| `chat`, `roll` | A new message (public, or whispered to or from the DM). Same fields as players get, plus `secretReal` on DM secret rolls. |
| `chatActions` | `{id, ts, players}`: the current Player-actions summary for one message. It replaces that message's `dmActions`. |
| `chatUpdate` | `{message}`: a replaced message (claimed benefits, rerolled rest dice). The update of a player-to-player whisper is not sent to the page. |
| `rollUpdate` | `{id, ts, total, expression, rolls, featureUses, outcome?, rewardClaimed?, deathResult?, featureRoll?, breakdown?, helpAlly?, preset?, usedOptions?}`. |
| `chatDeleted` | `{id, ts}`: remove the message. |
| `chatCleared` | The DM cleared the whole chat (the trash button in the chat section's header, see below): empty the log. Players get the same event. |
| `cardStock` | `{actorId}`: the transfer-offer stock of this actor changed (`""` = DM offers). Re-read the stock of visible cards. |
| `dicePresets` | The dice presets changed (same shape as on connecting). |
| `dmResult` | The answer to one command, see below. |
| `dmDamageTargets` | `{reqId?, targets, fromToken}`: the answer data of a `dmDamageTargets` command, sent just before its `dmResult` ([Apply damage](#apply-damage)). |
| `dmDamage` | `{id, ts, applied}`: the adversaries a player's damage roll was applied to. It replaces that message's `dmDamage`. |
| `ping` | `{id: 0}` every 3 s, so the socket does not idle out. No answer is needed. |
| `kicked` | Hosting stopped. |
| `error` | `{message}`: a message type the page may not send, or a malformed request. |

## Page to server: commands (WebSocket)

Each command may carry `reqId` (a string of up to 64 characters, or an integer). The answer is one `{type:"dmResult", reqId?, command, ok, error?}`, sent after the resulting chat event. Show `error` in the inline status line. The slash commands are parsed by the page.

| Command | Fields | Runs | Errors (text of `error`) |
|---|---|---|---|
| `dmChat` | `text`, `toId?` | `dmChat` | the text `dmChat.command.messageRequired`; recipient errors |
| `dmEmote` | `text` (the action, without `/em`), `toId?` | `dmEmote`: a chat message `fromId:"dm"`, `emote:true`, text "Gamemaster <action>" (the chat's name for the DM), persisted like a player's emote and drawn with the emote style | the text `chat.command.emoteUsage`; recipient errors |
| `dmRoll` | `expression`, or `preset` and `args?` (strings); `secret?` (boolean), `toId?` | `dmRoll`: `/r`, `/roll`, `/sr`, `/secret`; the page sets `secret` from the command or the secret-roll toggle. A typed [dice preset](ONLINE_PLAY.md#dice-presets) (`/coin`, `/forage "dark swamp" 2`) sends `preset` and `args` instead of `expression`: the host resolves it and posts its card as `preset` (in `secretReal` for a secret roll) | the text `dmChat.command.diceRequired`; the `dicePresets.roll.*` texts (too many arguments and unclosed quotes are checked by the page); dice errors from `DiceRoller`; "Invalid secret roll flag."; recipient errors |
| `dmReaction` | `trait` (any case), `difficulty?` (integer), or `action: "end"` | `/reaction <trait> [difficulty]`: `ReactionRollService.start`, a public prompt "<Trait> Reaction Roll" whose rolls are recorded, with a hidden Difficulty ([Online Play](ONLINE_PLAY.md#reaction-rolls)); it replaces the open reaction roll. `/reaction end`: ends the open one | the texts `dmChat.command.reactionTrait`, `.reactionUsage`, `.reactionNone` and `reactionRoll.error.difficulty`, `.save` |
| `dmGroup` | `trait`, `difficulty?` (integer), or `action: "end"` | `/group <trait> [difficulty]`: `GroupActionService.start`, a public Group Action Roll prompt with a hidden Difficulty ([Online Play](ONLINE_PLAY.md#group-action-rolls)); `/group end`: ends the running one | the texts `dmChat.command.groupUsage`, `.groupNone` and `groupAction.error.trait`, `.difficulty`, `.running` |
| `dmGold` | `amount` (integer 1 to 999,999,999), `toId?` | `dmOfferGold` | the text `dmChat.command.goldUsage` |
| `dmDelete` | `id`, `ts` (integers) | `dmDeleteMessage` (delete for everyone) | "Invalid chat message reference."; "Chat message no longer exists or is not visible to the DM." |
| `dmDamageTargets` | `actorId?` (the roll's character) | `Host.dmDamageTargets`: sends `dmDamageTargets` with the adversaries on the DM's open map (`AdversaryDamage.targets`) | "Invalid actorId."; "The DM app did not answer. Try again." |
| `dmApplyDamage` | `id`, `ts` (the roll), `hits: [{tokenId, hp, baseHp?, stress?, label}]` (1 to 50; `hp`, `baseHp`, `stress` 0 to 99, `label` up to 80 characters) | `Host.dmMarkAdversaryHp`, then records the hits on the card and sends `dmDamage` to every DM chat page | "Invalid chat message reference."; "Choose at least one adversary."; "Invalid damage target."; "That adversary is no longer on the open map." |
| `dmUndoDamage` | `id`, `ts`, `entry` (from `dmDamage`) | `Host.dmRestoreAdversaryHp` with the HP, Stress and defeat from before, then sends `dmDamage` without the entry | "That damage was already undone."; "That adversary is no longer on the open map." |

- `toId`: absent, `null` or `""` means Everyone. Otherwise it must be a campaign player with an open player connection (DM sheet windows do not count). Errors: "Whisper recipient not found. Choose another recipient." and "Whisper recipient is offline. Choose another recipient.". This covers chat, emotes, rolls and gold.
- Player fields (`fromId`, `actorId`, `from`, ...) are ignored. Every message comes from `fromId:"dm"`.
- Also accepted: `clockSync` (answered like a player's) and `pong` (ignored). Any other type, including the player types `chat`, `roll`, `chatActions` and `command`, gets `error` "The DM chat page cannot send this message." and does nothing.
- Player sockets cannot reach these commands: a player sending `dmChat`, `dmRoll`, ... gets `error` "Unknown message".

## HTTP

- `GET /api/chat-cards/{cardId}` with the DM bearer: `{available}` for any card the DM can see (public, or whispered to or from the DM), with the same counting as for players, plus `cancelled` and `takes` (one `{id, name, quantity}` row per receiving character or the party, merged across repeated takes). 404 for unknown or invisible cards. Grabbing stays player-only.
- `POST /api/chat-cards/{cardId}/cancel` (DM bearer or player): cancels the caller's own transfer offer (409 for anyone else's). The card's chat message is rewritten with `cancelled: true`; grabs and **To party** on it are refused from then on, past transfers stay.
- `/a/<hash>.img` portraits need no auth. History portraits are registered when the history is sent; live messages register theirs when they are created.
- The page itself is `GET /?dm-chat=1` (the normal `index.html`). The `dm-chat.ts` entry selects the DM mode.
- `POST /api/chat-cards/{cardId}/to-party` with the DM bearer: moves units of a transfer offer into the party inventory (`{quantity}` or `{all: true}`) and posts the party inventory message (a chat message with `partyEvent`, shown as a party card) as the Gamemaster. Party-sourced offers are refused.
- The same bearer reads and edits the party inventory (`GET`/`PUT /api/party-inventory`), posts party entries as cards (`POST /api/chat-cards` with `party: true`; the DM may add `offerQuantity`) and reads the compendium. `OnlineSessionServer.dmPartyInventoryUrl()` returns `http://127.0.0.1:<port>/?dm-party=1#<token>`, the DM's party inventory page (`web/src/dm-party.ts`), which the desktop app opens like a DM character sheet and which polls the party every 2 s.

## Apply damage

Every open player damage roll (`source` tag `damage`, not from the DM, not secret, not a duality roll, not damage players take
themselves, `isPlayerDamageRoll` in `web/src/dm-apply-damage.ts`) gets **Apply damage** on the DM chat page only. Players see
nothing of it.

- The picker never opens inside the chat's narrow WebView. The button calls `dmChatHost.openApplyDamage` with the roll, and
  the DM app (`OnlinePlayController.openApplyDamage`) opens a dialog-sized map window (600 x 680, `CompendiumWindow`) on
  `OnlineSessionServer.dmApplyDamageUrl(request)`: `/?dm-damage=1&roll=<request>#<DM chat token>`, local-only like the
  chat. The DM app adds `selected` to the request: the tokens selected on the DM map when the button was clicked (the
  single selection and the group's tokens). The window preselects those that are adversaries able to take damage. One
  window at a time; a new roll replaces it. The page (`web/src/dm-damage.ts`) strips the token, opens its own
  DM chat socket and closes the window through `window.dmDamageHost.done()` after Apply, on Cancel or Escape, and when
  hosting stops (`kicked`).
- The window sends `dmDamageTargets` with the roll's `actorId`. `AdversaryDamage.targets` lists every adversary token of the
  DM's open map: `tokenId`, `name`, `color` (`{key, name, hex}`, the token's [marker color](USER_GUIDE.md)), `markedHp`,
  `maxHp`, `markedStress`, `maxStress`, `dead`, `hidden` (not visible to players), `thresholds` (the statblock text, "None" for Minions) and `features`
  (`{name, classification, description}`). When the roller's token is on that map they are sorted nearest first and carry
  `distance` (tiles between the token edges, the larger axis, at least 1) and `range` (`OnlineMeasurement.daggerheartRange`).
- The form (`applyDamageForm`) has the damage (stepper) and Physical | Magic filled in from the roll (`magicdamage`
  or `spelldamage` tags are magic). Each adversary that is not defeated is a row: its color dot, name, then a muted line
  with the color's name, range, HP and thresholds. A click selects a row; several can be selected. A selected row offers
  **Normal | Resistant | Immune | Double**: resistance halves the damage rounded up (as the players' Take damage dialog),
  immunity ignores it, Double doubles it, all before the thresholds.
- The statblock preselects the choice (`statblockDefense`): the first Passive feature with a sentence containing "resistant
  to", "resistance to", "immune to", "immunity to" or "takes double" followed by physical, magic or all and "damage".
  Sentences that start with While, When, Whenever, Until, If, After or Once are skipped, and so are Action and Reaction
  features. Immunity beats resistance and Double. The row names the feature ("from Only Bones", its text on hover).
- HP from the thresholds (`damageResult`): Minor 1, Major 2, Severe 3, Massive Damage 4 at twice Severe (always on),
  capped at the HP left. A Minion (no thresholds) is defeated by any damage; for a "Minion (X)" feature the dialog says how
  many more minions the damage defeats.
- A selected row has two steppers on its right. **HP** starts at the thresholds' HP and holds the DM's own number for
  features such as "marks an additional HP" (outlined in the accent colour once changed); changing the damage, its type or
  the row's resistance puts the thresholds' HP back. **Stress** starts at 0 and keeps its value when the damage changes; it
  counts up to one past the adversary's free Stress (more would change nothing). Stress past the free Stress marks exactly 1 HP instead (SRD: "When a character
  must mark 1 or more Stress but can't, they mark 1 HP instead"), shown as "1 Stress free, +1 HP instead"; that HP counts
  toward defeat (`targetMarks`). Under the steppers the row names the severity ("Severe · 3 HP") and "defeated"; the meta
  line shows HP and Stress after the hit. The hit sends `hp` (the DM's HP), `baseHp` (the thresholds' HP) and `stress`;
  the host's `AdversaryDamage.mark` applies the same Stress rule.
- Apply (or Enter) sends `dmApplyDamage`; a refusal stays in the window with its error. The host marks the HP through the DM editor as one undo step ("Apply damage", `TokenEditing.setAdversaryHp`)
  and marks an adversary defeated once its last HP is marked; the statblock window and the map update and players see the
  defeated cross. The card then shows one chip per target ("Red Skeleton Warrior: 4 HP (3 +1), 1 Stress, 1 HP from Stress", `appliedText`; the applied
  entry carries `hp` with the HP from Stress, `adjust`, `stress` and `stressHp`) with **Undo**, which also gives the Stress back,, and the button becomes
  a plain **Apply again**. The chips arrive on every DM chat page as `dmDamage`. The applied list lives in the session (`ChatService.adversaryDamage`), is sent in `dmHistory` as
  `dmDamage`, never reaches players or the stored history, and is dropped with the message or a cleared chat.
- Without a roll: the sword button at the bottom of the party strip (`PartyDock`, shown while hosting with adversaries on the
  map), or the D key on the map while that button is shown (`DmSceneInput`), opens the same window with `OnlinePlayController.MANUAL_DAMAGE_REQUEST` (roller "DM", "No damage roll", 0 physical
  damage, no `id`/`ts`, no `actorId`) plus the map's `selected` tokens. Its `dmApplyDamage` carries no `id`/`ts`: the host
  marks the HP (one undo step in the DM editor) but records no chips, so there is no chat Undo.

## Unread state and reconnects

- The page derives the unread state itself: it knows when a `chat`/`roll` arrives while the log is hidden or not at the bottom. The server sends nothing extra; the bridge below reports it to the DM app.
- Reconnect: open a new socket with the same token. The page then gets the hello, roster and full history again (history never marks unread). After hosting restarts, the old token is invalid: reload with the new `dmChatUrl()`.

## The page

`web/src/dm-chat.ts`, routed by `main.ts` for `?dm-chat=1`. It reads the token from `location.hash`, strips it from the URL (`history.replaceState`), opens `/ws?dm-chat=<token>` and configures `hostFetch` with the same bearer (`credentials: 'omit'`) for the shared-card stock. The log, composer, recipient picker, scroll and unread logic are `web/src/chat-panel.ts` (`ChatPanel`), shared with the player app; cards come from `renderLogEntry` (chat.ts) in both.

- History and live events as above; the log keeps at most 300 entries. `dmHistory` replaces the log and follows the latest message.
- Role gates: no roll/rest/action buttons, no Grab or Grab all (a shared card shows its live stock and, on a transfer offer, only **To party**, plus **Cancel offer** on the DM's own offers), no drag and drop, no `chatActions` reports, no "Gamemaster" recipient. Every card has a "Delete for everyone" button (`dmDelete`). Cards with `dmActions` get the read-only "Player actions (n)" footer (`details.dm-actions`), replaced by `chatActions`; `chatUpdate` keeps the previous summary. The footer keeps its open state, and an open roll breakdown stays open (re-sent with the new values), across `chatActions`, `chatUpdate` and `rollUpdate`.
- Composer (Enter or Send): `/reaction <trait> [difficulty]` or `/reaction end`, `/group <trait> [difficulty]` or `/group end` (a trait word and an optional one- or two-digit number, in either order), `/gold <n>` (checked locally: 1 to 999,999,999), a dice preset (`/coin`, `/forage "dark swamp" 2`: the presets from `dicePresets`), `/secret`, `/sr`, `/roll`, `/r` (`secret` is the command or the secret-roll toggle), `/em <action>`, otherwise `dmChat`. Each command carries a `reqId` (`randomId()`); an ok `dmResult` clears the input (if unchanged) and the status line, an error shows in the status line and keeps the input.
- States: "Connecting...", "Connection lost. Reconnecting..." (reconnects with `backoffDelay`, the log stays until the new `dmHistory`), close 1008 means "expired" (no reconnect), `kicked` clears the log, disables the composer and stops (the host reloads the page with the new `dmChatUrl()`). Without a token in the hash the page shows "Not hosting" and does not connect.
- Layout: `.dm-chat` fills the WebView; it fits the 320 px rail flyout and the 380 x 640 pop-out. Source previews and roll breakdowns are not drawn in the page: they go to the DM app through `dmChatHost.showPreview` and `showBreakdown` (below), which shows them beside the chat outside the WebView. As in the player chat, hovering a roll shows its source and clicking it (or Enter/Space) opens its breakdown; an action card's automation rolls are a compact strip that works the same way. A page without a `dmChatHost` (opened in a browser for debugging) shows neither.
- Keys: JavaFX's WebView delivers `keydown` with an empty `KeyboardEvent.key` (and `code`); only `keyCode` is set. `isKey` (chat.ts) also matches the key code, so Enter sends (Shift+Enter too, as in the player chat) and Escape closes a preview in the WebView.

## Bridge for the DM app

Page to host: the page looks up `window.dmChatHost` on every call, so the host can inject it after the load (`JSObject.setMember("dmChatHost", bridge)`; keep a strong Java reference to the bridge object). Every method is optional:

| Method | When |
|---|---|
| `unreadChanged(boolean unread)` | The unread state changed: `true` when a live `chat`/`roll` arrives while the page is not visible, `false` on `markRead()`, `setVisible(true)` or when hosting ends. History never marks unread. |
| `secretRollChanged(boolean secret)` | The DM clicked the secret-roll toggle in the page. Store it as `ui.chat.secretRoll`. Not called for `setSecretRoll`. |
| `showPreview(string request)` | A row with a source preview is hovered (`mouseenter`) or focused. `request` is JSON: `{source, name, text, detail?, hint?, left, top, right, bottom, focus}`, the same data as the player's in-page preview (`source` is the origin line, `text` the markdown, `hint` a last muted line such as "Click for the roll breakdown") plus the row's bounds in page (viewport) CSS pixels; `focus` is true for keyboard focus (show without delay). The host shows the preview outside the page. The page renders no in-page preview while this bridge is used. |
| `hidePreview(boolean immediate)` | The row lost the pointer (`mouseleave`) or focus (`immediate` false: the host hides after its short delay, so the pointer can move onto the preview), or Escape or a click on the row (`immediate` true). |
| `showBreakdown(string request)` | A roll was clicked (or the open one changed or scrolled). `request` is JSON: `{title, total, formula?, rows, left, top, right, bottom}`; each row is `{label, lines, value, negative?, note?, total?, source?}` (`source` as in `showPreview`, shown when the row is hovered). The host shows it at once and keeps it open until `hideBreakdown`. |
| `hideBreakdown()` | The breakdown closed: a second click on the roll, Escape, a click elsewhere in the page, or another roll's breakdown opened. |
| `openApplyDamage(string request)` | **Apply damage** was clicked on a player damage roll. `request` is JSON `{id?, ts?, actorId?, roller, title, damage, type}` (no `id`/`ts` without a roll card) (`ApplyDamageRequest`). The host opens the Apply damage window ([below](#apply-damage)). Without the bridge (a browser) the page opens the same page with `window.open`. |

Host to page: `window.dmChat` (exists once the page script ran):

| Call | Meaning |
|---|---|
| `setSecretRoll(boolean)` | Mirror `ui.chat.secretRoll` into the toggle (no echo to `secretRollChanged`). Call after load and whenever the setting changes elsewhere. |
| `secretRoll()` | The toggle state. |
| `onSecretRollChanged(callback)` | In-page listener (same events as `secretRollChanged`). |
| `setVisible(boolean)` | The flyout or pop-out is shown (`true`) or hidden (`false`). The page starts visible; call `setVisible(false)` after load while the flyout is closed. Showing marks the chat read and restores the scroll position. |
| `markRead()` | Clear unread and jump to the latest message (flyout opened, pop-out focused). |
| `isUnread()` | The unread state. |
| `onUnreadChanged(callback)` | In-page listener (same events as `unreadChanged`). |
| `focusInput()` | Focus the message input. |
| `closeBreakdown()` | The host closed the breakdown popup (Escape in it, the flyout hidden, re-parenting): the page clears its open roll. |

The adversary statblock rolls stay in Java (`OnlineSessionController.rollDice` with the Java secret setting); the page shows them as normal `roll` events. A statblock damage roll (the standard attack's damage, or feature dice the text calls damage) carries an `AdversaryDamageRoll`: the roll gets `label` ("Adversary · attack"), `source: "damage"`, `damageType` (physical/magic when the text names it) and the statblock text as `rollSource`. Chat shows it as an adversary damage card with the type tag, and every player gets **Take damage**, which opens their active character's incoming-damage dialog with the total and type filled in. Only the DM page shows the statblock text on hover; players' cards show the title alone. A secret roll gets none of these fields and stays a masked card; it carries only `takeDamage` (`damage`, the real total, and `damageType`), so players still get **Take damage** with the real values filled in, while the card, the button and its tooltip never show the amount.

## The DM window

`ui/DmChatView.java` is the chat in the DM window: a WebView (context menu off) plus a "Not hosting" placeholder. `DungeonMasterMapToolApplication` uses it as the DM chat.

- Loading: `syncDmChat()` (run by `applySectionVisibility`, so on every hosting change and settings change) loads `dmChatUrl()` while a campaign is hosted and `online.chat` is shown, otherwise it unloads to the placeholder. The same URL does not reload. A new hosting session has a new token and so a new URL, which loads the new page. A page that got `kicked` is replaced the same way.
- Bridge: on `SUCCEEDED` the view sets `window.dmChatHost` (a strong Java reference) and calls `pageReady()` once `window.dmChat` exists. The page's code loads on demand (each page of the web client is its own bundle), so `window.dmChat` can appear after `SUCCEEDED` and after the window's `load` event; the page then dispatches a `dmchatready` window event, which the view waits for. `pageReady` mirrors `ui.chat.secretRoll` (`setSecretRoll`) and the shown state (`setVisible`, `markRead`). `unreadChanged` drives the dot on the rail button, and `secretRollChanged` saves the setting.
- Clear chat: the chat section's header has a trash button (`DELETE_OUTLINE`) left of the pop-out button. After `Dialogs.confirmDanger` it calls `OnlineSessionServer.dmClearHistory()`, which deletes the campaign's whole chat history (`history.jsonl`, player-to-player whispers too), drops the cached transfer offers and Player-actions reports, and sends `chatCleared` to every player, the native DM stream and the DM chat pages. Not hosting: a status message instead.
- Rail flyout: the view stays in the chat section's body, so the page stays loaded while the flyout shows another section. Opening the chat flyout calls `setVisible(true)` and `markRead()`, and closing it calls `setVisible(false)`.
- Pop-out: the same view (and WebView) is re-parented into a 380 x 640 Stage. WebKit keeps the page alive (same JS state, socket and log) and draws it in the new scene, which `DmChatViewTest` checks. "Bring it back" re-parents it again. Focusing the pop-out calls `markRead()`.
- Focus guard: `embeddedContentHasFocus(scene)` (compendium, character sheets, chat) gates the pause key, the PartyDock number keys and the scene key handler (save, undo/redo, tools). `DmChatView.containsFocus(scene)` is true when the scene's focus owner is inside the chat.
- Adversary statblock rolls call `OnlineSessionController.rollDice(expression, null, ui.chat.secretRoll, damage)` directly (`damage` is null for attack rolls).
- Source previews: `showPreview` converts the row bounds to screen coordinates (`WebView.localToScreen`, times the WebView zoom) and shows a JavaFX tooltip popup (`HostedSourcePreview`) placed by `Icons.showSourcePreview`: beside the row, to the right when the screen has room for 520 px, otherwise to the left (the docked flyout at the screen's right edge, or a pop-out near it), otherwise above or below. The show delay is `ui.tooltipDelayMs` (immediate for keyboard focus or when a preview is already open), the hide delay 150 ms, the pointer on the popup keeps it open, Escape closes it. Leaving the WebView, hiding the flyout, re-parenting (pop-out, Bring it back) and unloading hide it. Styles: `.source-preview*` in dark.css.
- Roll breakdowns: `showBreakdown` shows a JavaFX popup (`HostedRollBreakdown`) at the same place, at once and without a hide delay; it stays open while the pointer moves elsewhere. Hovering a row with a source shows it in the source preview popup (`HostedSourcePreview`) beside the row, at once; it hides after the usual delay unless the pointer moves onto it. No JavaFX tooltip is installed inside the breakdown popup: a tooltip nested in a tooltip popup froze the app. `hideBreakdown` hides it; Escape in the popup, a mouse press in the chat's window outside the page (the map, the toolbars), that window losing focus (another window or app), hiding the flyout, re-parenting and unloading hide it and call `dmChat.closeBreakdown()`. Styles: `.roll-breakdown*` in dark.css.
- Delete button: `.dm-chat .message-header .message-delete` in `web/src/styles/chat.css` (a faint 14 px trash icon, red with a light tint on hover). The `.dm-chat` scope outranks the generic `.entry button` chip style.
