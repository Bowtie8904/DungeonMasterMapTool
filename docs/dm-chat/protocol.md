# DM chat page protocol (task DC2)

The DM app's chat is moving from the native JavaFX panel (`ui/ChatPanel.java`) to the browser chat in a WebView (DC3 page, DC4 embedding). This is the host side the page talks to. It is served by the Online Play server (`online/OnlineSessionServer.java`) of the same app, so it is not versioned separately: no `OnlineProtocol.VERSION` or `RemoteCompatibility` change, and players are unaffected.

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
3. `dmHistory`: `{type, messages: [...]}`, exactly `dmHistory(200)`. That is the last 200 history entries, filtered to public messages plus whispers to or from the DM (never player-to-player), oldest first. Secret rolls keep `secretReal`. Each entry has `dmActions` (the "Player actions (n)" summary, `[{playerId, name, actions:[{label, disabled, detail}]}]`, empty when none). Every `fromArtwork` (`/a/<hash>.img`) in it is registered, so portraits load. `dmHistory` is sent again when the hosted campaign changes; it replaces the log.

After that, the page gets live events: exactly the events the native DM panel gets through `Host.dmMessage`, with the same filter and order and with `secretReal` unmasked:

| `type` | Meaning |
|---|---|
| `chat`, `roll` | A new message (public, or whispered to or from the DM). Same fields as players get, plus `secretReal` on DM secret rolls. |
| `chatActions` | `{id, ts, players}`: the current Player-actions summary for one message. It replaces that message's `dmActions`. |
| `chatUpdate` | `{message}`: a replaced message (claimed benefits, rerolled rest dice). The update of a player-to-player whisper is not sent to the page; the native panel still receives it. |
| `rollUpdate` | `{id, ts, total, expression, rolls, featureUses, outcome?, rewardClaimed?, deathResult?, featureRoll?, breakdown?, helpAlly?}`. |
| `chatDeleted` | `{id, ts}`: remove the message. |
| `cardStock` | `{actorId}`: the transfer-offer stock of this actor changed (`""` = DM offers). Re-read the stock of visible cards. |
| `dmResult` | The answer to one command, see below. |
| `ping` | `{id: 0}` every 3 s, so the socket does not idle out. No answer is needed. |
| `kicked` | Hosting stopped. |
| `error` | `{message}`: a message type the page may not send, or a malformed request. |

## Page to server: commands (WebSocket)

Each command may carry `reqId` (a string of up to 64 characters, or an integer). The answer is one `{type:"dmResult", reqId?, command, ok, error?}`, sent after the resulting chat event. Show `error` in the inline status line. Commands run the same DM methods as the native panel. The slash commands are parsed by the page.

| Command | Fields | Runs | Errors (text of `error`) |
|---|---|---|---|
| `dmChat` | `text`, `toId?` | `dmChat` | "Enter a message first."; recipient errors |
| `dmEmote` | `text` (the action, without `/em`), `toId?` | `dmEmote` (new): a chat message `fromId:"dm"`, `emote:true`, text "Gamemaster <action>" (the chat's name for the DM), persisted like a player's emote and drawn with the emote style | "Use /em followed by an action."; recipient errors |
| `dmRoll` | `expression`, `secret?` (boolean), `toId?` | `dmRoll`: `/r`, `/roll`, `/sr`, `/secret`; the page sets `secret` from the command or the secret-roll toggle | "Enter dice such as 2d6+3 first."; dice errors from `DiceRoller`; "Invalid secret roll flag."; recipient errors |
| `dmReaction` | `trait` (any case) | `dmReactionPrompt`: public prompt "<Trait> Reaction Roll" | "Use /reaction followed by Strength, Agility, Finesse, Instinct, Presence or Knowledge." |
| `dmGold` | `amount` (integer 1 to 999,999,999), `toId?` | `dmOfferGold` | "Enter a whole amount of gold, such as /gold 500." |
| `dmDelete` | `id`, `ts` (integers) | `dmDeleteMessage` (delete for everyone) | "Invalid chat message reference."; "Chat message no longer exists or is not visible to the DM." |

- `toId`: absent, `null` or `""` means Everyone. Otherwise it must be a campaign player with an open player connection (DM sheet windows do not count). Errors: "Whisper recipient not found. Choose another recipient." and "Whisper recipient is offline. Choose another recipient.". This covers chat, emotes, rolls and gold. The native panel only checked rolls.
- Player fields (`fromId`, `actorId`, `from`, ...) are ignored. Every message comes from `fromId:"dm"`.
- Also accepted: `clockSync` (answered like a player's) and `pong` (ignored). Any other type, including the player types `chat`, `roll`, `chatActions` and `command`, gets `error` "The DM chat page cannot send this message." and does nothing.
- Player sockets cannot reach these commands: a player sending `dmChat`, `dmRoll`, ... gets `error` "Unknown message".

## HTTP

- `GET /api/chat-cards/{cardId}` with the DM bearer: `{available}` for any card the DM can see (public, or whispered to or from the DM), with the same counting as for players. 404 for unknown or invisible cards. Grabbing stays player-only.
- `/a/<hash>.img` portraits need no auth. History portraits are registered when the history is sent; live messages register theirs when they are created.
- The page itself is `GET /?dm-chat=1` (the normal `index.html`). The `dm-chat.ts` entry selects the DM mode (DC3).

## Notes for DC3 and DC4

- Unread state: the page can derive it, because it knows when a `chat`/`roll` arrives while the log is hidden or not at the bottom. The server sends nothing extra. Recommendation: DC4's bridge exposes `setVisible(boolean)`/`markRead()` from Java to the page and receives one `unreadChanged(boolean)` callback from it.
- The secret-roll toggle stays the Java setting `ui.chat.secretRoll`. The page sends it as `secret` on `dmRoll`, and the bridge mirrors the setting into the page.
- Adversary statblock rolls keep calling `OnlineSessionController.rollDice` directly. The page sees them as normal `roll` events.
- Reconnect: open a new socket with the same token. The page then gets the hello, roster and full history again. After hosting restarts, the old token is invalid: reload with the new `dmChatUrl()`.
- The native panel keeps working unchanged until DC5. Both views get the same `Host.dmMessage` events.
