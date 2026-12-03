# DC1 gap table: DM JavaFX chat -> embedded browser chat (historical; the native chat it compares, ChatPanel/ChatCards, was deleted in DC5)

Legend for "work": none | role-gate (exists, hide/adapt for DM) | port (logic exists in Java, must be written in TS) | endpoint (new server auth/route/WS path) | bridge (JS<->Java via JSObject)

Abbrev: CP = src/main/java/dmmt/ui/ChatPanel.java, CC = src/main/java/dmmt/ui/ChatCards.java, APP = src/main/java/dmmt/DungeonMasterMapToolApplication.java,
OSS = src/main/java/dmmt/online/OnlineSessionServer.java, OSC = src/main/java/dmmt/online/OnlineSessionController.java, chat.ts / app.ts = web/src/...

| # | Feature | DM today | Browser today | Work |
|---|---------|----------|---------------|------|
| 1 | Transport | in-process: OSS.deliver -> Host.dmMessage (OSS:6965) -> OSC.dmMessage FX thread (OSC:1030-1070) -> CP.onMessage (APP:12314) | WebSocket /ws, cookie login, `chat`/`roll`/`chatUpdate`/`chatDeleted`/`rollUpdate`/`cardStock` (app.ts:1256-1326) | endpoint: DM WS identity (no DM client exists; onConnect OSS:5849 only player cookie or dm-sheet grant impersonating owner) |
| 2 | Visibility filter | public + whispers to/from DM (OSS:1286-1300, 6965); never player<->player whispers | per player (OSS:1089-1094, 6956-6963) | endpoint: DM client must use the DM filter, not a playerId match |
| 3 | History on open | dmHistory(200), capped 300 (APP:1864, CP:74,185) incl. `dmActions` summaries | snapshot.chatTail = 50 (OSS:1090), cap 300 (app.ts:1541) | endpoint: DM history (200) incl. secretReal + dmActions; snapshot is map-bound and not wanted |
| 4 | Plain message, avatar initial/portrait, sender "Gamemaster", HH:mm time | CC:472-511 (portrait via local file path, APP:1880-1886) | chat.ts:241-255 (portrait via /a/...img, needs asset registered: OSS:1093 registerChatArtwork) | none (verify /a/ registration for DM history entries) |
| 5 | Whisper label "Whisper to X" | CC:335-342 | chat.ts:265-268 | none |
| 6 | Emote | style only CC:308,333 | chat.ts:257 | none |
| 7 | Roll card: dice tiles, Hope/Fear, kept/discarded, modifier, x2(all), total, title, reaction suffix | CC:771-903 | chat.ts:134-202 | none |
| 8 | Roll breakdown disclosure + per-row source hover | CC:942-1000 | chat.ts:184-200 (`details`) | none |
| 9 | Disclosure state kept across updates/recycling | CP:79,106-129,294-305 | breakdown `open` copied (app.ts:1586-1589) | none (minor: only roll-breakdown) |
| 10 | Duality outcome badges, Difficulty success/failure, critical highlight | CC:882-897, 905-928 | chat.ts:125-132,170-178 | none |
| 11 | deathResult line (adjusted Hope / Recovery) | NOT shown | chat.ts:179 | none (browser is richer) |
| 12 | featureRoll consequence | CC:898-900 | chat.ts:181-183 | none |
| 13 | automationRolls ("Rolls" disclosure on action reports) | NOT shown | chat.ts:229-235,316 | none (browser richer) |
| 14 | DM secret roll real values (`secretReal`) + note "players see ?" | CC:772-878 | stripped by playerView (OSS:1439) and never rendered | endpoint (send secretReal to DM client only) + port (render real values + note) |
| 15 | Rest / damage / action / system (scene end, new session) / help-ally / reaction-prompt cards | CC:304-470,578-632 | chat.ts:256-331 | none |
| 16 | Source preview (hover + keyboard focus, Esc closes) | CC:386-400 via Icons.sourcePreview | chat.ts:13-59 (positions against `.sidebar`) | none (check positioning in narrow WebView w/o `.sidebar`) |
| 17 | Markdown in source/shared text | CC:521-570 | daggerheart/rich.ts | none |
| 18 | Shared item/feature/domain/weapon/armor/gold cards, badges, sections, item icon | CC:644-763 (ItemIconView) | shared-cards.ts:99-197 | none |
| 19 | Transfer-offer stock "N remaining of M offered", live refresh | CP:351-360, CC:722-760; backend cardRemaining in-process (OSC:1094) and cardStock listener (APP:12317) | GET /api/chat-cards/{id} (api.ts:304) needs player auth (withSheetOperation) + `cardStock` WS msg | endpoint (allow DM token on stock GET) |
| 20 | Grab / Grab all buttons on offers | none (DM cannot grab) | shared-cards.ts:151-168 | role-gate (pass no onGrab -> buttons render disabled; better hide) |
| 21 | Player roll/rest/action buttons (Spend Hope, rerolls, rewards, death moves...) | none; instead read-only "Player actions (n)" footer from chatActions reports (CC:229-302, CP:198-208, OSS:6005-6021, 1296) | rollButtons per own sheet (app.ts:1548-1571, rollbuttons.ts:403) | role-gate (no rollActions for DM) + port (dmActions footer, `chatActions` live msg) |
| 22 | chatActions reporting to host (players report their button labels) | n/a | ChatActionReports (chat-action-reports.ts), hello.chatActionReports | role-gate: DM client must NOT report |
| 23 | Delete message for everyone (trash button in header) | CC:500-507, CP:373-378 -> OSS.dmDeleteMessage (OSS:1344) | none | port (button) + endpoint (DM-only WS/HTTP delete) |
| 24 | Composer: send text | CP:413-436 | app.ts:487-527 | none |
| 25 | Recipient picker | Everyone + connected players (APP:1895-1899), refreshed on open | Everyone, Gamemaster, other players, offline marker (app.ts:1609-1624) | role-gate (drop "Gamemaster", list all players) |
| 26 | /r, /roll | CP:427-431 -> dmRoll (OSS:1381) | `/roll`/`/r` -> WS roll (app.ts:520-522) | endpoint (DM roll path = dmRoll semantics) |
| 27 | /sr, /secret + secret-roll toggle (persisted `ui.chat.secretRoll`, AppSettings:144,972) | CP:84-85,161-164,427-431 | none | port (commands + toggle; persistence via bridge or localStorage) |
| 28 | /reaction <Trait> (public reaction prompt) | CP:419-421,446-464 -> OSS.dmReactionPrompt (1313) | none | port + endpoint |
| 29 | /gold <n> (gold transfer offer, optionally whispered) | CP:423-425,438-477 -> OSS.dmOfferGold (5638) | none | port + endpoint |
| 30 | /em emote | not supported | chatCommand.ts (needs an own actor) | role-gate (hide for DM) |
| 31 | Inline error/status line | CP:491-495 | toast | none/role-gate |
| 32 | Jump to latest + auto-scroll when at bottom | CP:83,143-148,316-331,362-371,380-395 | app.ts:165-168,479-482,656-669,1575-1606 | none |
| 33 | Unread dot on rail button; mark read when flyout opens / pop-out focused | CP:86,176-179,196-257,270-273; APP:1905-1910,2050,419-421 | setChatUnread on sidebar button (app.ts:649-653,1539) | bridge (JS -> Java unread flag; Java -> JS markRead/scroll) |
| 34 | Docked flyout (rail section, width 320, full height) | APP:1902, 2038-2050 | n/a | new Java: host WebView in ControlSection |
| 35 | Pop-out to own Stage (380x640, min 300) and "Bring it back" | APP:391-424 | browser has its own popouts (popout.ts) | Java: reparent WebView between scenes (verify no reload) |
| 36 | Hidden via settings (`online.chat`) & only while hosting | APP:2501-2502 | n/a | none (keep in Java) |
| 37 | Hosting start/stop: reload / clear | APP:6500-6503 | reconnect logic in net.ts | Java: load/unload URL on host change (like CompendiumWindow.syncSession) |
| 38 | Adversary statblock roll -> chat (uses secret toggle) | APP:10197-10207 -> CP.rollFromAdversary (CP:259-264) | n/a | port: Java-side secret flag (keep setting in Java and mirror into page), call OSC.rollDice directly |
| 39 | Adversary feature link, compendium "link in chat" | server-side (OSC shareAdversaryFeature, OSS /api/dm/compendium/link) | renders as shared card | none |
| 40 | Keyboard: Enter sends; global DM shortcuts suppressed while typing | TextField -> TextInputControl guards (APP:946-990) | Enter sends | Java: add `chatWebView.isFocused()/containsFocus` to all 3 key guards, else typing triggers pause key / tools / PartyDock numbers |
| 41 | Drag & drop inventory -> share card | none | app.ts:538+ (INVENTORY_DRAG) | role-gate (irrelevant for DM) |
| 42 | Context menu / copy | none (Labels not selectable) | browser text selectable; WebView context menu disabled in CompendiumWindow | none (gain: text selection/copy) |
| 43 | Sounds / notifications | none | none for chat | none |
| 44 | Offline / no session | empty list; commands return "Not hosting." | n/a | Java: show placeholder instead of WebView when not hosting |
| 45 | Clear / history filter | none | none | none |
| 46 | Links to sheets/tokens/map from cards | none | none | none |
