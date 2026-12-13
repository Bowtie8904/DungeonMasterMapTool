# Online Play

Online Play lets the DM host a browser session for players. It is separate from DM Link, which lets another DM control the desktop app over a LAN.

1. In the desktop app, open the **Online Play** tab (globe icon at the right of the left sidebar tabs) and start a session.
2. Create player accounts and share the session address with your group. Use a password for every account that can be reached by other people; passwordless accounts can be claimed by anyone who can reach the session.
3. Stop the session when the game is over. The server does not start until you explicitly start it.

![Online Play tab while hosting](images/online-play-panel.png)

While a session is hosted, the DM view adds the online tools to the icon rail (chat, measuring, compendium, handouts and [effects](#effects)), the Fear tracker, countdowns and the connected players list:

![DM view while hosting](images/dm-view-online.png)

Beside the Fear tracker, **Short rest** and **Long rest** roll the GM's Fear for a rest: 1d4 for a short rest, and 1d4 plus
one per connected player without an active testing character for a long rest. The Fear is added at once and the roll is
posted in chat.

## The player's browser

Players open the session address, pick their player and enter its password:

![Player login](images/player-login.png)

The map fills the page, with drawing, measuring and ping tools on the left and the sidebar (chat, my actors, notes, compendium, files, dice presets and settings) on the right:

![Player browser view](images/player-browser-view.png)

Rolls, damage and used actions appear as cards in the chat:

![Player chat](images/player-chat.png)

Each player can hide kinds of messages from their own chat in **Settings > Chat** (see all, see mine or see none per kind, for example party inventory moves or damage rolls); everyone else still sees them. See the [chat filter](SETTINGS.md#browser-local-preferences-not-in-the-settings-file).

Double-click a character in **My actors** to open its sheet:

![Character sheet](images/character-sheet.png)

The compendium lists every catalog entry by category:

![Compendium](images/compendium.png)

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

## Party inventory

Each hosted Daggerheart campaign has one shared party inventory with gold, items and equipment (carried weapons and armor). Everyone sees the same contents, and changes show up for everyone at once.

- **Opening it:** players use the **Party inventory** button next to the **Gold** card on their sheet's **Loot** tab. The DM uses the **Party inventory** button above the party list while hosting.
- **Filling it:** the DM adds compendium entries with the compendium's **+** button and the **Party inventory** choice (armor, weapons, items and consumables). On a transfer offer in chat, players and the DM can use **To party** to move units from the offer into the party inventory. Players can also drag an item from their sheet onto the party inventory window. Anyone can add a custom item with **+**.
- **Editing:** players and the DM can change gold and quantities, delete entries and post entries to chat. Rows look like the sheet's: items open to show their description, and equipment shows its badges and feature.
- **Taking things out:** players use the take button on a row (or next to the gold) to move it into their active character, choosing the quantity when there is more than one. Nothing can be used, equipped or attached from the party inventory, and players cannot offer its entries for transfer. The DM can offer them for transfer like a character's items, and players grab them as usual.
- **Chat:** every take and put by a player (taking out, dragging in from the sheet, **To party**) posts a party inventory message under their character: a teal card with **Put in** or **Taken out**, who → the party (or the party → who), and the item with its quantity and rarity or tier colour, or the gold amount. The DM's **To party** and compendium adds post the same message from the Gamemaster. Edits in the window (gold, quantities, deleting), custom items and grabbing from a party offer stay silent.
- **Quantities:** every quantity dialog (offer, grab, take, put, **To party**) has a slider under the number, for large amounts.
- **Dragging to chat:** dropping a loot or equipment row from a sheet on the chat makes a transfer offer to the chosen recipient, like the row's transfer button: with more than one unit it asks how many (all by default).
- **Offer messages:** a transfer offer is a chat message of its own, like the party inventory message: a teal **Transfer offer** banner, the item, the remaining count with the buttons, and under them a **Taken** list of who took how many (one row per receiving character, or the party for **To party**; taking again adds to that row). The list appears with the first take.
- **DM compendium offers:** on armor, weapon, item and consumable rows the DM compendium has a transfer button (next to the chat link). It asks how many units to offer (1 to 99, stepper with slider) and posts a public transfer offer from the Gamemaster. Players grab units into their characters or move them **To party** until the offered quantity is used up; the units come from no sheet. The DM can cancel it from the DM chat page. Handled by `POST /api/dm/compendium/offer` (`{category, entryId, quantity}`, DM compendium bearer).
- **Cancelling an offer:** whoever made a transfer offer sees **Cancel offer** on it instead of **Grab** and **Grab all** (the DM on their own offers too). Clicking it cancels at once: nobody can grab from it or move it **To party** any more; units already taken stay where they are. The card then reads **Offer cancelled** with its buttons disabled.
- **Limits:** a party row holds up to 99 units of anything. Taking into a character keeps the sheet's limits (for example 5 of a consumable).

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
- The DM's panel on the map also shows the hidden Difficulty. Its ✓ and ✗ buttons set a result, **Use Difficulty** goes back to the host's judgement, and **End reaction roll** closes it.
- Reaction rolls end at the end of the scene and on New Session. When a reaction roll ends, also when a new prompt replaces it, its chat prompt is deleted from every chat. The rolls made for it stay in chat.

## Group Action Rolls

The DM starts a group action from the DM chat with `/group <trait> <difficulty>`, for example `/group agility 14`. Every roll of the group action uses that trait, and the Difficulty stays hidden from the players. The Difficulty is optional: without it, the DM sets each support result. `/group end` ends the running group action. Only one group action runs at a time.

- Chat shows a **Group Action Roll** prompt. While the group action runs, it offers **Support** and, while nobody leads, **Lead** for each of the player's characters that takes no part yet. The same buttons are on the Group Action Roll panel at the top of the map, above any Tag Team Roll. Every player sees the panel.
- **Support** opens the reaction roll of the requested trait at once. The roll joins the group action as a support roll: no Hope or Fear, no Help an Ally, and a critical counts as a success. Each character supports once.
- **Lead** makes the character the leader. A character that supported cannot lead, and a leader cannot support. The leader's player then gets **Roll lead**, for example **Roll lead (Agility, +1)**, and **Step down**. Roll lead opens the action roll of the requested trait. The bonus is +1 for each support roll that succeeded and -1 for each one that failed, and the roll breakdown lists each judged supporter with their +1 or -1.
- The lead roll is a normal action roll with a **Group action** badge (support rolls get a **Group support** badge). It gives Hope or Fear and counts for countdowns as usual, and allies can Help an Ally on it. It ends the group action. A support roll made after the lead roll does not count.
- The panel shows the leader and each support roll (its trait and total) with its Success or Failure (or **Waiting for the GM**), and the current bonus. The DM's panel on the map also shows the hidden Difficulty. Its ✓ and ✗ buttons set a result, **Use Difficulty** goes back to the host's judgement, and **End group action** ends it without a lead roll.
- Group actions end at the end of the scene and on New Session. When a group action ends, by its lead roll or otherwise, its chat prompt is deleted from every chat. The rolls made for it stay in chat.

## Physical dice

With **Physical dice** on (the checkbox in the session card of the Online Play tab, on by default), rolls tumble as 3D
dice over the map for every player, and the roll card appears in chat once the dice have stopped (the chat shows nothing
while they roll). The numbers are printed on the dice from the start: the result is the face that ends up on top, and
the dice of different players knock into each other.

- **Which rolls:** every roll with d2, d4, d6, d8, d10, d12 or d20 dice (at most 20 at once): player and DM rolls, rolls from
  the detached character sheet, automation (potions and other consumables, feature actions, rolls to keep or lose an
  effect, after-roll rerolls and added dice), rests and rest Fear, damage reduction, the companion's rescue, death moves,
  Reloading and Experience refunds. The result (card, report, sheet change) appears once the dice stopped. Other dice
  sizes are rolled at once.
- **Dice that depend on earlier dice** (Combo Dice, rerolling low dice, exploding dice, bonus dice for ones) are thrown as
  follow-up throws by the same roller: first every die that is always rolled (the damage dice and the first two Combo
  Dice), then, once those stopped, the dice the rule asks for because of them (another Combo Die, the rerolls, the extra
  dice), and so on. The card appears after the last throw stopped; the dice shown are the dice counted
  (`PhysicalDice.stage`). If a follow-up cannot be thrown (no faces in time, table turned off, too many dice), the host
  rolls the rest at once.
- **Dice a page rolls for itself:** browser code asks the host with `throwRequest` and gets the faces in `throwResult`
  (`web/src/dice3d/physical-roll.ts`, `rollFaces`); host code uses `DiceThrowService.throwDice`, and HTTP actions hold their
  answer until the dice stopped (`throwForRequest`). Code that runs more than once for one action (previews, re-staging,
  retries) reuses the faces of its first run instead of throwing again.
- **Coins:** a d2 is a coin with 1 and 2 on its sides (`/coin` and `/coins` are [dice presets](#dice-presets) printing
  their side arguments, Heads and Tails by default; `/coins` takes the number of coins first, 2 by default). Coins are flicked rather than thrown: they start flat, fly slower and higher and flip end over end (`DiceTable.spawn`). A coin
  that ends on its edge counts as cocked and gets a nudge; its rim is never read.
- **Side texts:** a die of a [dice preset](#dice-presets) prints its side texts instead of the numbers (`faces` on the
  die in `diceThrow`, one per side), drawn smaller when they would not fit (`WORD_WIDTH` in `look.ts` and
  `DiceProjection`). Hidden dice never carry them.
- **Secret and whispered rolls:** players see the DM's secret dice tumble with `?` faces; dice of a whisper show `?` to
  everyone outside it.
- **Hope and Fear light:** once a duality roll's dice stop, a soft halo glows under the deciding die: gold under the Hope die
  for a roll with Hope, purple under the Fear die for a roll with Fear, gold under both on a critical (with a short burst of
  rays). Dice whose numbers a viewer does not see never glow. The DM view and the player screen show it too (`glowLook`,
  mirrored by `DiceProjection.glow`).
- **Each player's settings** (Settings > Dice designs): **Show 3D dice** (off: nothing is drawn and no 3D graphics are loaded; the
  dice still roll in the background, so results stay the same for everyone), **Quality** (Low: no shadows, plainer
  edges), **Roll dice over windows** (off by default: the dice roll below character sheets, notes and handouts; on: over
  them, still below menus and dialogs), and **My dice**: a design for the Hope die, the Fear die and all other dice, edited
  beside a live preview column of all three that stays in view while the controls scroll (click a die to edit it): presets, body, number and edge colours, Matte, Glossy, Metal
  or Glass, a generated body texture (Solid, Gradient, Marble, Wood, Stone, Nebula, Flakes, Swirl or Scales) with its
  pattern colour, strength and variation ("New pattern"), the number font (Sans, Serif, Medieval or Road Rage) and
  Randomise. The editor warns when the numbers are hard to read on the die. Textures are a solid 3D pattern in die space
  (`web/src/dice3d/view/texture.ts`), so they run across face edges without seams. Medieval (Pirata One) and Road Rage
  are bundled in `web/public/fonts` (Pirata One under the SIL Open Font License; Road Rage by Youssef Habchi is free
  for personal use only, see `RoadRage-README.txt`). Everyone sees a player's dice in that player's
  design, except Help an Ally dice: each is thrown with the roll but in the "other dice" design of the player owning the
  helper character (the roller's design when the DM owns it; `HelpAllyRules.helperDice`); the DM's desktop app draws textured dice in their body colour, with the design's number font (`DiceFonts`
  loads the bundled fonts from the web client on the classpath).
- **Dice sounds:** every die hitting the table, a wall or another die makes a short sound, generated in the browser to sound
  like resin dice on an oak table: a warm "tock" on the table, a bright click between dice, a hollow knock on a wall,
  higher for small dice, with small edge rattles after a hard landing. Every die sounds the same whatever its finish. **Dice volume** (Settings > Audio,
  always listed) is the player's own and independent of the music and ambience the DM plays; turning sound off under Audio mutes the dice
  too. Sounds play with 3D dice off as well, but not while the page is hidden (minimized or a background tab): the browser
  throttles its timers there, so the dice step in bursts that would play many impacts at once. The sound source is behind `DiceSoundSource` (`web/src/dice3d/sound/`), so
  recorded sound files can replace the generated sounds.
- **The DM view and the player screen** show the dice too, drawn flat from above over the whole table, with their sounds
  at the DM's own dice volume. The DM app simulates the dice itself (`dmmt.app.dice.LocalDiceTray`): the browsers' physics
  ported to Java (`dmmt.app.dice.physics.TraySim`, a line-by-line port of `sim-engine.ts`) on Rapier's WebAssembly, fed
  every throw the host hands the DM app (`OnlineSessionServer.Host#diceTray`). The WebAssembly runs as native code with Wasmtime on Windows x64
  (`WasmtimeEngine`: the official Wasmtime C API release, pinned by version and checksum in `pom.xml` and bundled in the
  jar by the Maven profile `wasmtime-windows-x64`, called through Java's foreign function API; about 0.1-0.4 ms per tick
  while dice roll, within about 2x of the browsers), and in pure Java with Chicory everywhere else or if Wasmtime cannot
  load (`ChicoryEngine`; about 5x slower). `-Ddmmt.dice.engine=chicory|wasmtime` forces one. It loads in the
  background when hosting starts (Wasmtime compiles the module in about 3.5 s; Chicory takes about 4 s, about 1.5 s with
  its compiled code cached in the temp folder) and runs while
  the DM view or the player screen shows dice and **Simulate dice in the DM app** is on (`online.dice.simulateInDmApp`,
  default on; off, the DM app uses no CPU for the dice and always takes a player's stream, see below); a tray started mid-roll re-simulates the throws of the last 40 s, so it
  catches up with the browsers. On a background thread it steps up to host time, one tick at a time while dice are in
  it, and the DM app plays the ticks 400 ms behind host time. The JVM runs our own build of Rapier
  (`src/main/resources/dice/rapier_wasm3d_bg.wasm`, made by `tools/rapier-jvm-spike/rapier-build/build.sh`): the same
  source as the browsers' npm package with the solver split into smaller functions, which the JVM can compile;
  `TraySimParityTest` checks that both engines compute every frame of recorded browser scenarios bit for bit (Wasmtime
  where it is available) (regenerate the
  fixture with `tools/rapier-jvm-spike/record/reference.ts` when the browser sim changes).
  With that setting off, until that physics is ready, or if it fails to load, one player page streams its tray instead: while the DM app wants
  a stream (`DmDice.wantsStream`) and the table has physical dice on, the
  host picks one map page that reported `diceReady` and sends it `diceStream` (on), preferring a visible page (a ready page
  sends `diceReady` again with `visible` whenever it is hidden or shown, because the browser throttles a minimized or
  background page's timers); that page sends the dice's positions,
  rotations and fading every 4th tick, with the impacts since, in `diceFrames` batches of about 100 ms (a hidden page
  sends what its 250 ms timer stepped), and one empty frame once its tray is empty. The host accepts frames only from that
  page, checks them and hands them to the DM app; when the page leaves, stops being ready or is hidden while another ready
  page is visible, that page takes over. Once the DM app's own physics runs, it ignores streamed frames and the stream
  stops. The DM view
  shows the numbers of secret and whispered dice with a dashed gold ring; the player screen shows them as `?`. Detached
  character sheets have no tray and never stream.
- **How the dice stay the same everywhere:** the host gives each throw a start time slightly ahead (enough for the slowest
  player's connection) and each die's start position, rotation and speed. Every browser runs the same deterministic physics
  (Rapier's deterministic build) on fixed steps of host time, fitting in a throw that arrived late by rewinding. The
  roller's browser reports the faces and the host posts the roll with exactly those faces. If the roller leaves, another
  player's report counts; if no report arrives within 15 seconds, the host rolls the dice itself.
- **Who reports, and when a roll is thrown at all:** a player's roll is thrown while a page of that player simulates the
  dice, and their own report decides it. A DM roll has no roller page: it is thrown while any player page simulates or
  the DM app's own tray runs (`Host#dmDiceReady`: hosting, the DM view or the player screen shows dice, the physics
  loaded), and the first report decides it; the DM app reports the faces its tray reads (`OnlineSessionServer.dmDiceResult`,
  reporter `dm-app`), so DM rolls are physical with no player connected. A DM's sheet view of a player's character is
  thrown while that player's page simulates (their report decides) or, with the player away, while the DM app's tray
  runs (the first report decides). For a player's throw the DM app's report counts only once the roller left. Otherwise
  the roll is instant.
- **Code:** host `DiceThrowService`, `PhysicalDice` and `dmmt.online.dice` (`ThrowBook`, `DiceTable`); browser
  `web/src/dice3d/` (`sim*.ts` physics, `view/` three.js drawing and the design editor, `tray.ts` wiring, `frame-stream.ts`
  the stream to the DM app, `geometry.ts` dice shapes and numbering, `constants.ts` shared with `DiceTable`); DM app
  `dmmt.app.dice` (`DmDice`, `LocalDiceTray`, `DiceFeed` playback) and `dmmt.app.dice.physics` (`TraySim` and its
  constants mirror `sim-engine.ts`, `sim-world.ts`, `sim-state.ts`, `sim-impacts.ts` and `constants.ts`: change them
  together; `RapierWorld` and `RapierModule` stand in for Rapier's TypeScript layer and its wasm-bindgen glue).

## Dice presets

Dice presets are chat commands the DM and the players define, such as `/forage`: a set of dice, optionally with texts or
items on their sides, and an optional report sentence. Players open them in Settings > **Dice roll presets** (below
Dice designs); the DM has a dice button below the Chat tab on the DM controls rail while hosting
(`online.presets`), which opens the same page (`/?dm-presets=1#<DM chat token>`) in a map window like the compendium. The
editor is a dialog laid out like Settings: title and close button on top, Cancel and Save in a footer that stays in view.

- **Who may change what:** everyone sees every preset and creates new ones. A player edits and deletes their own; the DM
  edits and deletes all of them (a player's preset stays theirs). Others' presets can be duplicated as one's own.
- **A preset:** a command (letters, digits, `-` and `_`, up to 24, not a built-in command: `r`, `roll`, `sr`, `secret`,
  `em`, `gold`, `group`, `reaction`, nor another preset's), a name (the card's title), up to 9 numbered arguments with
  defaults, up to 12 die rows and an optional report text. A die row is a group of identical dice: a name, a count (1 to 20,
  or an argument such as `{2}`), a size (d2, d4, d6, d8, d10, d12, d20) and either numbers or one text per side. A side text
  may use the arguments (`{1} herbs`); a blank side prints its number. A side can instead be an **item**: the name of a
  weapon, armor, item or consumable of the compendium (the editor suggests them, and the host checks and spells them as the
  compendium does). At most 20 dice in total.
- **Typing one:** `/forage` rolls with the defaults; `/forage "dark swamp" 2` passes arguments (separated by spaces, a phrase
  in quotes). The composer suggests commands while a `/` and part of a command are typed. The list is pushed to every page
  (`dicePresets`), so the browser recognizes a preset without asking the host; it sends `{type: "roll", preset, args}`
  (the DM chat: `dmRoll` with `preset` and `args`, where the secret-roll toggle applies), and the host resolves it
  (`DicePresets.resolve`) and throws its dice like any roll. The section's **Roll** rolls with the defaults.
- **The card:** a special message (like the party inventory cards): a "Dice preset" banner with the command, the preset's
  name. A preset of numbers alone without a report text is shown as an ordinary roll (dice,
  total and breakdown) titled with its name, under the same banner. With a report text the card shows only that
  sentence: arguments as `{1}`, die rows by name (`{find}`, any case); a row of numbers gives its total, a row of texts the
  side that came up ("A", "A and B", "A, B and C" for several dice). Without one it lists each row: its texts, or the total
  of its numbers with the single dice. Dice in one row add up; separate rows never do. Roll message: `preset`
  (`PresetCard` in `web/src/dice-presets/model.ts`); a DM secret roll keeps it in `secretReal`.
- **Items:** an item a die came up with is an [item link](#item-links) on the card (in the sentence or the row), which
  only the player who rolled claims.
- **The file:** `dice-presets.json` in the campaign's folder (`dmmap-campaigns/<id>/`), one per campaign; a new
  campaign's file starts with `/coin` and `/coins` (owned by the DM; their name, row, arguments and report come from the
  `dicePresets.coin.*` and `dicePresets.coins.*` texts when the file is written). It is read once and kept in memory, so typing a preset never reads
  the disk. Hand edits are picked up within a few seconds and reach everyone; a file with an error keeps the last good
  presets active and blocks saves until it is fixed (the DM's page names the problem). Format: `{"presets": [{command,
  name, owner, arguments: [{name, default}], dice: [{name, count, sides, faces?: ["text" | {"item": "name"}]}], report?}]}`
  (`owner`: a player id or `dm`).
- **Host API:** `GET /api/dice-presets` (the list), `POST /api/dice-presets` (`{preset, previous?}`: create, or replace the
  preset with the command `previous`), `DELETE /api/dice-presets/{command}`, `GET /api/dice-presets/items` (the names an
  item side may use). Players use their cookie, the DM page the DM chat token. Texts: `dicePresets.*` in `texts.json`.

## Effects

The DM gives buffs and debuffs to player characters in the **Effects** window (`online.customEffects` on the icon rail
while hosting, `DmEffectsDialog`). It has two tabs:

- **Apply**, in three steps: choose an effect from the campaign's presets (search, All/Buffs/Debuffs), choose who gets it
  by clicking character tiles (portrait, character and player name; dots show the DM effects a character already has;
  **Whole party** selects every enabled player character), then **Apply to N**. A character who already has an effect of
  that name gets it refreshed (the tile says so): the old instance is replaced. **One-off** builds an effect for this time
  only, without saving it.
- **Active** lists the DM effects running now, grouped by effect (who has it, uses left) or by character; the ✕ on a chip
  removes it from one character, **Remove from all** from everyone who has it.

Every apply or removal shows a short message with **Undo**, which puts back each touched character's DM effects as they
were (`OnlineSessionServer.setDmEffects`, one transaction).

**Presets** are made on the window's editor page (**New preset**, or the pencil on a preset): a name, Buff or Debuff, an
optional token icon (the custom condition icons; while the effect lasts it shows on the character's tokens like a custom
condition, through the effect's `onlineCondition` link, and removing that condition from a token ends the effect), the
rules as sentences (change a stat; change rolls; a bonus the player can choose, optionally costing Hope or Stress, with
advantage or ticked by default under "More options"; change damage taken; a button on their sheet; a note), how long it
lasts (until removed, end of scene, any rest, short rest, long rest, end of session), an optional use limit and what spends
a use, and an optional description. A description is the DM's own wording of what the effect does: its text replaces the
list of rules and notes (the sheet still shows the modifier badges, such as `evasion +1`, and any sheet buttons). The Effects window
lists a described preset or running effect by its description too. A preview shows what players will see. **Save and choose who** saves and returns to step
2 with the preset chosen; Duplicate and Delete are in the footer. Editing a preset doesn't change effects already applied.

- **The file:** `effect-presets.json` in the campaign's folder (`dmmap-campaigns/<id>/`), one per campaign, so it can be
  copied to another campaign or edited by hand (the folder button beside **New preset** shows it). The window reads it each
  time it opens, and again before saving, so hand edits are kept. An entry with an error is listed with its problem (it
  can't be applied; clicking it opens the editor) and is written back unchanged; a file that is not valid JSON blocks
  saves until it is fixed. Format: `{"version": 1, "presets": [{id, name, kind, iconId?, until, text, uses?, consumeOn?, parts}]}`,
  where everything but `id` is the effect definition `DmCustomEffects.create` builds the effect from
  ([DM custom effects](AUTOMATION_V2_SCHEMA.md#dm-custom-effects)); `EffectPresets` reads and writes it.

## Item links

An item a chat message came up with is a link in it: an item side of a [dice preset](#dice-presets) roll, or an item outcome
(`{"item": "<name>"}`) of a downtime move's table (`restConfig.table`, docs/AUTOMATION_V2_SCHEMA.md), such as the Potioncraft
Kit's ingredients, on the rest report's line. Only the player who sent the message (its `fromId`: who rolled, who rested)
clicks a link to claim the item into one of their characters (asked when they have several), once, as the DM's compendium
"add" would; everyone else, the DM included, sees the name, struck through with who claimed it once it is claimed.

- **Messages:** a preset roll keeps its items in `preset.items` (`claimedBy` sent as `rollUpdate`). A report keeps them in
  `itemLinks: [{line, name, claimedBy?}]`, `line` indexing the message text's lines (sent as `chatUpdate`); the chat links
  the last occurrence of the name on that line (`web/src/item-links.ts`). The rest dialog names the report lines' items
  (`[{line, name}]` from `rollRestTable`, `line` counted from the first move line): on the report's chat message
  (`reportItems`, a public short- or long-rest report) or, for a rest the host commits, its request (`result.items`). The
  host keeps only compendium items the line shows, spelled as the compendium does (`ItemLinkService.reportLinks`).
- **Host API:** `POST /api/item-links/claim` (`{id, ts, item, actorId}`: the message, the item's index in its links, the
  receiving character), with the player's cookie. Texts: `itemLinks.*` in `texts.json`.

## Brewing potions

A source whose downtime move declares `restConfig.brew` (the Potioncraft Kit) brews named potions from ingredient items during
long rests (it is a Work on a Project move; the short rest never offers it). The rules are the kit's: each Heal clears 2 Hit
Points, each Soothe 2 Stress, each Empower gives +2 to the next damage roll and each Enhance +1 to the next action or reaction
roll; every Bolster doubles them all again, and any number of Inverts makes them harmful (2d8 direct physical damage per Heal,
marked Stress, penalties). A potion holds at most the character's Proficiency in ingredients and needs at least one Heal,
Soothe, Empower or Enhance. Its countdown is half the ingredients, rounded up; contact or gas doubles the half before rounding.
Its Difficulty is 10 plus the ingredients.

- **Starting:** the move shows **Choose ingredients…** under it, which opens the Brew a potion dialog (`potion-dialog.ts`): the
  name, a stepper per ingredient (only what the character carries, up to the Proficiency), the delivery (ingested, contact or
  gas) and a live summary of the countdown, Difficulty and description. The host checks the name as it is typed
  (`POST /api/potions/check` `{name, recipe}` → `{problem?, match?}`). The rest then goes through the host with the pick's
  `brew` (`{name, recipe: {counts, delivery}}`): the browser leaves the ingredients on the sheet and the host takes them, checks
  the kit, the Proficiency and the name again, starts a campaign countdown "<potion> (<character>)" and records the project in
  `Campaign.potionProjects` (`{countdownId, actorId, name, recipe, difficulty, kit}`, map state `potionProjects`), in the rest's
  transaction (`PotionService.startBrew`). One potion is in progress per character: while it is, the move reads **Work on
  <potion> (<left> of <total> left)** and only rolls.
- **Names:** a name stands for one set of effects (what the potion does, not its recipe: Heal ×2 and Heal + Bolster are the same
  potion). A name used by any potion that exists (a character's or the party's inventory, or one being brewed) cannot be brewed
  with other effects, and no compendium entry's name is a potion name. Once no potion of a name exists, the name is free.
- **Working on it:** after a long rest that brewed or worked on the potion, the action roll dialog opens with "Work on <potion>",
  the Difficulty and a trait select (the player's choice), tagged `potionProject`. When the roll lands
  (`DiceService.completeRoll` → `PotionService.afterRoll`) the host advances the countdown like an SRD progress countdown:
  critical success 3, success with Hope 2, success with Fear 1, failure 0, read against the project's own Difficulty. The roll
  carries `projectProgress: {name, before, after}`, shown as a chip on its card. A later change to the roll does not move the
  countdown again.
- **The countdown:** an ordinary campaign countdown everyone sees. The GM's steps and deletes go through `CountdownService` and
  `PotionService.changeCountdowns`, saved with the sheets and chat in one transaction (`CampaignStore.saveSheetsResultsAndProjects`,
  journal keys `$countdowns` and `$potionProjects`). Reaching 0, by a roll or the GM, removes the countdown and hands out the
  potion; deleting it ends the project and its ingredients are lost.
- **The potion:** a generated consumable (`generated: "potion"`, `potion`: its effects key) carrying its own description and
  automation (`PotionRecipe.inventoryRow`), never refreshed from the compendium. It goes into the brewer's inventory, stacking
  by name, or the party inventory when the brewer already carries 5; a "Potion brewed" action report (`potionBrewed`) says
  where. Its one action follows the delivery: **Drink** applies it to the drinker, **Apply** asks for one character, **Throw**
  makes a Finesse action roll without a Difficulty and then asks who is within Close range (characters with a sheet; the GM
  handles adversaries). Empower and Enhance give one-use effects that the next damage roll, or the next action or reaction roll,
  uses up (penalties cannot be left out). An inverted Heal posts its direct damage as a damage roll every player can take
  (`requestChatRoll.takeDamage`/`direct`: the adversary damage card with **Take damage**, where Armor Slots cannot reduce it).
  Transfers, grabs and the party inventory keep its automation. Texts: `potion.*` in `texts.json`.

## Character automation and older data

Character sheets, the Compendium and the DM tools run all class, feature, card, item and effect automation from the catalog files in `dmmap-daggerheart` (automation v2: rules with triggers and steps). The format is described in [Daggerheart data](DAGGERHEART_DATA.md#automation-rules); the full reference is the [automation v2 schema](AUTOMATION_V2_SCHEMA.md).

- **Old (version-1) automation does not run.** Automation in the retired format (no `rules`) is not converted or run. If a custom card, item, effect or catalog entry still holds it, its actions are unavailable instead of being approximated: the sheet row shows "Its automation is in the unsupported version-1 format, so its actions are unavailable. Rewrite its automation as automation v2 (edit its catalog entry, or remove and re-add it on the sheet).", the browser console names the file, entry and field (`v1-source`), and the host reports the problem when an action of that source is attempted. Everything else keeps working.

## Editing entries while hosting

The hosting DM can edit catalog entries during a session with the entry editor of the DM compendium ([user guide](USER_GUIDE.md#19-editing-daggerheart-catalog-entries)); players and their sheets cannot. After each **Save** or **Save as new**, actions the host runs use the new version at once, and every connected player's compendium and open character sheets refresh with the changed text, numbers and automation without anyone reloading the page; tracks, resources, uses and other sheet state are not reset. Players who are offline read the new version when they open their sheet. A direct edit of an entry file is different: the DM compendium notices it within a few seconds, but players have to reload their open sheets (see [Live catalog links](DAGGERHEART_DATA.md#live-catalog-links)).

The DM's own chat window is a page served by the same session; how it connects is described in [DM chat](DM_CHAT.md).
