# DM chat in the WebView: manual check before DC5

DC4 replaced the native chat panel in the DM window with the browser chat page (`DmChatView`, a WebView showing `dmChatUrl()`). `ChatPanel.java` and `ChatCards.java` are still in the code but no longer shown. DC5 deletes them after this check.

The automated tests cover the wiring: `DmChatViewTest` (the real page in a WebView: secret-setting mirror, unread while hidden, pop-out re-parenting without a reload, focus guard, load and unload) and `DmChatWiringTest` (the real DM controls: rail flyout, pop-out, hosting start, stop and restart, `online.chat`, the unread dot, the secret setting, adversary rolls). The page features have Vitest cases (`dm-chat.test.ts`). The items below need a person: they depend on the real window, the mouse and keyboard, a player browser, or how things look.

Setup: host a Daggerheart campaign and open one player browser (another device or a private window) logged in as a player with a character.

## Rail flyout and pop-out

- [ ] The chat rail button appears only while hosting, and disappears when Settings hides "Chat" (`online.chat`).
- [ ] The flyout is 320 px wide and full height. The log, recipient picker, input, Send and the secret-roll toggle all fit. Nothing is cut off at the right edge.
- [ ] Not hosting: the rail button is hidden. If the chat is popped out when hosting stops, it shows "Not hosting...".
- [ ] Close the flyout, send a message from the player: an orange dot appears on the chat rail button. Opening the flyout clears it and shows the newest message.
- [ ] Pop out (icon in the chat header): a 380 x 640 "Chat" window opens with the same log (no reload, any half-typed text is still in the input). The flyout shows "The chat is open in its own window." and "Bring it back".
- [ ] With the pop-out in the background, a player message sets the dot. Clicking into the pop-out clears it.
- [ ] "Bring it back" or closing the pop-out puts the chat back in the flyout, still loaded and drawn (not blank).
- [ ] Resize the pop-out to its minimum (300 x 300) and larger: the layout follows.

## Messages and history

- [ ] Hosting start (and restart with a new session): the last 200 messages load, including whispers to and from the DM. No player-to-player whispers appear.
- [ ] Plain message, emote (`/em waves`, shown as "Gamemaster waves" in emote style), whisper to one connected player ("Whisper to X" label). The recipient list is Everyone plus connected players, with no "Gamemaster".
- [ ] Enter sends, in the flyout and in the pop-out (JavaFX's WebView gives no `KeyboardEvent.key`; fixed after the first check). An error (for example `/gold 0`, `/r abc`, or a whisper to a player who just went offline) shows in the inline red line, and the input keeps the text.
- [ ] `/r 2d6+3` and `/roll 1d20` post a public roll.
- [ ] `/sr 1d20` and `/secret 1d20`: the DM sees the real values with the "players see ?" note, and the player sees "?".
- [ ] Secret-roll toggle (eye icon): turn it on, then `/r 1d20` is secret. Restart the app: the toggle is still on (setting `ui.chat.secretRoll`).
- [ ] Adversary statblock: roll an attack and a plain roll. With the toggle on they are secret, with it off they are public. They appear in the chat like other rolls.
- [ ] `/reaction agility` posts the "Agility Reaction Roll" prompt for players.
- [ ] `/gold 500` (to Everyone and as a whisper) posts a gold offer. "N remaining of M offered" updates live when the player grabs some.
- [ ] Share an item from the compendium or an adversary feature link: the card renders, and the stock updates live after a player grab.
- [ ] Player roll with Hope/Fear: dice, outcome badge and total. The breakdown disclosure works. Hovering a source (roll title, action title, message with a feature) shows its preview outside the chat, to its left, as the native chat did: after the tooltip delay, closing shortly after the pointer leaves, staying open while the pointer is on it, closing with Escape. The same with the chat popped out (beside the pop-out window) and after "Bring it back". Closing the flyout hides it.
- [ ] A player uses a roll button (for example Spend Hope): the read-only "Player actions (n)" footer appears and updates. An open footer or breakdown stays open when the message updates.
- [ ] Death move or rest: the deathResult line and the automation "Rolls" disclosure show (new for the DM).
- [ ] "Delete for everyone" removes the message for the DM and the player. The button is a faint trash icon without a background (no blue box), turning red on a light tint on hover, like the old native chat.
- [ ] Scroll up in a long log and receive a message: the view stays put and "Jump to latest" appears. At the bottom it follows new messages.
- [ ] Text in messages can be selected and copied (Ctrl+C). Right-click shows no browser context menu.

## Keyboard: no map shortcuts while typing

With the chat input focused (docked in the flyout), type a sentence that contains the pause key letter, `1`-`9`, tool letters and Page Up/Down. Also press Ctrl+Z and Ctrl+Y.

- [ ] The session does not pause or unpause.
- [ ] No tool changes and no PartyDock player is selected.
- [ ] No undo or redo happens on the map (Ctrl+Z only undoes text in the input).
- [ ] After clicking on the map, the shortcuts work again.
- [ ] The same in the pop-out: typing there never reaches the map window.
- [ ] In the flyout and the pop-out, typing works normally: letters (including the pause key letter), Backspace, Left/Right arrows, Ctrl+A, Ctrl+C and Ctrl+V in the input.

## Hosting lifecycle

- [ ] Stop hosting while the chat is open: the flyout closes (the rail button hides), and a popped-out chat shows the placeholder.
- [ ] Host again (same or another campaign): the chat reconnects with the new session's history. Changing the hosted campaign while hosting replaces the log.
