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

## The page (task DC3)

`web/src/dm-chat.ts`, routed by `main.ts` for `?dm-chat=1`. It reads the token from `location.hash`, strips it from the URL (`history.replaceState`), opens `/ws?dm-chat=<token>` and configures `hostFetch` with the same bearer (`credentials: 'omit'`) for the shared-card stock. The log, composer, recipient picker, scroll and unread logic are `web/src/chat-panel.ts` (`ChatPanel`), shared with the player app; cards come from `renderLogEntry` (chat.ts) in both.

- History and live events as above; the log keeps at most 300 entries. `dmHistory` replaces the log and follows the latest message.
- Role gates: no roll/rest/action buttons, no Grab or Grab all (a shared card shows only its live stock), no drag and drop, no `chatActions` reports, no "Gamemaster" recipient. Every card has a "Delete for everyone" button (`dmDelete`). Cards with `dmActions` get the read-only "Player actions (n)" footer (`details.dm-actions`), replaced by `chatActions`; `chatUpdate` keeps the previous summary. The roll breakdown and the footer keep their open state across `chatActions`, `chatUpdate` and `rollUpdate`.
- Composer (Enter or Send): `/reaction <Trait>`, `/gold <n>` (checked locally: 1 to 999,999,999), `/secret`, `/sr`, `/roll`, `/r` (`secret` is the command or the secret-roll toggle), `/em <action>`, otherwise `dmChat`. Each command carries a `reqId` (`randomId()`); an ok `dmResult` clears the input (if unchanged) and the status line, an error shows in the status line and keeps the input.
- States: "Connecting...", "Connection lost. Reconnecting..." (reconnects with `backoffDelay`, the log stays until the new `dmHistory`), close 1008 means "expired" (no reconnect), `kicked` clears the log, disables the composer and stops (the host reloads the page with the new `dmChatUrl()`). Without a token in the hash the page shows "Not hosting" and does not connect.
- Layout: `.dm-chat` fills the WebView; it fits the 320 px rail flyout and the 380 x 640 pop-out. Source previews are not drawn in the page: they go to the DM app through `dmChatHost.showPreview` (below), which shows them beside the chat outside the WebView. A page without a `dmChatHost` (opened in a browser for debugging) shows none.
- Keys: JavaFX's WebView delivers `keydown` with an empty `KeyboardEvent.key` (and `code`); only `keyCode` is set. `isKey` (chat.ts) also matches the key code, so Enter sends (Shift+Enter too, as in the player chat) and Escape closes a preview in the WebView.

## Bridge for the DM app (DC4)

Page to host: the page looks up `window.dmChatHost` on every call, so the host can inject it after the load (`JSObject.setMember("dmChatHost", bridge)`; keep a strong Java reference to the bridge object). Every method is optional:

| Method | When |
|---|---|
| `unreadChanged(boolean unread)` | The unread state changed: `true` when a live `chat`/`roll` arrives while the page is not visible, `false` on `markRead()`, `setVisible(true)` or when hosting ends. History never marks unread. |
| `secretRollChanged(boolean secret)` | The DM clicked the secret-roll toggle in the page. Store it as `ui.chat.secretRoll`. Not called for `setSecretRoll`. |
| `showPreview(string request)` | A row with a source preview is hovered (`mouseenter`) or focused. `request` is JSON: `{source, name, text, detail?, left, top, right, bottom, focus}`, the same data as the player's in-page preview (`source` is the origin line, `text` the markdown) plus the row's bounds in page (viewport) CSS pixels; `focus` is true for keyboard focus (show without delay). The host shows the preview outside the page. The page renders no in-page preview while this bridge is used. |
| `hidePreview(boolean immediate)` | The row lost the pointer (`mouseleave`) or focus (`immediate` false: the host hides after its short delay, so the pointer can move onto the preview), or Escape or a click on the row (`immediate` true). |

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

The adversary statblock rolls stay in Java (`OnlineSessionController.rollDice` with the Java secret setting); the page shows them as normal `roll` events.

## The DM window (task DC4)

`ui/DmChatView.java` is the chat in the DM window: a WebView (context menu off) plus a "Not hosting" placeholder. `DungeonMasterMapToolApplication` uses it in place of the native `ChatPanel` (DC5 deletes that).

- Loading: `syncDmChat()` (run by `applySectionVisibility`, so on every hosting change and settings change) loads `dmChatUrl()` while a campaign is hosted and `online.chat` is shown, otherwise it unloads to the placeholder. The same URL does not reload. A new hosting session has a new token and so a new URL, which loads the new page. A page that got `kicked` is replaced the same way.
- Bridge: on `SUCCEEDED` the view sets `window.dmChatHost` (a strong Java reference) and calls `pageReady()` once `window.dmChat` exists. WebKit can report `SUCCEEDED` before the module script ran, so it waits for the window `load` event then. `pageReady` mirrors `ui.chat.secretRoll` (`setSecretRoll`) and the shown state (`setVisible`, `markRead`). `unreadChanged` drives the dot on the rail button, and `secretRollChanged` saves the setting.
- Rail flyout: the view stays in the chat section's body, so the page stays loaded while the flyout shows another section. Opening the chat flyout calls `setVisible(true)` and `markRead()`, and closing it calls `setVisible(false)`.
- Pop-out: the same view (and WebView) is re-parented into a 380 x 640 Stage. WebKit keeps the page alive (same JS state, socket and log) and draws it in the new scene, which `DmChatViewTest` checks. "Bring it back" re-parents it again. Focusing the pop-out calls `markRead()`.
- Focus guard: `embeddedContentHasFocus(scene)` (compendium, character sheets, chat) gates the pause key, the PartyDock number keys and the scene key handler (save, undo/redo, tools). `DmChatView.containsFocus(scene)` is true when the scene's focus owner is inside the chat.
- Adversary statblock rolls call `OnlineSessionController.rollDice(expression, null, ui.chat.secretRoll)` directly.
- Source previews (DC4 fixes): `showPreview` converts the row bounds to screen coordinates (`WebView.localToScreen`, times the WebView zoom) and shows a JavaFX tooltip popup (`HostedSourcePreview`) placed by `Icons.showSourcePreview`, the native chat's placement: beside the row, to the right when the screen has room for 520 px, otherwise to the left (the docked flyout at the screen's right edge, or a pop-out near it), otherwise above or below. As in the native chat: the show delay is `ui.tooltipDelayMs` (immediate for keyboard focus or when a preview is already open), the hide delay 150 ms, the pointer on the popup keeps it open, Escape closes it. Leaving the WebView, hiding the flyout, re-parenting (pop-out, Bring it back) and unloading hide it. Styles: `.source-preview*` in dark.css. `Icons.sourcePreview`, `Icons.showSourcePreview` and `Icons.sourcePreviewArea` therefore stay after DC5.
- Delete button: `.dm-chat .message-header .message-delete` in style.css (the native chat's look: faint 14 px trash icon, red with a light tint on hover). The `.dm-chat` scope outranks the generic `.entry button` chip style, which gave it a blue tint.
