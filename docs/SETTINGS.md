# Settings reference (`dmmt-settings.ini`)

This document explains **every entry of the settings file**. Use your browser's or editor's search (`Ctrl+F`) with the
exact key (for example `fog.revealSeconds`) or with a word describing what you want to change (for example *fade*,
*zoom*, *tooltip*, *torch*, *cache*, *click*, *frame rate*). Every entry ends with a **Keywords** line that lists
common synonyms to make searching easier.

## DM chat preference

**`ui.chat.secretRoll`** (default `false`) remembers the DM chat's eye-off toggle (the browser chat shown in a WebView in the DM window) across restarts.
Changing the toggle saves it automatically. When enabled, chat `/roll`/`/r` commands and adversary rolls
are secret; `/secret`/`/sr` always roll secretly without changing this preference.
This is local to the application, not the campaign, and is excluded from DM Link settings snapshots and edits.
The composer uses Send or Enter for roll commands and has no separate Roll button.
**Keywords:** secret rolls, dice, chat, hidden results, remember toggle.

## Online Play browser preferences

**Domain Cards > Loadout > Card/List icons** (default Card) selects the presentation of both Loadout
and Vault. List rows expand to the full card on click or keyboard activation. This preference is saved
on the campaign player account, not on the character, in browser storage or in `dmmt-settings.ini`,
and follows that account across sheets, pop-outs and devices. Embedded DM sheets share a separate
campaign DM preference. Failed saves show an inline error and keep the previous choice.
**Keywords:** domain cards, loadout, vault, compact list, card view, user preference.

Chat names are not a setting: the host uses the first enabled actor assigned to the player, or the account
name when no enabled actor is assigned. The bottom-left overlay shows the account and actor names.

**Settings > Shortcuts** opens a read-only player keyboard-shortcut reference with contextual restrictions.
Dismiss it with OK or Escape. It does not edit keybindings or store any setting.

**Settings > Smooth token movement** (default on) is stored only in that browser's local storage
(`dmmt.smoothTokens`), not in `dmmt-settings.ini`. When on, tokens moved by other players or the DM glide
between position updates instead of jumping; the map redraws only while a token is gliding. Turn it off on
slow devices to show positions immediately with fewer redraws. Movement updates arrive equally fast either way.

**Settings > Show movement distance line** (default on, dmmt.moveLine) is browser-local. While the player drags their
token, a dashed line runs from the drag start to the token with the distance in tiles and Daggerheart range; it
vanishes on release. Turn it off to hide it.

**Settings > Show resources on my tokens** (default off, `dmmt.tokenResources`) is also browser-local. It draws
HP, Stress, Armor and Hope on the player's own tokens, read from that player's own character sheet.
**Settings > Audio** keeps *Enable sound* (`dmmt.muted`, default sound on) and the Master, Music and Ambient
sliders (`dmmt.volume`, `dmmt.musicVolume`, `dmmt.effectsVolume`, default 50%) in local storage as well.

**Settings > Performance** is browser-local and only affects that player's screen. Each switch is independent:
*Show weather* (`dmmt.showWeather`, default on; off hides all weather and lightning), *Reduce weather particles*
(`dmmt.reduceParticles`, default off; caps particles at 300), *Lightning flashes* (`dmmt.lightningFlashes`,
default on), *Light flicker* (`dmmt.lightFlicker`, default on), *Simplified lighting*
(`dmmt.simpleLighting`, default off; light-emitting effects lose their soft glow, which removes the costly canvas
shadow blur) and *Animated effect textures*
(`dmmt.animatedTextures`, default on; off freezes scrolling/pulsing textures).
With nothing animating the map redraws only when something changes.

## Remote-session settings ownership

Open the **Session** tab in the left sidebar to explicitly host or connect; neither opening setup nor
starting the application starts a remote listener or discovery. Connected clients use accepted host settings in memory, without overwriting the client's
standalone `dmmt-settings.ini`. Client edits become requests; values change only after host acceptance.
Disconnecting restores local settings, including local file edits made while the host context was active.
Connection loss pauses host-directed settings edits until an authoritative baseline is restored.

The host-side settings authority validates requests and acknowledges success only after saving on the host.
Per-setting revisions detect conflicting host edits, including a setting changed away and back, while
unrelated changes remain compatible. Ordered commands and a bounded receipt cache prevent retries from
applying twice; expired receipts or a changed host session require resynchronization. Save failures
retain the previous value and return an explicit error. Built-in default text is included in authoritative
snapshots so reloading a file after restoring defaults does not create false conflicts.
`library.folder` and `audio.folder` offer Browse host while connected. This is an authenticated,
on-demand metadata-only browser for A's roots and directories, with parent navigation, absolute host
path input and 128-folder pages. No file contents are exposed and no directories are created.
Listings are bounded to 4096 child directories, 65,536 visited entries and 524,288 name/path characters
per directory, and 131,072 characters per page; exceeding a limit reports an error and allows a
narrower absolute host path. Directory IO runs off A's application thread and the live lease is
checked both before and after reading. Missing/inaccessible folders are explicit listing errors.
Choosing a folder submits the existing validated settings command using the revision captured when
Browse opened; host changes, including away-and-back edits, retain conflict protection. B's INI stays
untouched. Closing the browser cancels pending display; confirming after the settings connection
pauses or changes fails explicitly rather than writing locally. Standalone Browse uses a native
local folder picker. No INI keys are added.

The source-picker directories `import.lastDirectory` and `audio.lastDirectory` remain client-local.
Changes to those directories during a remote context are temporary and are neither sent to the host
nor written to the client's standalone file. Host application settings (including render options and
control visibility) have no separate client overrides. Startup JVM/launcher options remain machine-local.
No new INI keys are introduced. Hosting must be explicitly started for every session.
Packaged Windows hosting checks DMMT-managed private-LAN permission on **Start hosting**.
**Allow private LAN access** requires explicit consent followed by Windows administrator approval.
Rules cover only this executable, selected control/artwork TCP ports and UDP 7074, inbound from
LocalSubnet on Private networks. They persist in Windows Firewall, not the INI or shared settings.
Moving the executable or changing ports may require permission again. **Check access** checks the
selected network profile and effective managed rules; it does not prove end-to-end reachability or
detect every blocking policy. **Remove permission** removes only this app location's managed rules.
PowerShell module-loading progress is suppressed and diagnostic output is kept separate from the
status response; actual command failures still report an error.
Cancellation/errors are shown, and **Host without changes** preserves existing firewall configuration.
No network-profile changes, Public access, router forwarding or permissions for shared Java runtimes
are performed. Other operating systems/development runs require their normal OS network permissions.
The host-session coordinator requires host-approved access and an active connection lease
before exposing settings snapshots or edits. Disconnect keeps retry receipts for reconnection;
revoking access or stopping the session invalidates credentials, leases and command history.
The default connection flow is explicit Discover LAN hosts, select, Request control and approval on A.
No code, copied text or fingerprint confirmation is needed for discovered hosts. Discovery supplies an
unverified session certificate pin; TLS 1.3 matches that exact certificate for control and asset
connections. Names/pins are not independent identity proof: use only on a trusted LAN and approve
expected requests. Advanced manual connection retains separately verified fingerprints and pairing
codes. Both routes rate-limit requests, expire pending approval and withhold data until A approves.
The transport checks application/protocol compatibility before requesting approval,
and bounds control-message sizes and operation deadlines. The code constant `RemoteCompatibility.VERSION`
defines compatibility independently of application builds or packaging; increment it for breaking
remote-interface changes, not compatible fixes or unrelated changes. It is not a user setting.
The connection error shows both compatibility versions and wire protocol versions. Both PCs must
update/restart when upgrading from older releases that used content hashes. The internal connection coordinators
generate an in-memory host identity for each hosting session, route pairing/approval and authenticated
settings requests, reject a second client explicitly and retain exact command identities on reconnect.
Authenticated host artwork/operation errors open a dialog on B with expandable, read-only stack
traces and **Copy details**. Duplicate polling errors do not repeatedly open dialogs. This adds no
INI keys; diagnostics are bounded, exclude raw parser payloads/authentication secrets, and never
require enabling remote work during standalone use. Correct failed artwork on A and reopen the map
to resume synchronization. Library browsing and local import pickers remain usable while workspace
editing is paused; unsafe operations report that they cannot proceed.
Approval/grant delivery is bound to the original protected connection. Private keys, pairing codes
and reconnect credentials are not persisted or exposed through the legacy local API. Host certificates
change when a new hosting session starts; rediscover and request approval again, or copy/verify fresh
details if using the optional manual route.
Discovery never supplies a trusted fingerprint by itself. The setup window remembers only explicitly
submitted non-secret names, addresses and ports in `remote-session/setup.properties` next to the
settings file, never credentials or pairing codes.
The client coordinator bounds queued settings edits and permits one command in flight at a time.
Host responses surface accepted, conflicting, invalid or failed-save outcomes; incoming host changes
do not generate new requests. Connection loss cancels unsent edits explicitly and retains the exact
in-flight command for receipt recovery. A changed session or inconsistent sequence requires fresh
synchronization and reports any unconfirmed command as uncertain, rather than silently replaying it.
Remote settings persistence now prepares and validates on the host application thread, performs disk
IO on a worker and commits accepted runtime values back on the application thread. Concurrent host
edits are reconciled before acknowledgement; polling reads the accepted in-memory state without disk IO.
The internal client workspace lifecycle now drives settings synchronization on application pulses,
refreshes effective control visibility/grid/weather settings, and restores standalone settings on exit.
It pauses workspace edits if the settings connection is unavailable or continuity cannot be verified.
Client mode never starts the local HTTP API using the host's API settings.
Host player monitor choices now come from A's actual screen list, not B's connected monitors.
Screen selection is revision-checked on A; diagonal/tile calibration continues to use the existing
shared player settings. Accepted remote calibration changes refresh the host's controls on an
owner-thread pulse without polling the INI on every frame. Existing `ping.durationMs` and
`laser.trailMs` settings also govern remote pointers; received pings retain the configured lifetime
(up to 60 seconds), and stale laser dots expire independently of the configured trail.
No player/pointer-specific INI keys are added.
The internal remote handout board adds no INI keys either. It shares A's board and presentation,
including A's persistent recent list, while B's persistent recent-handout store remains untouched.
The existing `handout.recentMax` governs A's list and B's recent pane, including zero to disable it.
Remote pastes persist on A; reusing/removing recents is revision-checked and acknowledged after
persistence. Disk failures and conflicts are explicit. List previews are PNG thumbnails bounded to
96 by 144 pixels; full originals are downloaded only when needed by the board. Unchanged heartbeats
do not retransmit the list. PNG preparation/transfer is off-thread, with at most 64 board images, 16,777,216
decoded pixels per image and 33,554,432 decoded pixels across the board, in addition to asset-store
byte quotas. Clipboard source files are checked before decoding; only their first frame is imported.
Disconnect restores B's retained local handouts without changing A's displayed handouts.

The internal Host/Connect setup window and lifecycle now handle manual address/interface selection,
separate control/artwork ports, approval, explicit fingerprint confirmation, reconnect and cancellation.
The Connect tab's Discover LAN hosts action performs a bounded 1.5-second IPv4 multicast search
(239.255.77.84, UDP 7074, TTL 1), with at most 64 results and 256 received datagrams per search.
Only explicit hosting enables the responder; stopping closes and joins it. Discovery contains only
session name, ports, compatibility version and an unverified certificate pin, never pairing codes or credentials. Selecting a result
clears identity verification and pairing input. Obtain those separately from A; discovery is not
authentication. Closing setup or starting a connection cancels a search. Unsupported interfaces,
IPv6-only LANs and blocked multicast use manual details; discovery failure does not stop hosting.
No discovery INI keys, startup scans, automatic reconnection, firewall changes or router changes are added.
Explicitly submitted host/client configuration is stored in machine-local `setup.properties` beside
the remote asset/cache directories, separate from both the shared host settings and standalone INI.
It stores session/client names, the host binding address, the last client destination and both ports.
The bounded file is read only when setup opens and replaced by serialized background writes.
Fingerprints, pairing codes, verification flags, credentials and connection state are never saved.
No saved values start hosting, discovery or connection automatically. Loading does not overwrite
already-edited input; an unavailable saved host interface requires explicit reselection. Corrupt files
or write failures are reported while manual connection remains available. Closing setup clears
pairing input and fingerprint confirmation. No new INI keys are added.
They are not registered in the application menu while library/audio and host device/path integration
remain incomplete. Setup's initial port values are 7072/7073, not new INI settings; neither listener
starts automatically. Copied connection details exclude pairing codes and reconnect credentials.
There is no implicit remote background mode: standalone use does not initialize remote coordinators,
prepare snapshots/artwork or poll remote state. Preparation threads start only for explicitly requested
work and expire when idle; stopped sessions do not continue queued artwork publication.

## Graphics compatibility at startup

The application defaults `prism.maxvram` to `1g` before starting JavaFX, preserving any explicit
JVM override. Windows exports include `java-options=-Dprism.maxvram=1g` in their launcher
configurations. This is a 1 GiB on-demand texture-pool ceiling, not a reservation or Java heap
limit; normal rendering remains GPU-accelerated. It is not an INI setting or a live UI control.
Older exports can use the same line under `[JavaOptions]` in `app\DungeonMasterMapTool.cfg`.

Software rendering is a **launcher option**, not an entry in `dmmt-settings.ini`, because JavaFX
chooses its graphics pipeline before application settings can be changed in the UI.
On Windows, close the application and start `DungeonMasterMapTool-Compatibility.exe` to bypass
Direct3D (`-Dprism.order=sw`). Start the normal EXE again to restore hardware acceleration;
neither launcher changes the settings file. Compatibility rendering may be slower.
See the [Windows graphics troubleshooting guide](INSTALLATION.md)
for configuring an older packaged EXE without a command line.

## Local control API

### `api.enabled`

**Default:** `false`. **Applies:** Live.

Enables the HTTP API for controlling the DM UI from external control devices or local programs without keyboard focus.
The server binds all IPv4 interfaces, allowing phones and other devices on the same local network to send commands.
There is no authentication; only enable it on trusted networks and do not expose it to the internet. The app does
not change firewall settings. Browser-origin requests are rejected; CORS is not enabled.
Switching this setting in Settings starts or stops the listener immediately, without a restart.
Right-click URL copying is available even when the server is disabled, for preparing buttons before enabling it.
Commands and examples are documented in [API.md](API.md).

**Keywords:** external controls, remote control, HTTP, LAN, network, phone, automation.

### `api.port`

**Default:** `7071`. **Range:** `1024` to `65535`. **Applies:** Live.

TCP port for the local API. Copied URLs use an active LAN IP, for example `http://192.168.1.100:7071`.
If no LAN IPv4 address exists, URLs fall back to `127.0.0.1` for use on this computer.
Choose an unused port if another application occupies it. Startup errors appear in the DM status bar; the app keeps
working normally without the API. Port changes switch the listener immediately while enabled; if the new port
cannot be bound, the old listener stays running and the status bar reports its address. Copy command URLs again
after successfully changing the port. Hand edits apply when the DM window regains focus.

**Keywords:** external controls, HTTP, TCP, LAN, IP address, port.

### `api.copyAddress`

**Default:** `network`. **Options:** `network`, `local`. **Applies:** Live.

Selects the address in copied API URLs for controls and maps, including increment/decrement and dropdown index URLs.
`network` uses the computer's LAN IPv4 address (falling back to loopback when disconnected); `local` always uses
`127.0.0.1`, suitable for controls on the same computer. Map discovery URLs use the same choice.
Changing this setting affects the next URL copied without restarting the server. Previously copied URLs are unchanged.
It does **not** make the API local-only: the listener still accepts LAN connections while enabled.

**Keywords:** copy URL, clipboard, localhost, loopback, network, LAN, IP address.

### `api.showUrlOptions`

**Default:** `false`. **Applies:** Live.

Shows or hides the URL-copy actions in right-click menus: API command and key-image URLs on DM controls, and map
switch URLs on library maps. This is only a menu-visibility preference: it does not enable, disable or change any
API endpoint.

**Keywords:** right click, context menu, copy API URL, key image URL, hide API options, URL menu.

## Online play

Settings of the optional Online Play web server (the **Online Play** tab). Nothing listens until you click **Start online session**. Online Play is for players in browsers and is not the DM Link (LAN remote control between two DM machines). See the [Online Play guide](ONLINE_PLAY.md) for connection and tunnel setup.

### `online.characterLightControls`

**Default:** `true`. **Applies:** Live.

Shows the equipped character-light submenu in token right-click menus. Edits affect every token
for the character, across maps. Hiding this menu does not disable equipment lights, manual token
light menus, or the local API.

**Keywords:** torch, character, equipment, light, token, context menu.

### `online.autoPullPlayers`

**Default:** `false`. **Applies:** Live.

When false, opening another map or level in the DM view leaves online players on their current maps until the DM
pulls them; the DM can pull all players or a chosen subgroup. When true, map and level switches automatically pull all
players to the DM's newly opened map.
Token placement is always manual.

**Keywords:** online, players, map, level, switch, automatic pull.

### `online.port`

**Default:** `7080`. **Range:** `1024` to `65535`. **Applies:** Live (next session start).

TCP port of the Online Play web server. Expose it with a tunnel (Cloudflare Tunnel, Tailscale) rather than a router port-forward.

**Keywords:** online, browser, players, web server, port.

### `online.sessionName`

**Default:** `Game night`. **Applies:** Live (next session start).

Session name shown on the player login page.

**Keywords:** online, session name, login page.

### `online.maxPlayers`

**Default:** `8`. **Range:** `1` to `64`. **Applies:** Live (next session start).

Maximum number of simultaneously connected players; further logins are refused.

**Keywords:** online, players, limit.

### `online.audioStreaming`

**Default:** `true`. **Applies:** Live (there is no button for it in the DM view; players opt out with their own mute button).

Syncs the DM's ambient music and sound effects to online players. The host sends only playback state (track, position, loudness-matching gain in dB); browsers download the original hashed audio files from the host and play them locally. Players get an *Enable sound* checkbox and their own master, music and ambient sliders (default 50%) in the **Audio** group of the right-side **Settings** section (logout sits at its bottom). These remain browser-local preferences, independent of the DM's volume. Only original files are served, never the large `files/playback` copies.

**Keywords:** online, audio, music, sound effects, volume.

### `online.campaignsDirectory`

**Default:** empty (a `dmmap-campaigns` folder beside the settings file, next to `dmmap-library` and the other `dmmap-*` folders). **Applies:** Live (next session start / campaign list refresh).

Folder holding campaigns: players (password hashes), actors, actor folders, artwork, fog memory and chat history. Relative paths resolve against the folder of the settings file. Campaigns from the earlier default `campaigns` folder are not moved automatically; point this setting at that folder to keep using them.

**Keywords:** online, campaign, storage, folder, dmmap-campaigns.

### `online.daggerheartDirectory`

**Default:** empty (a `dmmap-daggerheart` folder beside the settings file; in the Windows package the app creates it from
the shipped `dmmap-daggerheart-shipped` folder and updates it after app updates without replacing entries you changed, see
`docs/DAGGERHEART_DATA.md`, "Shipped catalogs and app updates"). **Applies:** Live (read on every compendium request).

Folder with the Daggerheart compendium JSON files (classes, ancestries, armor, weapons, domain cards, consumables, ...) that players browse in the Compendium tab of the online client and that drive sheet automation. Every `*.json` file in the folder becomes a compendium category, so homebrew files can be added next to the shipped ones; the format (automation v2, `"version": 2`) is described in `docs/DAGGERHEART_DATA.md`; files in the older version-1 format are converted when loaded. Relative paths resolve against the folder of the settings file.

Edit the entry files in this directory directly, or let the hosting DM save entries from the Compendium. Malformed files are
reported with the file name and JSON line/column, and other validation problems are logged with the file, entry and
field (see `docs/DAGGERHEART_DATA.md`). The hosting DM's saves (an entry overwritten in place with a backup, or saved as a
new entry; Compendium **Customize copy** saves new armor, weapon, consumable and item copies this way) write these files, so
the directory must be writable for them; stale external edits are rejected.
Catalog changes refresh compendiums and linked sheets without resetting player state or reapplying character-creation
starting stats. Customize copy shares the `online.compendium` hidden-control setting and local API access; it
introduces no separate setting.

**Keywords:** online, daggerheart, compendium, armor, weapons, domain cards, homebrew, dmmap-daggerheart.

### `online.pauseKey`

**Default:** `SPACE`. **Applies:** Live.

Key that pauses and resumes a running online session from the DM view (a JavaFX key name such as `SPACE`, `P` or `F9`; empty disables the shortcut). It is ignored while a text field has focus or a modifier key (Ctrl, Alt, Shift, Meta) is held. While paused, the DM view shows an "Online game paused" banner with a Resume button and players see a non-blocking banner; they cannot move tokens but can keep chatting, rolling and browsing. The local API control `online.pause` toggles pause too.

**Keywords:** online, pause, resume, spacebar, hotkey, shortcut.

### `online.maxImageEdge`

**Default:** `4096`. **Range:** `512` to `16384`. **Applies:** Live (next session start).

Longest edge of map images served to browsers as a single image; larger images are downscaled once and cached.
Images large enough to have a tile pyramid (see `cache.overviewMaxSize`) are additionally streamed to browsers as
full-resolution tiles, so this limit only affects the initial/fallback image.

**Keywords:** online, image size, bandwidth.

### `online.maxMessageBytes`

**Default:** `65536`. **Range:** `1024` to `4194304`. **Applies:** Live (next session start).

Largest WebSocket message accepted from a browser; bigger messages close the connection.

**Keywords:** online, WebSocket, limit.

### `online.changeLogSize`

**Default:** `200`. **Range:** `10` to `5000`. **Applies:** Live (next session start).

Number of recent changes kept so a reconnecting browser receives only the missed deltas instead of a full snapshot.

**Keywords:** online, delta, reconnect.

### `online.maxDice`

**Default:** `100`. **Range:** `1` to `1000`. **Applies:** Live.

Maximum number of dice in a single player roll.

**Keywords:** online, dice, roll.

### `online.loginMaxFailures`

**Default:** `5`. **Range:** `1` to `100`. **Applies:** Live.

Failed logins per IP address and per player before a temporary lockout. Behind a local tunnel such as cloudflared, the client address from the `CF-Connecting-IP` header is used, so one visitor's failures do not lock out everyone else.

**Keywords:** online, login, rate limit, lockout.

### `online.loginLockoutSeconds`

**Default:** `60`. **Range:** `5` to `3600`. **Applies:** Live.

Length of the lockout after too many failed logins.

**Keywords:** online, login, lockout.

## Contents

1. [How the settings file works](#how-the-settings-file-works)
2. [Window and panels](#window-and-panels)
4. [Player screen](#player-screen)
5. [Fog and lighting](#fog-and-lighting)
6. [Frame rates](#frame-rates)
7. [Auto-save](#auto-save)
8. [Text defaults](#text-defaults)
9. [Import](#import)
10. [DM view navigation](#dm-view-navigation)
11. [Mouse and selection](#mouse-and-selection)
12. [Ping and laser pointer](#ping-and-laser-pointer)
13. [Editing, brush and effects](#editing-brush-and-effects)
14. [Lights](#lights)
15. [Time of day](#time-of-day)
16. [Weather](#weather)
17. [Audio](#audio)
18. [Performance mode](#performance-mode)
19. [Storage and caches](#storage-and-caches)
20. [User interface](#user-interface)
21. [Effect textures](#effect-textures)
22. [Other (unknown) keys](#other-unknown-keys)

---

## Background import work

### `work.mode`

**Default:** `session`. **Options:** `session`, `preparation`. **Applies:** Live.

Select the background resource policy in Settings under Storage and caches. `session` limits audio
analysis/preparation to one worker to leave more CPU time for map rendering and live playback.
`preparation` allows two audio workers for library preparation before a session. Both policies limit
memory-intensive image preparation to one worker and file-copy work to two workers. Foreground work
takes precedence over queued speculative image prefetches. Changing the policy does not cancel work
already running; it changes how much queued work can start. This is independent of Performance mode
and never changes map quality, fog boundaries, calibrated scale or music volume.

**Keywords:** import, loading, music, background, concurrency, preparation, CPU, performance.

## How the settings file works

- **Location:** `dmmt-settings.ini` next to the application jar. When the application is not started from a jar (for
  example from the IDE) the file is created in the working directory. Start the application with
  `-Ddmmt.settings=<path>` to use a different file. `dmmt-settings.default.ini` in the repository is an exact copy of a
  freshly created file.
- **Tests:** Maven and IDE JUnit runs redirect settings to temporary copies of
  `src/test/resources/dmmt/service/test-settings.ini`; neither project-root settings file is read.
  Regenerate the defaults reference explicitly with
  `mvn test -Dtest=DefaultSettingsFileTest -Dupdate.default.settings=true`.
- **Format:** one `key = value` per line. Lines starting with `#` (or `;`) are comments. The comment above each entry
  repeats its allowed range and whether a restart is needed.
- **Creation and new settings:** the file is created with every setting and its default on first start. When a newer
  version adds settings, the missing entries are appended with their defaults at startup; your values stay untouched.
- **Invalid values** (text where a number is expected, unknown colours, ...) are ignored and the built-in default is
  used. **Numbers outside the allowed range are clamped** to the nearest allowed value. Delete a line (or leave the
  value empty) to go back to the default.
- **Colours** are written as `#RRGGBB`; text colours also accept `#RRGGBBAA` (the last two digits are the opacity,
  `00` = transparent).
- **When changes apply** (shown as *Applies* below):
  - **Live** – edit and save the file while the application runs; the values are reloaded as soon as the main window
    regains focus (the status bar shows "Settings reloaded"). Some live values only affect things created afterwards
    (for example a new ping), this is mentioned in the description.
  - **Restart** – the value is used to build controls, windows or timers and is only read when the application starts.
    The file comment of these entries ends with *Restart required*.
  - **Managed by the app** – the application itself writes this value when you change the matching control (slider,
    toggle, menu, field). It is read at startup. Edit it by hand while the application is closed; a hand edit made
    while the application runs is kept in the file but only used after the next start (and is replaced as soon as
    you change the matching control).
- **First start / migration:** when no settings file exists yet, values stored by older versions of the application
  (Java preferences: last import folder, player screen and calibration, sidebar and section states, fog sharpness,
  light tint, auto-save and text defaults) are copied into the new file once.
- **Settings window:** every setting that has no control in the DM controls can also be changed in the application: click the
  cog button in the status bar. Settings are grouped by category, can be found with the search field
  (name, key or description), explain themselves in tooltips, can be reset to their default individually, and are
  applied immediately (except entries marked *restart required*). Which DM controls tabs are shown is set there too. Related entries are grouped in collapsible blocks (collapsed by default) inside each category, for example *Player zoom*, *Map image cache*, one block per time of day, weather type, light preset or effect texture (with *Layer* and *Light emission* blocks inside). Numbers are edited with spinners. The search also finds the *Keywords* of this document.
- Keys the application does not know are kept in an *Other* section at the end of the file.

---

## Window and panels

### `ui.sidebarVisible`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether the sidebar on the right of the DM window (tools, fog, lighting, effects, text, building, player and performance
sections) is shown. Toggled with the sidebar button in the toolbar; the last state is remembered here.

*Keywords:* sidebar, side panel, hide panel, show panel, tool panel, layout

### `ui.party.collapsed`
**Default:** `false` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether the Online Play party list above the library tabs is collapsed to its header.

### `ui.party.showDisabled`
**Default:** `false` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether disabled actors are included in the Online Play party list. By default, only enabled actors are shown.

### `ui.party.height`
**Default:** `0` · **Values:** non-negative pixels · **Applies:** managed by the app

Height of the Online Play party list. `0` fits the list to its visible rows; drag its bottom grip to set a custom height.

### `ui.party.density`
**Default:** `rows` · **Values:** `rows`/`chips` · **Applies:** managed by the app

Layout used by the party list. Change between detailed rows and compact actor chips from the list's More menu.

### `ui.library.lastTab`
**Default:** `maps` · **Values:** `maps`/`tokens` · **Applies:** managed by the app

Last selected Maps or Tokens tab. Online Play and DM Link selections do not replace this preference.

### `online.lastCampaign`
**Default:** empty · **Values:** campaign id · **Applies:** managed by the app

The last selected Online Play campaign. Closing the campaign hides the party list but preserves this id.

### `online.restoreLastCampaign`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether to restore the last selected Online Play campaign at startup. Closing the campaign in the Online Play tab
turns this off; selecting a campaign again turns it back on.

### `ui.performanceMode`
**Default:** `false` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether **performance mode** (the toggle at the bottom left of the DM window) is on. Performance mode trades visual
quality for speed on weak machines; what exactly it reduces is configured in the [Performance mode](#performance-mode)
section.

### `ui.effectAnimations`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Global switch for moving effect textures and weather on all maps (animations toggle in the Effects section). Independent of `ui.lightFlicker`.

### `ui.lightFlicker`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Global light flicker switch (circle-flash toggle in the Lighting section, next to Remove light). Off = no light flickers; on = each light flickers according to its own flicker setting. Independent of the per-map effect animations toggle; performance mode always disables flicker.

### `ui.recentMaps.max`
**Default:** `5` · **Range:** 1 to 30 · **Applies:** restart

How many maps the **Recent maps** list below the map library keeps. Older entries drop off the end.

*Keywords:* recent maps, history, last opened, recently used

### `ui.sections.hidden`
**Default:** empty · **Values:** comma separated tab ids: `tools`, `tokens`, `fog`, `lighting`, `weather`, `effects`, `text`, `building`, `player`, `performance` · **Applies:** live (also changed from the settings window)

Tabs of the DM controls that are **completely hidden**: a hidden tab's icon is removed from the icon rail on the right of the DM view. A DM who never uses effects or never changes the frame rate can remove those tabs to keep the rail short. Hidden tabs keep all their settings and data. Empty = every tab is shown. Easiest to change in **Settings** (cog button in the status bar) under *DM controls tabs*.

*Keywords:* hide tab, hide section, remove section, sidebar tabs, overlay, declutter, DM controls, show hide

### `ui.controls.hidden`

Hide `online.customEffects` to remove the **Custom effects** tool from the right-hand tool rail (below Handouts, shown while hosting). It remains accessible
through the local API while hosting. The effect editor is a partial implementation; see the README for
the currently supported presets.

The hosting-only countdown list can be hidden with `online.countdowns`, or just its Add button with
`online.countdowns.add`. This affects only the DM overlay, not the read-only browser display or saved campaign data.
The local API retains `online.countdowns.add` (opens the name/initial-value dialog) and discovers
`online.countdowns.<id>.down`, `.up` and `.delete` for each hosted countdown. These controls remain usable when
hidden, are disabled outside hosting, and step by one within 0..initial value. Deleted countdown controls disappear
from discovery. Countdown names, initial values and current values are saved in the campaign's `campaign.json`,
not in the INI file. No new INI keys or compatibility-version changes are required.

Hide `online.endScene` or `online.newSession` to remove the small **End scene** / **New session** buttons left of
the hosting-only Fear counter. Both remain available through the local API while hosting. End scene resets per-scene
uses and scene-duration effects; New session also resets per-session uses, session-duration effects and session
token pools. Each posts a chat announcement.
**Default:** empty · **Values:** comma separated `section.control` ids from the table below · **Applies:** live (also changed from the settings window)

Individual controls hidden from the DM controls overlay. In **Settings > DM controls tabs**, expand a tab's **controls** group and uncheck the controls you do not need. Labels, icons and value readouts belonging to a field/slider are hidden together; empty rows and unused separators take no layout space. Values, active tools, map data and keyboard shortcuts are unchanged. Both brush-size sliders have independent visibility choices but still share the same brush size, adjustable with Alt + mouse wheel. Whole-tab visibility (`ui.sections.hidden`) is independent, so restoring a tab preserves its individual choices. Empty means everything is shown; unknown ids are ignored. Hand edits are applied while the app is running.

For example: `ui.controls.hidden = lighting.candle,player.diagonal,fog.brushSize,effects.brushSize`

Each entry below combines the section prefix with a control suffix (for example, `lighting.candle`):

| Section prefix | Control suffixes |
|---|---|
| `tools` | `select`, `ping`, `laser`, `undo`, `redo` |
| `tokens` | `browser`, `create`, `import`, `paste`, `folder`, `refresh`, `images`, `adversaries`, `adversaries.import` |
| `fog` | `enabled`, `revealBrush`, `hideBrush`, `revealRect`, `hideRect`, `revealAll`, `hideAll`, `revealRoom`, `brushSize`, `sharpness`, `fade`, `softness` |
| `lighting` | `torch`, `candle`, `campfire`, `magic`, `remove`, `flicker`, `revealPersistent`, `revealWhileLit`, `revealNone`, `day`, `dawn`, `dusk`, `night`, `on`, `off`, `ambient`, `tint`, `brightCore`, `hint` |
| `weather` | `type`, `intensity`, `lightningInterval`, `indoors` |
| `effects` | `circle`, `rectangle`, `brush`, `pen`, `line`, `delete`, `clear`, `color`, `opacity`, `players`, `texture`, `border`, `light`, `layer`, `animations`, `brushSize` |
| `text` | `add`, `layer`, `autoSize`, `players`, `delete`, `size`, `color`, `rotateLeft`, `rotateRight`, `background`, `noBackground`, `border`, `noBorder` |
| `building` | `drawWall`, `drawDoor`, `drawWindow`, `roomLabel`, `eraseWall`, `wallLayer`, `lock`, `snap`, `addImage` |
| `player` | `window`, `freeze`, `scaleTest`, `handout`, `grid`, `gridOpacity`, `screen`, `diagonal`, `tileSize`, `zoom` |
| `performance` | `target`, `animation`, `idle` |

The Tokens choices apply to the **left** library sidebar. The Online Play Actors tab has moved into a party list above the library tabs. It appears while an Online Play campaign is selected; the **On this map** adversary list also appears when the current map contains adversaries. Hide `online.party` to hide the party dock; its actor list can also be collapsed without hiding the adversary list. `online.party.showDisabled` hides only the eye toggle, not the default rule that disabled actors are excluded. The party list toggles remain available through the local API. Hide `online.chat` in `ui.controls.hidden` to remove the DM **Chat** tab at the top of the DM controls rail (it is only ever shown while a campaign is hosted; the control stays available through the local API). Hide `online.measure` to remove the hosting-only **Measure** icon immediately below Chat (the `online.measure`, `online.measure.distance`, `online.measure.radius`, `online.measure.cone`, `online.measure.rect` and `online.measure.hint` local API controls stay available). Hide `online.compendium` to remove the book icon immediately below Measure. The embedded DM compendium is also hosting-only and remains accessible through the `online.compendium` local API control when hidden; it can link entries in public chat and add them to player characters with created sheets, including offline players. Hide `online.files` to remove the hosting-only **Handouts** icon below the compendium (the image share browser; the `online.files`, `online.files.import`, `online.files.paste`, `online.files.folder` and `online.files.refresh` local API controls stay available). Handout images are stored per campaign in `dmmap-campaigns/<campaign>/handouts`. Hide `session` in `ui.sections.hidden` or `session.browser` in `ui.controls.hidden` to hide the Session tab (it is shown regardless while a remote session is active). Hide `tokens` in `ui.sections.hidden` or `tokens.browser` in `ui.controls.hidden` to hide its tab and return to Maps. Individual creation/import/folder/refresh buttons can be hidden separately. Their local API endpoints remain available. Token artwork and folders live in `dmmap-tokens` beside the settings file; token defaults belong to library entries and placed sizes/visibility belong to maps, not this settings file.

The Tokens **Images**, **Adversaries** and **Import adversary from clipboard** controls can also be hidden independently; their local API controls (`tokens.images`, `tokens.adversaries`, `tokens.adversaries.import`) remain available. Images and adversaries share folders/search and persistent storage, but placed adversaries are independent copies of their library templates, not campaign-specific entries. DM Link edits the host library; both computers need remote compatibility version 9.

The Map building choices include **Draw door**, **Draw window** and **Room label**. Hiding their buttons does not disable their local API controls (`building.drawDoor`, `building.drawWindow`, `building.roomLabel`) or remove existing doors, windows or labels.

*Keywords:* hide control, show control, individual controls, candle, screen diagonal, diameter, brush size slider, declutter, sidebar, draw door, draw window, room label

### `ui.recentMaps`
**Default:** empty · **Values:** full map file paths separated by `|` · **Applies:** managed by the app

The recent maps history, most recent first. The app updates it whenever a map is opened; maps that no longer exist are removed automatically.
*Keywords:* performance mode, slow computer, laptop, low end, speed, lag, battery

### `window.dmWidth`
**Default:** `1500` · **Range:** 400 to 10000 · **Applies:** restart

Width in pixels of the main (DM) window when the application opens. The window can still be resized or maximised
afterwards. The player window always fills its whole screen and has no size setting.

*Keywords:* window size, width, startup size, main window, DM window, resolution

### `window.dmHeight`
**Default:** `920` · **Range:** 300 to 10000 · **Applies:** restart

Height in pixels of the main (DM) window when the application opens.

*Keywords:* window size, height, startup size, main window, DM window, resolution

---

## Player screen

### `player.screenIndex`
**Default:** `0` · **Range:** 0 to number of monitors − 1 · **Applies:** managed by the app

Index of the monitor that shows the player view (0 = first monitor in the screen selector). Chosen with the screen
selector in the Player section (each entry shows the resolution and position of the monitor). If the monitor no
longer exists (for example the TV is unplugged), the last available monitor is used; the stored index is only
replaced when you pick a screen yourself.

*Keywords:* monitor, display, second screen, TV, projector, table screen, player window

### `player.tileInches`
**Default:** `1.0` · **Range:** `player.tileInches.min` to `player.tileInches.max` · **Applies:** managed by the app

Physical size of one map grid tile on the player screen, in inches. With the correct screen diagonal, `1.0` makes
every tile exactly one inch wide, so miniatures fit the grid. Set in the Player section ("Tile size (in)", steps of
0.05). A stored value outside the field range is clamped at startup. The player zoom slider multiplies this scale.

*Keywords:* calibration, inch, 1 inch grid, miniature scale, tile size, physical size, scale

### `player.showGrid`
**Default:** `false` · **Range:** true / false · **Applies:** managed by the app

Show map-aligned grid lines over the player map images, below lighting, effects and fog. Controlled by the **Show grid**
icon on the second row of the Player view DM controls, beside the grid-opacity slider. Applies to all maps, including the frozen player view, and is
remembered across restarts. Does not change the DM view, calibration, or grid lines baked into map images.
The line opacity is controlled by `ui.gridOpacity`.

*Keywords:* grid, grid lines, map overlay, player screen, show grid, hide grid, battle map

### `player.screenDiagonalInches.<n>`
**Default:** none (estimated) · **Range:** `player.screenDiagonal.min` to `player.screenDiagonal.max` · **Applies:** managed by the app

Real diagonal of monitor number `<n>` in inches (for example `player.screenDiagonalInches.1 = 43`), needed for the
1-inch calibration. Without an entry the diagonal is estimated from the DPI reported by the operating system, which is
often wrong for TVs (the estimate is rounded to half inches and limited to the field range). Written when you change
"Screen diagonal (in)" in the Player section while that monitor is selected. Stored values below
`player.screenDiagonal.min` are ignored and the estimate is used. The numbering is the same as for
`player.screenIndex`. The default file only contains a commented example line `# player.screenDiagonalInches.0 =`.

*Keywords:* screen size, diagonal, TV size, monitor size, calibration, DPI, inches

### `player.viewportEdgeScroll.enabled`
**Default:** `true` · **Range:** true / false · **Applies:** live

Automatically pan the DM camera while dragging the player viewport title bar near an unobstructed map edge.
Hovering alone and other object drags never scroll. Controls and sidebars are excluded from the interaction area;
scrolling continues at capped speed beyond an edge, including outside the DM window, while the drag remains active.
Scrolling pauses over control overlays and resumes on return during the same drag. Release, cancellation,
focus loss, map/level changes and player-window closure stop it. Frozen player output remains unchanged; only the
staged viewport moves. The complete drag is one undo step, without changing zoom or rotation.
Available in the settings window's Player screen category.

*Keywords:* viewport, title bar, auto pan, edge scrolling, continuous drag, player camera, freeze

### `player.viewportEdgeScroll.zonePx`
**Default:** `40` · **Range:** 1 to 300 · **Applies:** live

Edge-zone width in logical pixels, measured from the unobstructed map interaction area. Speed increases linearly
from zero at the inner boundary to the maximum at the edge, staying at the maximum beyond it. On small interaction areas each zone is limited to
half the corresponding dimension.

*Keywords:* viewport, edge zone, margin, auto pan, drag, logical pixels

### `player.viewportEdgeScroll.maxSpeedPxPerSecond`
**Default:** `600` · **Range:** 1 to 3000 · **Applies:** live

Maximum DM camera scrolling speed in logical pixels per second. Combined diagonal speed has the same cap.
Elapsed time and DM zoom convert this to world movement, so speed is independent of frame rate and zoom.
Scrolling keeps interaction rendering active even when the cursor is stationary; normal idle throttling resumes afterwards.

*Keywords:* viewport, edge scrolling, auto pan speed, diagonal, frame rate, zoom

### `player.zoom.minStep`
**Default:** `-2` · **Range:** -6 to 0 · **Applies:** restart

Lowest value of the player zoom slider, as a power of two of the calibrated scale: `-2` means the players can zoom out
to 25 % (four times more map visible), `-3` to 12.5 %. Zooming out breaks the 1-inch calibration on purpose to show an
overview.

*Keywords:* player zoom, zoom out, overview, zoom slider, minimum zoom, player camera

### `player.zoom.maxStep`
**Default:** `2` · **Range:** 0 to 6 · **Applies:** restart

Highest value of the player zoom slider as a power of two: `2` means 400 % (zoomed in four times).

*Keywords:* player zoom, zoom in, close-up, zoom slider, maximum zoom, player camera

### `player.zoom.wheelFactor`
**Default:** `1.1` · **Range:** 1.01 to 4 · **Applies:** live

How much one mouse wheel notch changes the player zoom when you hold `Ctrl` over the DM view (`1.1` = 10 % per
notch). Larger values zoom faster.

*Keywords:* Ctrl wheel, mouse wheel, scroll, zoom speed, player zoom, zoom step

### `player.zoom.cursorPull`
**Default:** `0.4` · **Range:** 0 to 1 · **Applies:** live

When zooming the player view in with `Ctrl`+wheel and the cursor is inside the player viewport rectangle, the point
under the cursor stays in place and the view is additionally pulled towards the cursor by this share. `0` = no pull
(pure anchor zoom), `1` = the cursor point becomes the centre.

*Keywords:* zoom to cursor, centre, center, focus, player zoom, Ctrl wheel, anchor

### `player.zoom.min`
**Default:** `0.02` · **Range:** 0.001 to 1 · **Applies:** live

Absolute lower limit of the player camera zoom factor (screen pixels per map pixel) after calibration and the zoom
slider are applied. Only matters for very large maps with tiny grid cells.

*Keywords:* zoom limit, player camera, minimum zoom, huge map

### `player.zoom.max`
**Default:** `48` · **Range:** 1 to 1000 · **Applies:** live

Absolute upper limit of the player camera zoom factor. Only matters for maps with very small images or grid cells.

*Keywords:* zoom limit, player camera, maximum zoom, small map

### `player.tileInches.min`
**Default:** `0.25` · **Range:** 0.05 to 10 · **Applies:** restart

Smallest value accepted by the "Tile size (in)" field of the Player section.

*Keywords:* tile size limit, calibration, inch, field range

### `player.tileInches.max`
**Default:** `3` · **Range:** 0.1 to 20 · **Applies:** restart

Largest value accepted by the "Tile size (in)" field.

*Keywords:* tile size limit, calibration, inch, field range

### `player.screenDiagonal.min`
**Default:** `10` · **Range:** 1 to 100 · **Applies:** restart

Smallest value accepted by the "Screen diagonal (in)" field. Also the lower limit of the DPI-based estimate, and stored
diagonals below this value are ignored.

*Keywords:* screen size limit, diagonal, tablet, small screen, field range

### `player.screenDiagonal.max`
**Default:** `120` · **Range:** 10 to 1000 · **Applies:** restart

Largest value accepted by the "Screen diagonal (in)" field and upper limit of the DPI-based estimate. Raise it for
very large TVs or projectors.

*Keywords:* screen size limit, diagonal, projector, large TV, field range

### `player.screenDiagonal.fallback`
**Default:** `27` · **Range:** 1 to 1000 · **Applies:** live

Screen diagonal in inches used for calculations when the diagonal field has no value yet (for example while the
application starts).

*Keywords:* default diagonal, fallback, screen size, calibration

---

## Fog and lighting

### `fog.cellsPerGrid`
**Default:** `10` · **Range:** `fog.cellsPerGrid.min` to `fog.cellsPerGrid.max` · **Applies:** managed by the app

Fog of war resolution: how many fog cells make up one map grid cell along each axis. Higher values give sharper fog
edges and finer brushes but need more memory and CPU. Set with the fog sharpness slider in the Fog section (shown as
`10/t`); applies to every map. Values outside the slider range are clamped, invalid values use `10`.

*Keywords:* fog resolution, fog detail, fog sharpness, fog grid, fog of war quality

### `fog.softness`
**Default:** `0.3` · **Range:** 0 to `fog.softness.max` · **Applies:** managed by the app

Width of the soft fog edge in grid tiles. `0` gives hard, pixelated edges; larger values blend revealed areas
smoothly into the fog. The soft edge always lies inside the revealed area, so nothing behind a wall is revealed. Set
with the softness slider in the Fog section; values above `fog.softness.max` are clamped.

*Keywords:* soft edge, blur, feather, smooth fog, fog edge, gradient

### `fog.fadeAnimation`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether fog fades in and out when it is revealed or hidden (animation toggle button next to the softness slider in
the Fog section). When `false`, fog changes instantly. The fade itself is
configured with `fog.revealSeconds`, `fog.hideSeconds`, `fog.lightFadeSeconds`, `fog.fadeEasing` and
`fog.fadeMaxStepSeconds`.

*Keywords:* fog fade, fog animation, fade in, fade out, transition, instant fog

### `fog.actorSightTiles`
**Default:** `40` · **Range:** 1 to 100 tiles · **Applies:** live

Actor tokens temporarily clear fog within this line-of-sight radius, without producing light or modifying the saved
fog mask. Walls and closed doors block sight. Larger values can slow wall-dense maps. Set it in **Settings > Fog and
lighting**; it applies to all maps and to connected online players using a current browser client. Older hosts use
40 tiles; older browser clients retain their prior range.

*Keywords:* actor, token, vision, sight, fog, range, radius, line of sight

### `fog.cellsPerGrid.min`
**Default:** `5` · **Range:** 1 to 100 · **Applies:** restart

Lowest value of the fog sharpness slider. Performance mode draws the fog at this resolution (several fog cells merged
into one image pixel), so lowering it also makes performance mode fog coarser.

*Keywords:* fog resolution limit, fog sharpness, slider range, performance fog

### `fog.cellsPerGrid.max`
**Default:** `30` · **Range:** 1 to 200 · **Applies:** restart

Highest value of the fog sharpness slider. Very high values make fog painting and soft edges slow on big maps.

*Keywords:* fog resolution limit, fog sharpness, slider range, fog detail

### `fog.softness.max`
**Default:** `1` · **Range:** 0 to 5 · **Applies:** restart

Upper limit (in tiles) of the fog softness slider and of `fog.softness`.

*Keywords:* soft edge limit, blur limit, feather, slider range

### `fog.revealSeconds`
**Default:** `0.5` · **Range:** 0.01 to 30 · **Applies:** live

Seconds fog needs to **fade out completely** when you reveal an area with a fog tool (brush, rectangle, room fill,
reveal all). Partial changes (soft edges) take proportionally less time. Increase it for a slow, dramatic reveal.

*Keywords:* fog fade, reveal speed, fade out, uncover, disappear, dramatic reveal, transition time

### `fog.hideSeconds`
**Default:** `0.5` · **Range:** 0.01 to 30 · **Applies:** live

Seconds fog needs to **fade in completely** when you hide an area again (hide brush, hide rectangle, hide all).

*Keywords:* fog fade, hide speed, fade in, cover, re-fog, appear, transition time

### `fog.lightFadeSeconds`
**Default:** `0.16` · **Range:** 0.01 to 30 · **Applies:** live

Fade time in seconds (both directions) when the fog changes because of a **light** or a **door/window** – a light
being moved, switched on or off, or a door opened. It is short on purpose so the revealed area follows a moving torch
without lagging behind.

*Keywords:* light reveal, torch fade, moving light, door fade, line of sight fade, vision fade

### `fog.fadeMaxStepSeconds`
**Default:** `0.1` · **Range:** 0.01 to 2 · **Applies:** live

Longest time step a single frame may advance a fog fade. When the application stalls (loading a big image, saving), the
fade continues smoothly afterwards instead of jumping to the end. Larger values keep fades in sync with real time on
slow machines; smaller values make them smoother but slower when the frame rate is low.

*Keywords:* fog fade jump, stutter, frame step, smoothness, low frame rate

### `fog.fadeEasing`
**Default:** `linear` · **Values:** `linear` or `smooth` · **Applies:** live

Shape of the fog fade. `linear` changes the fog opacity at a constant speed. `smooth` starts and ends slowly
(smoothstep curve) and is faster in the middle; the total time stays the same.

*Keywords:* easing, ease in out, fade curve, smoothstep, fog animation style

### `fog.dmOpacity`
**Default:** `0.58` · **Range:** 0 to 1 · **Applies:** live

Opacity of fully fogged areas **in the DM view**, so the DM can still see the map beneath the fog. Players always see
fog fully opaque. `1` shows the DM exactly what the players see.

*Keywords:* DM fog transparency, see through fog, fog darkness, DM view fog, fog alpha

---

## Frame rates

### `render.targetFps`
**Default:** `60` · **Range:** 10 to `render.maxFps` (field), file values 1 to `render.maxFps` · **Applies:** managed by the app

Frame rate while you interact with the map (dragging, painting, keyboard, laser pointer, panning or moving tool
previews) and while fog is fading. Ordinary mouse hover/enter/exit does not raise the frame rate; Select-mode
door/window highlights refresh independently. Applies to the DM and the player view. Set with "Target FPS" in the
Performance section of the sidebar.

*Keywords:* fps, frame rate, smoothness, refresh rate, framerate, interaction

### `render.animationFps`
**Default:** `30` · **Range:** 1 to `render.maxFps` (never above `render.targetFps`) · **Applies:** managed by the app

Frame rate while only animated effect textures, weather or light flicker move and nobody interacts ("Animation FPS"
in the Performance section). Light flicker and the cached weather layer never update their animation faster than
this, even while you interact; camera, geometry and live setting changes still update immediately.

*Keywords:* fps, animation frame rate, texture animation, flicker speed, CPU usage

### `render.idleFps`
**Default:** `10` · **Range:** 1 to 60 (field), file values 1 to `render.maxFps` · **Applies:** managed by the app

Frame rate when nothing moves and there was no input for `input.recentInputMs` ("Idle FPS" in the Performance
section). Lower values save CPU, GPU and battery.

*Keywords:* idle fps, standby, power saving, battery, CPU usage, frame rate

### `render.maxFps`
**Default:** `240` · **Range:** 1 to 1000 · **Applies:** restart

Upper limit of all frame rate fields and settings above. Raise it for high refresh rate monitors (for example 360 Hz).

*Keywords:* maximum fps, frame rate limit, high refresh rate, 144 Hz, 240 Hz, cap

---

## Auto-save

### `autosave.enabled`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** managed by the app

Whether maps that already exist on disk are saved automatically in the background. New, never saved maps are not
auto-saved. Toggled in the auto-save menu of the toolbar. Maps are also saved when the window loses focus.

*Keywords:* autosave, automatic save, backup, save interval

### `autosave.minutes`
**Default:** `2` · **Range:** whole minutes · **Applies:** managed by the app

Minutes between automatic saves. Chosen in the auto-save menu, whose choices come from `autosave.minuteOptions`. A
hand-written value that is not one of the choices still works, but no menu item is ticked. `0` or less saves at every
check (`autosave.checkSeconds`); an invalid value uses `2`.

*Keywords:* autosave interval, save every, minutes, backup frequency

### `autosave.minuteOptions`
**Default:** `1, 2, 5, 10` · **Format:** comma separated whole minutes, each 1 to 1440 · **Applies:** restart

The interval choices shown in the auto-save menu ("Every 1 minute", "Every 2 minutes", ...). Decimals are rounded,
duplicates removed.

*Keywords:* autosave menu, interval choices, save options, minutes list

### `autosave.checkSeconds`
**Default:** `10` · **Range:** 1 to 600 · **Applies:** restart

How often in seconds the auto-save timer checks whether a save is due. The actual save happens at the first check after
`autosave.minutes` have passed, so this is the maximum delay.

*Keywords:* autosave timer, check interval, save delay, polling

---

## Room label defaults

These settings give new DM-only room labels an independent, subtle style. They are editable in the Settings window
(search for **room label**) and have no dedicated DM controls. Changes apply to labels created afterwards, not existing
labels. The normal Text controls still style an individual label without changing these defaults.

### `roomLabel.fontSize`
**Default:** `30` · **Range:** 1 to 2000 · **Applies:** live, new room labels

Font size used when creating a room label, independent of selected or last-used Text options.

*Keywords:* room label, room name, label defaults, font size, subtle text

### `roomLabel.textColor`
**Default:** `#EEEEEE` · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** live, new room labels

Light text colour for new room labels.

*Keywords:* room label, room name, label defaults, text colour, text color

### `roomLabel.backgroundColor`
**Default:** `#1E1E1E99` · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** live, new room labels

Subtle dark background for new room labels, with 60% opacity by default. The final two hex digits set opacity;
use `00` for no background.

*Keywords:* room label, room name, label defaults, background, opacity, subtle

### `roomLabel.borderColor`
**Default:** `#00000000` · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** live, new room labels

Border colour for new room labels; transparent by default.

*Keywords:* room label, room name, label defaults, border, outline

## Text defaults

### `text.fontSize`
**Default:** `32` · **Range:** `text.minFontSize` to `text.maxFontSize` · **Applies:** managed by the app

Font size used for new text boxes on maps that have no text yet. Each map remembers its own last used style; this is
the global fallback written whenever you change the text style. The value is clamped to the font size field range.

The four `text.*` style values are always written together whenever you change the font size or one of the text
colours in the Text section.

*Keywords:* font size, text size, label size, default text

### `text.textColor`
**Default:** `#FFFFFF` · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** managed by the app

Default text colour of new text boxes. Besides hex values, CSS colour names (`white`, `gold`, ...) are accepted for
all `text.*Color` entries; an unreadable colour becomes transparent.

*Keywords:* font colour, text color, label colour, default text

### `text.backgroundColor`
**Default:** `#00000000` (transparent) · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** managed by the app

Default background colour of new text boxes. The last two digits are the opacity (`00` = no background).

*Keywords:* text background, label background, box fill, default text

### `text.borderColor`
**Default:** `#00000000` (transparent) · **Format:** `#RRGGBB` or `#RRGGBBAA` · **Applies:** managed by the app

Default border colour of new text boxes (`00` opacity = no border).

*Keywords:* text border, outline, frame, label border, default text

### `text.rotation`
**Default:** `0` · **Values:** 0, 90, 180, 270 · **Applies:** managed by the app

Global rotation of all text boxes on the player view only (the DM view stays upright; box and text turn clockwise around the box centre). Set with the rotate buttons in the Text
section; it is independent of the map rotation and applies to every map.

*Keywords:* text rotation, rotate text, label rotation, text orientation

### `text.dmHiddenOpacity`
**Default:** `0.85` · **Range:** 0 to 1 · **Applies:** live

Text boxes hidden from the players are still drawn in the DM view, with their opacity multiplied by this factor. Kept
high so the text stays readable; `0` hides them for the DM too.

*Keywords:* hidden text, DM only, invisible to players, secret note

### `text.minFontSize`
**Default:** `6` · **Range:** 1 to 100 · **Applies:** restart

Smallest value of the font size field in the Text section.

*Keywords:* font size limit, smallest text, field range

### `text.maxFontSize`
**Default:** `400` · **Range:** 10 to 2000 · **Applies:** restart

Largest value of the font size field. Raise it for huge titles on big maps.

*Keywords:* font size limit, largest text, huge text, field range

### `text.autoMaxWidthCells`
**Default:** `12` · **Range:** 1 to 200 · **Applies:** live

When "auto size" is on, a text box grows with its text up to this width in grid cells and then wraps lines.

*Keywords:* text wrap, auto size, text box width, line length

### `text.minBoxSize`
**Default:** `40` · **Range:** 5 to 1000 · **Applies:** live

Smallest width and height of a text box in map pixels. A plain click (instead of a drag) with the text tool creates a
box of at least this size, and resizing never makes a box smaller.

*Keywords:* text box size, minimum size, click to create text, resize limit

---

## Import

### `import.lastDirectory`
**Default:** empty · **Applies:** managed by the app

Absolute path of the folder used last when importing a map image, a dd2vtt/uvtt file or a batch of maps. File and
folder dialogs open there next time. If the folder no longer exists, the dialogs open at the system default location.

*Keywords:* last folder, import folder, recent directory, file dialog, open location

### `import.dd2vtt.lightFlicker`
**Default:** `0.22` · **Range:** 0 to 1 · **Applies:** live (next import)

Flicker depth given to every light imported from a Dungeondraft/Universal VTT file (`.dd2vtt`, `.uvtt`). `0` imports
the lights with flicker switched off (steady light); it can still be switched on per light in its context menu.
Already imported maps are not changed.

*Keywords:* dd2vtt, uvtt, Dungeondraft, imported lights, flicker, universal VTT

### `import.dd2vtt.lightFlickerSpeed`
**Default:** `1.4` · **Range:** 0.05 to 20 · **Applies:** live (next import)

Flicker speed of lights imported from dd2vtt/uvtt files (`1` = normal speed). Not used when
`import.dd2vtt.lightFlicker` is `0`.

*Keywords:* dd2vtt, uvtt, Dungeondraft, imported lights, flicker speed

### `import.autoLabelRooms`
**Default:** `true` · **Applies:** live (next import)

Automatically detect enclosed rooms when importing `.dd2vtt`/`.uvtt` maps and create DM-only labels named
`Room 01`, `Room 02`, etc., in deterministic map-grid order. Numbering restarts per imported map/level. Uses
the same flood-fill boundaries as Reveal room, including doors/windows in any open state; regions touching
the outer map bounds are outside areas and receive no automatic label.

Regions must fit at least one complete, axis-aligned map-grid-square-sized square inside their detected interior.
The square can be anywhere, without alignment to tile lines. Thin L-shaped gaps are skipped even if their overall
bounding box is wide and high; L-shaped rooms with a full-square interior section still qualify.
Skipped regions do not consume room numbers.

Applies to single, batch, folder and multilevel imports. Labels use the `roomLabel.*` style defaults and remain
centred on their room while edited until manually moved. Detection does not reveal fog. Turn off to skip labels
on future imports; existing saved maps and their labels are unchanged.

*Keywords:* room label, room name, automatic labels, enclosed rooms, import, dd2vtt, uvtt

### `import.autoMergeMultiLevel`
**Default:** `true` · **Applies:** live (next import)

Whether a batch import (several files or *Import folder…*) automatically merges files that look like the levels of
one building (`haus_00 … haus_03`, `Inn 1`, `Inn 2`) into one multilevel map. With `false` every file becomes its own
ordinary map; you can still merge them later in the library.

*Keywords:* multilevel, merge, auto merge, batch import, levels, floors, import folder

### `import.duplicateBehavior`
**Default:** `ask` · **Options:** `ask`, `always`, `never` · **Applies:** live (next import)

What happens when an imported dd2vtt/uvtt file's original file name already matches a map (or multilevel level)
already in the library:
- `ask` (default): show the duplicate-maps dialog listing the matches, with per-file checkboxes (all ticked by
  default) plus Select all/Select none, and the choice to cancel the import, skip every duplicate, or import the
  ticked ones.
- `always`: import duplicates without asking.
- `never`: silently skip duplicates without asking.

Non-duplicate files in the same import are never affected and are always imported.

*Keywords:* duplicate, duplicate import, re-import, already imported, ask, always import, never import

### `import.autoTags`
**Default:** `TAVERN, INN, DUNGEON, CAVE, FOREST, CASTLE, VILLAGE, TOWN, CITY, SEWER, TEMPLE, CRYPT, RUINS, CAMP, BRIDGE, HARBOR, SHOP, RIVER, SWAMP` · **Applies:** live (next import)

Comma-separated whitelist of additional tags to match against imported dd2vtt/uvtt filenames, even when no
map in the library has those tags yet. Configure **Auto tags** in Settings > Import; press Enter or leave the
field to save. Tags are trimmed, normalized to uppercase and deduplicated case-insensitively. Multi-word tags
are supported; commas separate tags. The full tag must occur anywhere in the source filename without its
extension, ignoring case (for example, `FOREST` matches `Dark_Forest.dd2vtt`).

The list supplements, rather than restricts, tags already used in the library. Single, batch, folder,
automatically grouped multilevel imports and newly imported levels all use it. Existing maps are not
retagged. An explicitly empty value (`import.autoTags =`) removes whitelist tags but keeps library-tag
inheritance; the reset button restores the examples.

*Keywords:* map tags, automatic tags, whitelist, allowlist, filename, inheritance, default tags

---

## DM view navigation

### `dm.zoom.min`
**Default:** `0.03` · **Range:** 0.001 to 1 · **Applies:** live

Furthest the DM view can zoom out with the mouse wheel (`0.03` = map shown at 3 %). Lower it to see huge maps
completely.

*Keywords:* DM zoom, zoom out limit, mouse wheel, overview, huge map

### `dm.zoom.max`
**Default:** `6` · **Range:** 1 to 100 · **Applies:** live

Closest the DM view can zoom in (`6` = 600 %).

*Keywords:* DM zoom, zoom in limit, magnify, close-up, mouse wheel

### `dm.zoom.wheelFactor`
**Default:** `1.1` · **Range:** 1.01 to 4 · **Applies:** live

Zoom change per mouse wheel notch in the DM view. Zooming in multiplies by this factor and zooming out divides by it,
so in and out are symmetrical (`1.1` = 10 % per notch).

*Keywords:* zoom speed, mouse wheel, scroll zoom, zoom step, touchpad

---

## Mouse and selection

All distances in this section are **screen pixels**, so they feel the same at every zoom level.

### `input.lightPickRadiusPx`
**Default:** `24` · **Range:** 1 to 200 · **Applies:** live

How close (in pixels) a click must be to a light's centre to select, drag, remove or open the context menu of the
light. Also used for the hover cursor over lights. Raise it for touch screens.

*Keywords:* click tolerance, hit area, light selection, grab light, touch screen, precision

### `input.layerHandleRadiusPx`
**Default:** `16` · **Range:** 1 to 200 · **Applies:** live

Grab distance of the resize handle at the bottom-right corner of a selected image layer (unlocked map images).

*Keywords:* resize handle, image layer, grab corner, scale image, hit area

### `input.shapeHandleRadiusPx`
**Default:** `12` · **Range:** 1 to 200 · **Applies:** live

Grab distance of the resize handle of a selected effect shape (circle radius, box corner).

*Keywords:* resize handle, effect shape, spell area, grab handle, hit area

### `input.textHandleRadiusPx`
**Default:** `9` · **Range:** 1 to 200 · **Applies:** live

Grab distance of the eight resize handles of a selected text box.

*Keywords:* resize handle, text box, grab handle, hit area

### `input.wallPickRadiusPx`
**Default:** `10` · **Range:** 1 to 200 · **Applies:** live

Click tolerance for door and window lines (opening/closing doors with a click) and for the wall eraser.

*Keywords:* door click, window click, wall eraser, click tolerance, hit area, open door

### `input.shapePickRadiusPx`
**Default:** `6` · **Range:** 0 to 200 · **Applies:** live

Extra click tolerance around thin effects (freehand brush strokes, pen lines and straight lines) when selecting them.

*Keywords:* select line, pen selection, freehand selection, click tolerance, hit area

### `input.marqueeMinDragPx`
**Default:** `4` · **Range:** 0 to 200 · **Applies:** live

How far the mouse must move after pressing on an empty map spot before a selection rectangle (multi-select) is drawn.
Smaller drags count as a click that clears the selection.

*Keywords:* selection box, marquee, rubber band, multi-select, drag threshold

### `input.rightClickMaxMovePx`
**Default:** `5` · **Range:** 0 to 200 · **Applies:** live

A right-click that moves less than this many pixels cancels the active tool (like `Esc`) or opens a context menu; a
larger movement pans the view instead.

*Keywords:* right click, cancel tool, pan threshold, context menu, drag threshold

### `input.doorDebounceMs`
**Default:** `60` · **Range:** 0 to 2000 · **Applies:** live

A second click on the same door within this many milliseconds is ignored. Protects against worn mouse buttons that
send double clicks and would immediately close a door again. `0` disables the protection.

*Keywords:* double click, mouse bounce, door toggle, debounce, chatter

### `input.recentInputMs`
**Default:** `1000` · **Range:** 0 to 60000 · **Applies:** live

After the last interaction (such as dragging, painting, scrolling, keyboard input or moving a map-tool preview)
the application keeps rendering at `render.targetFps` for this many milliseconds before dropping to
`render.animationFps` or `render.idleFps`. Ordinary mouse hovering does not restart this interval.

*Keywords:* idle delay, frame rate drop, input timeout, power saving

---

## Ping and laser pointer

### `ping.durationMs`
**Default:** `1200` · **Range:** 100 to 60000 · **Applies:** live (new pings)

How long a ping (the expanding ring shown to the players when you ping a spot) stays visible, in milliseconds.

*Keywords:* ping, marker, highlight spot, attention, ring animation, duration

### `ping.startRadiusPx`
**Default:** `10` · **Range:** 0 to 500 · **Applies:** live

Radius of the ping ring in screen pixels when the ping appears.

*Keywords:* ping size, ring size, marker size

### `ping.growPx`
**Default:** `50` · **Range:** 0 to 2000 · **Applies:** live

How many pixels the ping ring's radius grows while it fades out. The final radius is `ping.startRadiusPx + ping.growPx`.

*Keywords:* ping size, ring growth, ping animation

### `ping.color`
**Default:** `#FFE633` · **Format:** `#RRGGBB` · **Applies:** live

Colour of the ping ring and its centre dot.

*Keywords:* ping colour, ping color, marker colour, ring colour

### `laser.trailMs`
**Default:** `500` · **Range:** 0 to 10000 · **Applies:** live

How long the laser pointer trail stays visible behind the moving dot, in milliseconds. `0` shows only the dot.

*Keywords:* laser pointer, trail, tail, pointer, presentation

### `laser.dmDotPx`
**Default:** `6` · **Range:** 1 to 100 · **Applies:** live

Radius of the laser dot in the DM view in screen pixels.

*Keywords:* laser size, pointer size, DM laser

### `laser.playerDotInches`
**Default:** `0.15` · **Range:** 0 to 5 · **Applies:** live

Radius of the laser dot on the player screen in physical inches (uses the screen calibration), so it has the same
real-world size on every TV.

*Keywords:* laser size, pointer size, player laser, inch

### `laser.playerDotMinPx`
**Default:** `6` · **Range:** 1 to 200 · **Applies:** live

Smallest radius of the player laser dot in pixels, used when the inch-based size would be smaller.

*Keywords:* laser size, minimum pointer size, player laser

### `laser.color`
**Default:** `#FF1A1A` · **Format:** `#RRGGBB` · **Applies:** live

Colour of the laser dot, its glow and its trail. The small highlight in the centre is a lighter version of this
colour.

*Keywords:* laser colour, laser color, pointer colour, red dot

---

## Editing, brush and effects

### `history.maxSteps`
**Default:** `10` · **Range:** 1 to 10000 · **Applies:** live

Number of undo steps kept (`Ctrl+Z`). Older steps are dropped. Higher values use more memory, especially for fog edits
on large maps.

*Keywords:* undo, redo, history, Ctrl+Z, undo limit, memory

### `brush.defaultSizeTiles`
**Default:** `1.5` · **Range:** 0.1 to 200 · **Applies:** restart

Brush size in grid tiles when the application starts (fog brushes, Draw and Line). Both sidebar sliders and
**Alt + mouse wheel** over the map edit the same size; each wheel notch changes it by 0.1 tiles. The cursor preview
uses this exact size, without half-tile rounding. Circle and Box are drag-sized; Pen ignores brush size.

*Keywords:* brush size, default brush, fog brush, paint size

### `brush.minTiles`
**Default:** `0.2` · **Range:** 0.05 to 10 · **Applies:** restart

Smallest brush size in tiles, enforced by the sidebar sliders and Alt + mouse wheel.

*Keywords:* brush size limit, small brush, fine brush, slider range

### `brush.maxTiles`
**Default:** `8` · **Range:** 0.5 to 200 · **Applies:** restart

Largest brush size in tiles, enforced by the sidebar sliders and Alt + mouse wheel. Raise it to reveal large areas faster.

*Keywords:* brush size limit, big brush, large brush, slider range

### `effects.defaultColor`
**Default:** `#55AA33` · **Format:** `#RRGGBB` · **Applies:** restart

Colour of new effect shapes (circle, box, freehand, pen, line) at startup until you pick a texture or colour. Picking
a texture switches to the texture's default colour (`texture.<kind>.color`).
Selecting an Online Play campaign instead initializes this picker from its saved DM account color (red by
default). Account colors live in `campaign.json`, not this settings file; tool color changes do not modify them.
The hosting-only measurement color picker also defaults to the campaign DM color. Hide it with
`online.measure.color` in `ui.controls.hidden`; its color value remains accessible through the local API
even when hidden, as do the other `online.measure` controls.
The individual control is listed as **Measurement color** in the DM-control visibility settings and local API.

*Keywords:* effect colour, spell colour, AoE colour, area of effect, default color

### `effects.defaultOpacity`
**Default:** `0.4` · **Range:** 0.1 to 1 · **Applies:** restart

Opacity of new effect shapes at startup until you pick a texture or change the opacity slider.

*Keywords:* effect opacity, transparency, spell area, AoE alpha

### `effects.penWidthCells`
**Default:** `0.06` · **Range:** 0.005 to 2 · **Applies:** live (new pen lines)

Line width of the Pen tool in grid cells. The pen ignores the brush size.

*Keywords:* pen width, line thickness, drawing, annotate

### `effects.dmHiddenOpacity`
**Default:** `0.35` · **Range:** 0 to 1 · **Applies:** live

Effects hidden from the players are still drawn in the DM view, with their opacity multiplied by this factor so the DM
can tell them apart. `0` hides them for the DM too.

*Keywords:* hidden effect, DM only, invisible to players, secret area, trap

### `effects.softResolution`
**Default:** `0.5` · **Range:** 0.1 to 1 · **Applies:** live

Soft-edged effects (fire, smoke, mist, holy, ...) are composited on the CPU into an image at this fraction of the screen
resolution and smoothly scaled up. `0.5` computes a quarter of the pixels of `1`; the textures are soft noise, so the
difference is hard to see. Lower it if busy maps use a lot of CPU, raise it to `1` for the crispest flames.

*Keywords:* effect quality, fire, smoke, CPU usage, effect performance, blurry effects

---

## Lights

### `lighting.indoorDarkness`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** live

Keep enclosed rooms at Night darkness/tint during Day, Dawn and Dusk. Off makes rooms follow the outdoor
ambient lighting instead; indoor lights and bright cores are then visually inactive outside Night.
Night lighting, saved light states and fog reveal are unchanged. Performance mode temporarily treats this
setting as off without saving the override. Room detection still keeps outdoor-only weather out of buildings.

*Keywords:* indoor darkness, daytime, rooms, lighting performance

### `lighting.daylightThroughOpenings`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** live

Calculate occluded daylight through open exterior doors/windows. Off skips the aperture light-field calculations;
rooms remain dark if indoor darkness is enabled. This also disables indoor lightning transmission through openings
(the weather type's explicit indoors override still applies). Performance mode temporarily treats this setting as
off without saving the override. Re-enabling it rebuilds the cached field from the current geometry and portal states.

*Keywords:* daylight, sunlight, doors, windows, raycasting, lighting performance

### `lighting.tint.max`
**Default:** `0.3` · **Range:** 0 to 1 · **Applies:** restart

Upper limit of the light tint slider; this strength itself is saved per map (not here), so different maps can use
different values. Values above this are clamped.

*Keywords:* light tint limit, colour strength, slider range

### `lighting.tint.default`
**Default:** `0.02` · **Range:** 0 to 1 · **Applies:** live

Default light tint strength for new maps and when double-clicking the light tint slider to reset it. Existing maps
keep their saved value. If this exceeds `lighting.tint.max`, the effective default is capped at the slider maximum.

*Keywords:* light tint default, new map lighting, reset tint

### `lighting.brightCore.max`
**Default:** `0.5` · **Range:** 0 to 1 · **Applies:** restart

Upper limit of the bright core slider; this strength itself is saved per map (not here), so different maps can use
different values. Values above this are clamped.

*Keywords:* bright core limit, hot spot strength, glow strength, slider range

### `lighting.brightCore.default`
**Default:** `0.15` · **Range:** 0 to 1 · **Applies:** live

Default bright core strength for new maps and when double-clicking the bright core slider to reset it. Existing maps
keep their saved value. If this exceeds `lighting.brightCore.max`, the effective default is capped at the slider maximum.

*Keywords:* bright core default, new map lighting, reset bright core

### `lighting.brightCore.radius`
**Default:** `0.3` · **Range:** 0.05 to 1 · **Applies:** live

Radius of each light's bright core highlight, as a fraction of the light's own range. The bright core is a small
additive hot spot drawn right at each light's own position that brightens the map art underneath (rather than
covering it with a flat tint), mimicking the bright glow often baked into the centre of hand-painted map lights.

*Keywords:* bright core, hot spot, light glow, additive light, bright center, light highlight

### `lighting.dmDarknessFactor`
**Default:** `0.65` · **Range:** 0 to 1 · **Applies:** live

Share of the time-of-day darkness shown in the DM view. Players see the full darkness; the DM sees only this share so
the map stays readable. `1` shows the DM the same darkness as the players, `0` none.
Online Play also uses this factor for light-colour tint strength so tint matches the DM view, without reducing
player ambient darkness. Overlapping browser lights blend into one capped tint instead of stacking it.

*Keywords:* DM darkness, night view, readability, darkness overlay, DM visibility

### `lighting.lightMapScale`
**Default:** `4` · **Range:** 1 to 32 · **Applies:** live

The lighting (darkness and light circles) is computed at 1/N of the screen resolution and smoothed when scaled up.
`1` gives the sharpest shadow edges but is much slower; higher values are faster and softer.
Online Play browser clients use the host's light-map resolution and pixel budget (performance-mode defaults in
low-resource mode), so their light blending matches the desktop view.

*Keywords:* light quality, shadow resolution, lighting performance, light map, blur

### `lighting.lightMapMaxPixels`
**Default:** `20000` · **Range:** 1000 to 8000000 · **Applies:** live

Upper limit for the number of pixels in one light map. On large screens (for example a 4K player display) the light
map divisor from `lighting.lightMapScale` is raised until the light map fits this budget, so big canvases do not make
lighting much slower. Raise it for sharper lighting on big screens, lower it for more speed.
Indoor/daylight samples and lightning exposure are cached separately from flickering lights; changing the
resolution invalidates those per-view samples. Processing is serial below 1,024 actual raster pixels and parallel
above that on multicore systems. This scheduling cutoff is internal, not an additional setting.

*Keywords:* light quality, lighting performance, 4K, large screen, pixel budget, light map

### `lighting.shadowRays`
**Default:** `96` · **Range:** 8 to 1024 · **Applies:** restart

Number of rays cast around each light for line of sight and wall shadows (plus extra rays towards every wall corner).
More rays make light circles rounder at long ranges but cost CPU with many lights.

*Keywords:* shadow quality, line of sight, light circle, raycast, vision, walls

### Light tool presets: `lightPreset.<id>.*`

The light tools of the Lighting section place lights with these values. `<id>` is `torch` (the *Add light* tool),
`candle`, `lantern`, `campfire` or `magic`. All values are **live**: change them and the next light placed uses them;
the tool tooltips show the configured range after a restart.

- **`rangeTiles`** – light range in grid tiles (0.5 to 1000).
- **`color`** – light colour `#RRGGBB`.
- **`flicker`** – flicker depth 0 to 1; `0` places a steady light without flicker, higher values give deeper dips.
- **`flickerSpeed`** – flicker speed 0 to 20 (`1` = normal speed); only used when `flicker` is above 0.

| Key | Default | Key | Default |
|-----|---------|-----|---------|
| `lightPreset.torch.rangeTiles` | `6` | `lightPreset.torch.color` | `#FFB35C` |
| `lightPreset.torch.flicker` | `0.22` | `lightPreset.torch.flickerSpeed` | `1.4` |
| `lightPreset.candle.rangeTiles` | `2` | `lightPreset.candle.color` | `#FFD98A` |
| `lightPreset.candle.flicker` | `0.12` | `lightPreset.candle.flickerSpeed` | `2.5` |
| `lightPreset.lantern.rangeTiles` | `8` | `lightPreset.lantern.color` | `#FFF4E0` |
| `lightPreset.lantern.flicker` | `0.22` | `lightPreset.lantern.flickerSpeed` | `1.4` |
| `lightPreset.campfire.rangeTiles` | `12` | `lightPreset.campfire.color` | `#FF8A3D` |
| `lightPreset.campfire.flicker` | `0.35` | `lightPreset.campfire.flickerSpeed` | `1.8` |
| `lightPreset.magic.rangeTiles` | `12` | `lightPreset.magic.color` | `#CFE4FF` |
| `lightPreset.magic.flicker` | `0` | `lightPreset.magic.flickerSpeed` | `0` |

*Keywords:* torch, candle, lantern, campfire, magic light, light tool, light preset, light radius, light range, light
colour, flicker, add light

### Light right-click menu: `lightMenu.*`

The submenus of a light's right-click menu have a **fixed set of entries**; you can change their values but not add or
remove entries. All values are **live**.

- **`lightMenu.range1`**, `lightMenu.range2`, `lightMenu.range3`, `lightMenu.range4`, `lightMenu.range5`, `lightMenu.range6`, `lightMenu.range7`, `lightMenu.range8`, `lightMenu.range9`, `lightMenu.range10` – the ten choices of the **Range** submenu, in tiles (0.1 to 10000). Defaults: 1, 2, 3, 4, 6, 8, 12, 16, 24, 100.
- **`lightMenu.color.warmTorch`**, **`lightMenu.color.candle`**, **`lightMenu.color.neutral`**, **`lightMenu.color.moonlight`**, **`lightMenu.color.arcane`**, **`lightMenu.color.fire`**, **`lightMenu.color.verdant`**, **`lightMenu.color.sunbeam`**, **`lightMenu.color.crimson`**, **`lightMenu.color.frost`**, **`lightMenu.color.rose`**, **`lightMenu.color.toxic`** – colours `#RRGGBB` of the **Color** submenu entries (defaults `#FFB35C`, `#FFD9A0`, `#FFF4E0`, `#A8C8FF`, `#C08CFF`, `#FF6A3D`, `#4DFF8C`, `#FFE34D`, `#FF3B3B`, `#6EF0FF`, `#FF6FCF`, `#C6FF4D`).
- **`lightMenu.flicker.candle.depth`** / `lightMenu.flicker.candle.speed`, **`lightMenu.flicker.torch.depth`** / `lightMenu.flicker.torch.speed`, **`lightMenu.flicker.strongTorch.depth`** / `lightMenu.flicker.strongTorch.speed`, **`lightMenu.flicker.slowPulse.depth`** / `lightMenu.flicker.slowPulse.speed` – depth (0.01 to 1) and speed (0.05 to 20, `1` = normal) of the **Flicker** submenu entries; the *Off* entry is fixed. Defaults: 0.12/2.5, 0.22/1.4, 0.35/1.8, 0.3/0.35.
- **`lightMenu.brightness.dim`**, **`lightMenu.brightness.normal`**, **`lightMenu.brightness.bright`** – brightness (0 to 1) of the **Brightness** submenu entries (defaults 0.4, 0.75, 1).

Older versions stored these as the lists `lightMenu.rangeTiles`, `lightMenu.colors`, `lightMenu.flicker` and
`lightMenu.brightness`; those keys are ignored and removed from the file at startup.

*Keywords:* light menu, context menu, light range menu, colour choices, moonlight, fire, arcane, flicker menu, candle flicker, torch flicker, pulse, light brightness, intensity, dim light, bright light

### `light.defaultRange`
**Default:** `300` · **Range:** 1 to 100000 · **Applies:** live

Range in map pixels used for a light whose saved data contains no range (hand-edited or very old project files).
Lights placed with a tool use their preset range instead.

*Keywords:* default light range, missing range, light radius, old projects

### `light.defaultFlicker`
**Default:** `0.18` · **Range:** 0 to 1 · **Applies:** live

Flicker depth used when a light without saved flicker values gets flicker (old projects, defaults of new data).

*Keywords:* default flicker, flicker depth, old projects

### `light.defaultFlickerSpeed`
**Default:** `1.5` · **Range:** 0.05 to 20 · **Applies:** live

Flicker speed used when a light without saved flicker values gets flicker.

*Keywords:* default flicker speed, old projects

---

## Time of day

The time-of-day buttons (Day, Dawn, Dusk, Night) control outdoor darkness and tint. By default, enclosed rooms use the
Night values and the map's Night ambient-brightness adjustment. Day/Dawn/Dusk daylight enters through exterior
open windows and doors, constrained to each source's own opening. Walls and all closed doors/windows block it.
Interior portals never generate sunlight; open ones can transmit it. Sunlight stays at full strength through the
inner 30% of its eight-tile/eight-aperture-width reach (whichever is larger), then fades gently;
it does not reveal fog. Indoor lights retain their glow and flicker; outdoor lights are visually inactive outside Night.
The global `lighting.indoorDarkness` and `lighting.daylightThroughOpenings` switches control these features;
both are effectively off during Performance mode.

Exterior sunlight sources sit one map grid tile from their opening, independent of its length. Neighbouring
rooms/walls at least one tile away do not block incoming sunlight; closer walls can block it. Walls inside the
receiving room still cast shadows. Clearance uses the map's grid scale, not fog resolution or camera zoom.

Each preset has four values, all **live**, range 0 to 1:

- **`darkness`** – opacity of the darkness over unlit areas for the players (`0` = no darkness, `1` = black). The DM
  sees `lighting.dmDarknessFactor` of it. The per-map ambient brightness slider scales this value.
- **`red`**, **`green`**, **`blue`** – colour of the darkness (0 = black, 1 = full colour channel). For example a dark
  blue night uses a small `blue` value and almost no `red`/`green`.

| Key | Default | Key | Default |
|-----|---------|-----|---------|
| `timeOfDay.day.darkness` | `0` | `timeOfDay.day.red` | `0` |
| `timeOfDay.day.green` | `0` | `timeOfDay.day.blue` | `0` |
| `timeOfDay.dawn.darkness` | `0.5` | `timeOfDay.dawn.red` | `1` |
| `timeOfDay.dawn.green` | `0.45` | `timeOfDay.dawn.blue` | `0.25` |
| `timeOfDay.dusk.darkness` | `0.62` | `timeOfDay.dusk.red` | `0.85` |
| `timeOfDay.dusk.green` | `0.2` | `timeOfDay.dusk.blue` | `0.32` |
| `timeOfDay.night.darkness` | `0.86` | `timeOfDay.night.red` | `0.01` |
| `timeOfDay.night.green` | `0.02` | `timeOfDay.night.blue` | `0.08` |

*Keywords:* day, dawn, dusk, night, sunrise, sunset, darkness, ambient light, ambient colour, mood, atmosphere

---

## Weather

### `weather.defaultIntensity`
**Default:** `0.4` · **Range:** 0.1 to 1 · **Applies:** live

Weather intensity of maps without saved weather and the value the intensity slider returns to when you double-click it.

*Keywords:* weather strength, intensity, rain amount, default weather

### Weather types: `weather.<type>.*`

`<type>` is `rain`, `snow`, `mist`, `dust` (dust motes), `embers` or `thunderstorm`. All values are **live**.

- **`particles`** – number of particles at full intensity on a 1920×1080 screen (0 to 10000; mist 0 to 500). The
  actual number scales with the intensity slider and the screen size; performance mode halves it. For **mist** the
  value is the number of large drifting, smoke-textured fog banks and does not depend on intensity or performance
  mode (intensity changes their opacity). Banks wrap on both axes with edge-crossing copies, maintaining coverage
  at the screen edges as well as the centre. High-contrast smoke patches and smaller banks retain visible billows
  instead of blending into a uniform tint. Textures are cached; changing the mist colour rebuilds them.
  `0` disables the particles (thunderstorm lightning remains active).
- **`color`** – particle colour `#RRGGBB`.
- **`indoors`** – render weather inside enclosed rooms (`true`/`false`). Defaults to `false` for rain, snow and
  thunderstorms, `true` for mist, dust and embers. Room detection uses map walls and portals, not fog or the
  visible wall layer. Open doors/windows do not remove enclosure. Outside-only particles are clipped to room
  boundaries in both views, including when panning, zooming or using Performance mode. The outdoor clipping
  representation is cached independently for each view and refreshed when indoor geometry, the camera or
  canvas dimensions change, rather than rebuilding it for every particle animation frame.
  The house-icon **Weather indoors** toggle in the DM Weather tab reads and saves this setting for the selected
  weather type, affecting all maps. It is disabled for None and can be hidden with `ui.controls.hidden = weather.indoors`.
  It remains available via the local API when hidden.
- **`opacity`** – highest particle opacity (0 to 1). Dust motes twinkle and embers flicker between a fraction of this
  and the full value. Mist bank opacity is this value times the square root of intensity, so smoke texture is
  visible at intermediate intensity. A darker fog body fades in with intensity squared and becomes completely
  opaque at 100%, hiding the map while leaving the billows visible. Nonzero mist opacity controls bank contrast,
  not this opaque endpoint; `0` disables both the banks and fog body. Text and fog-of-war stay above weather.

| Key | Default | Key | Default | Key | Default |
|-----|---------|-----|---------|-----|---------|
| `weather.rain.particles` | `600` | `weather.rain.color` | `#C8D7EB` | `weather.rain.opacity` | `0.42` |
| `weather.snow.particles` | `610` | `weather.snow.color` | `#F5F8FF` | `weather.snow.opacity` | `0.5` |
| `weather.mist.particles` | `70` | `weather.mist.color` | `#DBE3ED` | `weather.mist.opacity` | `0.15` |
| `weather.dust.particles` | `500` | `weather.dust.color` | `#FFF0CD` | `weather.dust.opacity` | `0.48` |
| `weather.embers.particles` | `295` | `weather.embers.color` | `#FF963C` | `weather.embers.opacity` | `0.75` |
| `weather.thunderstorm.particles` | `600` | `weather.thunderstorm.color` | `#C8D7EB` | `weather.thunderstorm.opacity` | `0.42` |

| Indoor setting | Default |
|---|---|
| `weather.rain.indoors` | `false` |
| `weather.snow.indoors` | `false` |
| `weather.mist.indoors` | `true` |
| `weather.dust.indoors` | `true` |
| `weather.embers.indoors` | `true` |
| `weather.thunderstorm.indoors` | `false` |

*Keywords:* rain, snow, mist, fog bank, dust, embers, sparks, ash, particles, weather effect, storm, blizzard, thunderstorm, lightning, flash, frequency, interval

### Thunderstorm lightning

Thunderstorms combine rain with screen-wide lightning bursts that lift ambient map darkness but never reveal fog of war.
With `weather.thunderstorm.indoors = false` (the default), lightning only lights outdoor areas and the occluded
light footprint entering through open exterior windows/doors. Indoor opening light follows the exact same flash
and fade as outdoors, including at Night when no daylight is present. Walls and closed openings block it;
open interior portals may transmit it but do not generate it. Setting this flag to `true` restores unrestricted
indoor rain and lightning. Flash brightness, opacity and colour apply to opening light too.
Each strike contains 3-5 closely clustered flashes with irregular spacing, varied brightness and overlapping fade-outs.
The flashes arrive within the first 40% of the burst, leaving a lingering glow that fades smoothly through the rest.
The Weather intensity slider controls only rain. **Lightning interval** in the Weather tab controls the average
time between strikes (2-120 seconds, lower = more frequent), with deterministic natural variation. It is saved per
map as `weather.lightningIntervalSeconds`, shared across levels and undoable. Double-click restores the default.
Animations off disables lightning; Performance mode retains the same strike schedule at its weather animation
rate. Freezing the player view keeps its captured frame.

| Setting | Default | Range | Purpose |
|---------|---------|-------|---------|
| `weather.thunderstorm.defaultIntervalSeconds` | `7` | 2-120 | Initial per-map interval and slider reset value; does not override a saved map's interval. |
| `weather.thunderstorm.flashDurationSeconds` | `0.7` | 0.2-1.5 | Total burst duration in seconds, including closely clustered flashes and their lingering fade-out. |
| `weather.thunderstorm.flashBrightness` | `1` | 0-1 | Strength lifting ambient darkness; 1 fully restores map brightness at the peak. |
| `weather.thunderstorm.flashOpacity` | `0.25` | 0-1 | Peak opacity of the pale highlight below fog and text. |
| `weather.thunderstorm.flashColor` | `#E8EEFF` | Colour | Highlight colour. |

All settings apply live. Lightning is visual only: it creates no light source, changes no visibility polygons and
never edits the fog mask. To disable flashes entirely, set both flash brightness and flash opacity to zero.

---

## Audio

The ambient audio feature: a library of music and sound effects, one playing music category plus any number of
looping sound effects, and the waveform window that cuts long recordings into clips. See
[the audio chapter of the user guide](USER_GUIDE.md#18-ambient-audio) for how it is used.

**Loop current song** in the audio overlay is session-only and defaults to off on every application start.
It is also available through the `audio.musicLoop` API control, but has no persisted settings-file entry.

Loudness matching and manual per-file gain overrides are stored in the audio library's `library.json`, not in
this settings file. New imports and clips are automatically matched toward -23 LUFS, with peak-safe boosting;
use **Loudness...** in the audio library to override a file or restore its automatic level. Manual overrides allow
-60 to +24 dB; gains above the file's peak-safe headroom use a lookahead peak limiter (-1 dBFS sample ceiling).
Playback copies are prepared in the background; active playback keeps its position when copies change.
Master and channel volume settings below continue to scale these adjusted levels. There are no global limiter settings.

### `audio.enabled`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** immediately

Turns the whole audio feature on or off. With `false` the transport group in the status bar and the audio overlay
are gone, nothing is loaded and no audio thread runs, so the feature costs nothing on low-end machines.
Changing this setting starts or stops A's audio controls and engine immediately, including its API
endpoints. A connected B follows A's enabled state without starting local audio output. Changing
`audio.folder` still takes effect after restarting A; remote controls report that pending restart.

*Keywords:* music, ambient audio, sound, soundscape, audio off, disable music

### `audio.folder`
**Default:** `dmmap-audio` · **Values:** folder path · **Applies:** restart required

Where the audio library lives: the index `library.json`, the imported audio files in `files/` and the cached
waveforms in `peaks/`, plus prepared PCM WAV copies in `files/playback/` (peak-safe playback) and
`files/limited/` (manual gain limiter renders). Existing prepared copies must be moved into these subfolders
manually, keeping their file names; the values in `library.json` do not need to change.
These copies preserve the originals but consume extra disk space. A relative path starts next to the settings
file; absolute paths are used as they are. Put it on a fast drive if the library is large.

*Keywords:* audio folder, music folder, library path, sound storage, audio location

### `audio.shuffle`
**Default:** `true` · **Values:** `true`/`false` · **Applies:** live

Plays the tracks of a music category in a random order (`false` plays them in the order of the library). The shuffle
never repeats a track until the category has been played through.

*Keywords:* shuffle, random, playlist order, repeat, music order

### `audio.musicCrossfadeSeconds`
**Default:** `4` · **Range:** 0 to 30 seconds · **Applies:** live

The music channel's own crossfade, used for **every automatic music transition**: one song following another, a
single-song category repeating itself (even with Loop current song off) and Loop current song repeating the current
track. It reuses the sound-effect loop mechanism: about this many seconds plus 10 s before a song ends, the
upcoming song is preloaded as a silent second voice, then both overlap with an equal-power blend, so a category
never falls silent or dips in loudness between songs. Limited to half the ending track's length. `0` switches hard
at the end of the track (still using the preloaded voice). Unknown track lengths, preloads that are not ready in
time and failed preloads fall back to the end-of-track event. Manual previous/next use a short linear fade of at
most 1.5 s. Independent of `audio.effectLoopCrossfadeSeconds`.

*Keywords:* crossfade, fade, blend tracks, gapless, transition, music loop, repeat song, single song, preload

### `audio.effectFadeSeconds`
**Default:** `1.5` · **Range:** 0 to 30 seconds · **Applies:** live

Fade in and fade out time of a looping sound effect when it is switched on or off, so rain or wind never starts
abruptly. Momentary (non-looping) effects ignore this setting: they start at the configured volume immediately
and stop without a fade, including when evicted by the simultaneous-play limit. Global mute still affects them.

*Keywords:* effect fade, ambience fade, fade in, fade out, sound effect

### `audio.effectLoopCrossfadeSeconds`
**Default:** `0.5` · **Range:** 0 to 5 seconds · **Applies:** live

Overlap between consecutive repetitions of a sound effect. The next repetition is preloaded and blended with
an equal-power crossfade to mask small playback restart gaps, especially for rain and wind ambience. Limited
to half the clip length. `0` disables the overlap. Pause freezes both repetitions and their blend; stop and mute
affect both. The clip editor uses the same blend for its selected or visible loop range, limited to half that
range; exported clips still contain the original samples. This is separate from the effect's start/stop fade.
Effects with **Looping** unchecked in the library right-click menu do not repeat or use this overlap. They are
momentary triggers, never selected; each click or API call starts an independent, potentially overlapping play.
Looping defaults to on and is saved per effect in the library, not in the settings file.

*Keywords:* loop, rain, wind, seamless, gapless, overlap, effect crossfade

### `audio.effectLoopUpdateFps`
**Default:** `30` · **Range:** 1 to 60 · **Applies:** restart required

Audio-only update rate while effects are running and while a music crossfade is pending or running (including
linear manual-skip fades), so loop and music blends progress smoothly. This does not
wake the map renderer or increase the now-playing readout rate (`audio.updateFps`). Higher values cost a little
more CPU. The timer runs at the higher of the two configured rates.

*Keywords:* loop, crossfade, smooth, sound effects, music crossfade, audio fps, performance

### `audio.panicFadeSeconds`
**Default:** `1` · **Range:** 0 to 10 seconds · **Applies:** live

How fast everything fades out when the mute button in the audio overlay is pressed, and back in when it is pressed
again.

*Keywords:* panic, mute, silence, fade out all, emergency mute

### `audio.maxEffects`
**Default:** `32` · **Range:** 1 to 64 · **Applies:** live

How many sound effect instances may play at the same time, counting every overlapping play-once trigger separately.
Each looping effect uses a playing stream and a preloaded next stream
(both play during an overlap), so lower values protect weak
hardware; switching on one more effect than allowed stops the one that has been running longest.

*Keywords:* sound effects, simultaneous, layers, mixing limit, performance

### `audio.updateFps`
**Default:** `4` · **Range:** 1 to 60 · **Applies:** restart required

How often per second the audio engine updates long fades and the now-playing readout. The default costs almost no
frame time. While effects or music crossfades are active, `audio.effectLoopUpdateFps` provides faster updates for
their short equal-power blends; readouts remain at this rate.

*Keywords:* audio update rate, fade smoothness, audio performance, tick rate

### `audio.overlayFadeSeconds`
**Default:** `0.15` · **Range:** 0 to 2 s · **Applies:** live

How long the audio overlay takes to fade in and out when it is opened with the Audio button in the status bar.
`0` shows and hides it instantly.

*Keywords:* audio overlay, fade in, open animation, music overlay, status bar

### `audio.waveformFrameMs`
**Default:** `50` · **Range:** 5 to 500 ms · **Applies:** live

Length of one analysed frame of the waveform in the cut window. The resolution no longer depends on how long the file
is, so zoomed views stay sharp on a two-hour recording. Smaller values detect gaps more precisely and make the cache
file bigger; changing the value discards the cached analyses once.

*Keywords:* waveform, resolution, detail, cut window, peaks, zoom, frame length

### `audio.cut.autoThreshold`
**Default:** `true` · **Applies:** live

Derive the silence level of the song detection from each file instead of using a fixed value. A quiet ambience mix and
a loud battle mix then both split correctly without changing any setting. Turn this off to go back to the fixed
`audio.cut.silenceDb`.

*Keywords:* automatic detection, silence threshold, detect songs, split, out of the box

### `audio.cut.dropDb`
**Default:** `26` · **Range:** 6 to 60 dB · **Applies:** live

How far below the level of the music the automatic silence threshold sits. Lower values split more eagerly. Only used
when `audio.cut.autoThreshold` is on. If the file does not split at all, the detection automatically retries with a
higher threshold, so this rarely needs changing. The default was measured against a corpus of real one-hour uploads:
at `30` the threshold sits below the short fades a playlist cuts its songs with, so audible cuts are missed, while
`audio.cut.minGapDropDb` still keeps quiet passages inside a single piece from splitting it.

*Keywords:* automatic threshold, detect songs, split, sensitivity, loudness

### `audio.cut.silenceDb`
**Default:** `-45` · **Range:** -90 to 0 dB · **Applies:** live

Everything quieter than this counts as silence when the cut window detects the songs inside a long recording. Only
used when `audio.cut.autoThreshold` is off. Raise it (towards `0`) for recordings with a noisy background.

*Keywords:* silence threshold, detect songs, split, gap detection, loudness

### `audio.cut.minGapDropDb`
**Default:** `18` · **Range:** 0 to 60 dB · **Applies:** live

How much quieter than the music around it a gap has to be before it counts as the border between two songs. This is
the main defence against false positives: a quiet passage inside one long piece is not 18 dB below its own
surroundings, so it does not split the piece. Set it to `0` to accept every gap.

*Keywords:* false positives, gap contrast, detect songs, split, quiet passages

### `audio.cut.minSilenceSeconds`
**Default:** `1.5` · **Range:** 0.1 to 60 seconds · **Applies:** live

How long a quiet passage has to be before the detection treats it as the gap between two songs, no questions asked.
A shorter gap still counts when it is *isolated*, that is when the music runs uninterrupted for at least a minute
either side of it: playlists often cut from one song to the next with a fade of only a few hundred milliseconds,
while the short rests inside percussive music come in dense clusters. Gaps below 150 ms are never considered.

*Keywords:* gap length, silence length, split songs, detection

### `audio.cut.minTrackSeconds`
**Default:** `20` · **Range:** 1 to 3600 seconds · **Applies:** live

Detected pieces shorter than this are ignored, so applause or a single chord does not become its own clip.

*Keywords:* minimum song length, ignore short, detection, clip length

### `audio.cut.detectChanges`
**Default:** `true` · **Applies:** live

Also propose a border where the music changes character, not only where it falls silent. Many hour-long ambience
uploads crossfade their songs into each other and contain no gap at all; without this they cannot be split. The
detection compares a timbre fingerprint of every second of the file and marks the points where two internally
similar stretches meet that do not resemble each other. Repeated passes of the same looped piece are proposed only
once.

*Keywords:* crossfade, no gaps, change of music, detect songs, split, novelty

### `audio.cut.changeWindowSeconds`
**Default:** `45` · **Range:** 5 to 300 seconds · **Applies:** live

How much audio before and after each moment is compared when looking for a change of character, and at the same time
the closest two such borders can be. Longer windows find only large-scale borders and ignore the section structure
inside a single piece; shorter windows propose more, smaller pieces.

*Keywords:* change detection, window, scale, detect songs, split

### `audio.cut.changeSensitivity`
**Default:** `5` · **Range:** 0.5 to 20 · **Applies:** live

How far a change of character has to stand out from the rest of the file, counted in robust deviations of the
measured curve. Lower it if a recording is split into too few songs, raise it if too many are proposed.

*Keywords:* change detection, sensitivity, too many tracks, too few tracks, split

### `audio.cut.detectLoops`
**Default:** `true` · **Applies:** live

Recognise a recording that is one piece repeated back to back and propose that piece once, instead of leaving the
whole file as a single clip. Such a file defeats the change detection above: when every border is equally strong and
evenly spaced, none of them stands out, so nothing is proposed at all. The loop length is instead read off the
self-similarity of the file, and the repetitions are only cut where the loop really holds, so a mix that merely
*ends* in a loop keeps its varied beginning. The status line reports how often the piece repeats.

*Keywords:* loop, repeated, same song again, one hour version, split

### `audio.cut.edgeGrabPixels`
**Default:** `6` · **Range:** 1 to 40 px · **Applies:** live

How close to a border of the highlighted range in the cut window the mouse has to be before pressing drags that
border instead of starting a new selection. Within this distance the cursor turns into a horizontal resize arrow.
Only the highlighted range (the one selected detected track, or a range dragged by hand) has such handles, so the
borders of the other proposals cannot be moved by accident. Raise it if you find the borders hard to grab, lower it
if you often move a border while meaning to select a new range. Hold `Shift` while pressing to always start a new
selection.

*Keywords:* drag border, move track start, move track end, cut window, handle, grab, tolerance

### `audio.masterVolume`
**Default:** `0.8` · **Range:** 0 to 1 · **Applies:** managed by the app

The master volume slider of the Audio sidebar section. It scales music and sound effects together.

*Keywords:* master volume, loudness, overall volume

### `audio.musicVolume`
**Default:** `0.7` · **Range:** 0 to 1 · **Applies:** managed by the app

The volume slider of the music channel.

*Keywords:* music volume, background music loudness

### `audio.effectsVolume`
**Default:** `0.6` · **Range:** 0 to 1 · **Applies:** managed by the app

The volume slider of the sound effect channel.

*Keywords:* effect volume, ambience loudness, sound effects

### `audio.lastCategory`
**Default:** empty · **Values:** category id · **Applies:** managed by the app

The music category that was selected when the application was closed; it is preselected on the next start.

*Keywords:* last category, remember, startup music

### `audio.lastDirectory`
**Default:** empty · **Values:** folder path · **Applies:** managed by the app

The folder the last audio import came from, used as the starting folder of the import dialog.

*Keywords:* import folder, last folder, file dialog

---

## Performance mode

These values are used only while **performance mode** is on (`ui.performanceMode`, toggle at the bottom left). They
never change a project. All values are **live**.

Performance mode also temporarily disables `lighting.indoorDarkness` and `lighting.daylightThroughOpenings`.
Their configured values are preserved and restored when the mode is switched off.

### `performance.interactionFps`
**Default:** `20` · **Range:** 1 to 240 · **Applies:** live

Frame rate while interacting with the map in performance mode (never above `render.targetFps`).

*Keywords:* performance fps, interaction frame rate, slow computer

### `performance.idleFps`
**Default:** `5` · **Range:** 1 to 240 · **Applies:** live

Frame rate when nothing moves in performance mode (`render.idleFps` is used if it is lower).

*Keywords:* performance idle fps, power saving, battery

### `performance.animationFps`
**Default:** `10` · **Range:** 1 to 240 · **Applies:** live

Frame rate of moving effect textures and weather in performance mode; texture animation also advances in steps of
this rate. Light flicker is always off in performance mode.

*Keywords:* performance animation, texture animation speed, choppy animation

### `performance.lightMapScale`
**Default:** `8` · **Range:** 1 to 32 · **Applies:** live

Light map resolution divisor in performance mode (see `lighting.lightMapScale`). `8` computes a quarter of the light
pixels of the normal value `4`, before the pixel budget raises the divisor further.

*Keywords:* performance lighting, light quality, shadow resolution

### `performance.lightMapMaxPixels`
**Default:** `5000` · **Range:** 1000 to 8000000 · **Applies:** live

Maximum pixels in each DM/player light map during performance mode. The lower of this budget and
`lighting.lightMapMaxPixels` is used, so a stricter normal budget is preserved. The resolution divisor is raised
until the rounded image dimensions fit this budget. This reduces lighting work on large displays even when
the normal automatic pixel budget already requires a divisor greater than `performance.lightMapScale`.

*Keywords:* performance lighting, pixel budget, 4K, low end, light map

### `performance.maxFeatherPasses`
**Default:** `6` · **Range:** 1 to 24 · **Applies:** live

Most soft-edge (feather) passes of textured effects in performance mode (normally `texture.featherPasses`).

*Keywords:* soft edges, feather, texture quality, performance effects

### `performance.imageLevelBias`
**Default:** `2` · **Range:** 0 to 8 · **Applies:** live

Large map images are drawn from tiles this many detail levels coarser in performance mode; each level halves the
resolution. `0` keeps full image quality.

*Keywords:* image quality, map resolution, blurry map, texture memory, GPU

### `performance.fogFade`
**Default:** `false` · **Values:** `true`/`false` · **Applies:** live

Whether fog keeps fading in and out in performance mode (with the normal fade settings and the coarser performance
mode fog). Off by default because every fading frame redraws the fog image.

*Keywords:* fog fade performance, fog animation, slow computer

---

## Storage and caches

### `library.folder`
**Default:** `dmmap-projects` · **Applies:** restart

Folder of the map library (the map browser on the left). The default relative path `dmmap-projects` is next to the
audio library folder (`dmmap-audio` by default). Relative paths are resolved against the folder containing
`dmmt-settings.ini`; an absolute path (for example a cloud-synced folder like `D:\Dropbox\DnD maps`) is used as is.
The folder is created if it does not exist.

*Keywords:* map library, projects folder, save location, storage, Dropbox, OneDrive, network drive, campaign folder

### `cache.imageTiles`
**Default:** `96` · **Range:** 8 to 4096 · **Applies:** live

Number of map image tiles kept in memory for large map images (each up to `cache.imageTileSize`² pixels, about 4 MB at
the default size). More tiles mean less reloading while panning, but more memory.

*Keywords:* memory, RAM, tile cache, large maps, panning, image cache

### `cache.imageTileLoadQueue`
**Default:** `48` · **Range:** 4 to 4096 · **Applies:** live

Most image tile loads waiting at once. When panning fast, older requests are dropped so the tiles you are looking at
load first.

*Keywords:* tile loading, queue, panning, large maps

### `cache.retentionDays`
**Default:** `60` · **Range:** 1 to 3650 · **Applies:** restart

Cached tile pyramids of large images on disk are deleted when they were not used for this many days. They are rebuilt
automatically when needed.

*Keywords:* disk cache, cleanup, disk space, cache age, temporary files

### `cache.imageTileSize`
**Default:** `1024` · **Range:** 256 to 4096 · **Applies:** live (next image load)

Edge length in pixels of the tiles of large map images. Changing it builds new image caches (the first load of each
large image takes longer once).

*Keywords:* tile size, image tiles, large maps, GPU texture

### `cache.overviewMaxSize`
**Default:** `4096` · **Range:** 512 to 8192 · **Applies:** live (next image load)

Images with at most this many pixels per side are drawn directly; larger ones are split into a tile pyramid. It is
also the size of the downscaled overview of large images. Some graphics cards cannot handle textures above 4096 or 8192
pixels. Changing it builds new image caches.

*Keywords:* texture size, maximum image size, GPU limit, large maps, pyramid, overview

### `cache.jpegQuality`
**Default:** `0.92` · **Range:** 0.1 to 1 · **Applies:** live (next image load)

JPEG quality of cached tiles of large images without transparency (images with transparency use PNG). Lower values
save disk space but show compression artefacts. Changing it builds new image caches.

*Keywords:* JPEG, compression, image quality, disk space, artefacts

### `cache.textureTiles`
**Default:** `128` · **Range:** 8 to 4096 · **Applies:** live

Number of generated effect texture tiles (one per texture and colour combination) kept in memory. Must be larger than
the number of texture/colour combinations visible at once, otherwise textures are regenerated every frame.

*Keywords:* texture cache, effect textures, memory, stutter

### `handout.recentMax`
**Default:** `100` · **Range:** 0 to 1000 · **Applies:** live

Number of pasted images kept in the **Recent** list of the handout window. Every pasted image is stored there (as a PNG
in the folder `dmmap-handouts` next to `dmmt-settings.ini`) so it survives restarts; when the limit is exceeded the
oldest images are deleted. Lowering the value trims the list the next time the handout window opens or an image is
pasted. `0` turns the recent list off and stores nothing.

*Keywords:* recent handouts, handout history, pasted images, image library, reuse handouts, disk space

---

## User interface

### `ui.tooltipDelayMs`
**Default:** `300` · **Range:** 0 to 10000 · **Applies:** restart

Milliseconds the mouse must rest on a button or control before its tooltip appears.

*Keywords:* tooltip, hint, hover help, delay, popup

### `ui.tooltipDurationSeconds`
**Default:** `12` · **Range:** 1 to 600 · **Applies:** restart

Seconds a tooltip stays visible.

*Keywords:* tooltip, hint, hover help, duration, popup

### `ui.libraryAutoExpandMs`
**Default:** `700` · **Range:** 0 to 10000 · **Applies:** restart

Milliseconds a dragged map must hover over a closed folder of the map library before the folder opens.

*Keywords:* drag and drop, map library, folder, auto expand, spring-loaded folder

### `ui.wallColor`
**Default:** `#FF2A2A` · **Format:** `#RRGGBB` · **Applies:** live

Colour of walls in the DM view (walls are never shown to players).

*Keywords:* wall colour, wall color, building, line colour

### `ui.wallOpacity`
**Default:** `0.9` · **Range:** 0 to 1 · **Applies:** live

Opacity of walls in the DM view.

*Keywords:* wall transparency, wall alpha, building

### `ui.doorOpenColor`
**Default:** `#32CD32` (green) · **Format:** `#RRGGBB` · **Applies:** live

Colour of **open doors** in the DM view: the door line, the ring of the round door badge and (lightened) the door
icon inside the badge. Doors are never shown to players. Hovering a door draws a lighter glow in the same colour.

*Keywords:* door colour, door color, open door, door state, door badge, door icon, interactable, portal

### `ui.doorClosedColor`
**Default:** `#E0473C` (red) · **Format:** `#RRGGBB` · **Applies:** live

Colour of **closed doors** in the DM view (line, badge ring and icon). Pick a colour that differs clearly from
`ui.doorOpenColor` and `ui.wallColor` so you can tell the door state at a glance.

*Keywords:* door colour, door color, closed door, locked door, door state, door badge, door icon, interactable, portal

### `ui.windowOpenColor`
**Default:** `#32CD32` (green) · **Format:** `#RRGGBB` · **Applies:** live

Colour of **open windows** in the DM view (line, badge ring and icon). The built-in default matches open doors,
but this remains an independent setting; existing explicit window colours are preserved.

*Keywords:* window colour, window color, open window, window state, window badge, interactable, portal

### `ui.windowClosedColor`
**Default:** `#E0473C` (red) · **Format:** `#RRGGBB` · **Applies:** live

Colour of **closed windows** in the DM view (line, badge ring and icon). The built-in default matches closed doors,
but this remains an independent setting; existing explicit window colours are preserved.

*Keywords:* window colour, window color, closed window, window state, window badge, interactable, portal

### `ui.gridOpacity`
**Default:** `0.08` · **Range:** 0 to 1 · **Applies:** live

Opacity of the player grid overlay and the DM background grid. Adjust with the 0-100% slider beside the grid toggle
on the second row of the Player view DM controls. The percentage is shown alongside the slider; changes apply
immediately and are remembered across maps and restarts. Does not affect grid lines baked into map images.

*Keywords:* grid, grid lines, grid visibility, square grid, battle map grid

---

## Effect textures

Textured effects (smoke, fire, water, ...) are procedural, tiling textures made of one to six animated layers. Their
defaults can be changed here. All texture values are **live**: edit the file, switch back to the application and the
textures update immediately. Colour, opacity and *emits light* are start values that are copied into an effect when
you pick the texture; existing effects keep their own colour and opacity.

### `texture.tileCells`
**Default:** `4` · **Range:** 0.25 to 64 · **Applies:** live

Size of one texture tile in grid cells. Smaller values give a finer, more repetitive pattern; larger values a coarser
one. Applies to all textures.

*Keywords:* texture scale, pattern size, texture size, tiling

### `texture.featherCells`
**Default:** `0.9` · **Range:** 0 to 5 · **Applies:** live

Width of the soft edge of textures with `softEdges = true`, in grid cells.

*Keywords:* soft edge, feather, blur edge, texture edge

### `texture.featherPasses`
**Default:** `8` · **Range:** 1 to 24 · **Applies:** live

Number of smoothing steps of the soft edge. More passes give a smoother edge but cost time when an effect is drawn.
Performance mode uses at most `performance.maxFeatherPasses`.

*Keywords:* soft edge quality, feather steps, smoothness

### Per texture: `texture.<kind>.<property>`

`<kind>` is one of: `smoke`, `fire`, `water`, `lava`, `acid`, `ice`, `lightning`, `arcane`, `darkness`, `mist`,
`blood`, `web`, `holy`, `grease`, `sand`, `wind`, `radiation`, `poison`, `swamp`, `rubble`, `thorns`, `force`,
`necrotic`, `portal`.

#### `texture.<kind>.color`
Default colour `#RRGGBB` given to a new effect when this texture is picked. The texture is colourised with the effect
colour, so any texture can be recoloured (orange water looks like lava). Invalid colours are ignored.

*Keywords:* texture colour, effect colour, spell colour

#### `texture.<kind>.opacity`
Default opacity (0.05 to 1) given to a new effect when this texture is picked.

*Keywords:* texture opacity, effect transparency, alpha

#### `texture.<kind>.softEdges`
`true` fades the texture out towards the shape edge (smoke, mist, fire); `false` keeps a crisp edge (water, ice, web).

*Keywords:* soft edge, hard edge, feather, blur

#### `texture.<kind>.emitsLight`
`true` makes new effects with this texture glow and light up their surroundings in the effect colour (fire, lava,
holy light). It is only the default applied when the texture is picked: the bulb toggle can switch light on or off
for any effect (also textures set to `false` and flat colour) at any time.

*Keywords:* glowing effect, light source, emissive, fire light, lava glow

#### `texture.<kind>.lightStrength`
Brightness (0 to 1) of the light an emitting effect gives off.

*Keywords:* glow strength, effect light brightness

#### `texture.<kind>.lightRange`
How far (0 to 20 grid cells) the light of an emitting effect reaches beyond the shape edge.

*Keywords:* glow range, effect light radius

#### `texture.<kind>.lightFlicker`
Flicker depth (0 = steady, 1 = deep dips) of the light of an emitting effect.

*Keywords:* glow flicker, fire flicker, lightning flash

#### `texture.<kind>.lightFlickerSpeed`
Flicker speed (0.05 to 20, `1` = normal) of the light of an emitting effect.

*Keywords:* glow flicker speed, flash speed

#### Animation layers: `texture.<kind>.layer<N>.<property>`
Each texture is drawn as one or more layers of the same tile, scrolled and scaled differently to create movement and
depth. `<N>` starts at 1. The default file lists the built-in layers of each texture (see the table below); you can add
more layers up to `layer6` by adding at least the `scale` line of the new layer (missing properties of a new layer
default to no movement, scale 1 and opacity 0.8). A new layer is only picked up if all lower numbers exist.

- **`speedX`**, **`speedY`** – scroll speed in texture tiles per second (negative = left/up). Example: fire rises with
  a negative `speedY`. Arcane uses these speeds as a gentle directional bias and to control the strength of smooth
  random wandering; setting both to zero stops drift. Its built-in single layer uses speeds `0.004` / `-0.002`,
  scale `0.75`, opacity `0.95`, pulse depth `0.18` and pulse frequency `0.35`. Existing layer overrides are preserved.
- **`scale`** – size of this layer's pattern (0.1 to 16, bigger = larger pattern).
- **`opacity`** – opacity of the layer (0 to 1).
- **`pulseDepth`** – how much the layer opacity pulses (0 = constant, 1 = fades out completely).
- **`pulseHz`** – pulses per second (≥ 0).

*Keywords:* texture animation, scroll speed, flow direction, drift, layer, pulse, shimmer, animated texture, wind
direction, river flow

#### Texture defaults

The table lists the default of every per-texture property and the number of built-in animation layers. The layer values
are listed in `dmmt-settings.default.ini`.

| Texture | color | opacity | softEdges | emitsLight | lightStrength | lightRange | lightFlicker | lightFlickerSpeed | layers |
|---|---|---|---|---|---|---|---|---|---|
| `smoke` | `#9A9A9A` | 0.75 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `fire` | `#FF4A1A` | 0.9 | true | true | 0.85 | 3 | 0.3 | 1.6 | 2 |
| `water` | `#2A7BE0` | 0.55 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `lava` | `#E01A08` | 1 | false | true | 0.7 | 2.5 | 0.12 | 0.5 | 2 |
| `acid` | `#6BD62A` | 0.85 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `ice` | `#9AD8FF` | 0.75 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `lightning` | `#8FB4FF` | 0.9 | true | true | 0.9 | 3 | 0.6 | 4 | 2 |
| `arcane` | `#B36BFF` | 0.85 | false | true | 0.6 | 2 | 0.1 | 0.8 | 1 |
| `darkness` | `#3B2160` | 1 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `mist` | `#D8E4EA` | 0.75 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `blood` | `#8A0A0A` | 1 | false | false | 0.5 | 2 | 0 | 0.8 | 1 |
| `web` | `#E8E8E8` | 1 | false | false | 0.5 | 2 | 0 | 0.8 | 1 |
| `holy` | `#FFD85A` | 0.85 | true | true | 0.9 | 3.5 | 0.05 | 0.8 | 2 |
| `grease` | `#1C1A16` | 0.85 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `sand` | `#D9B26A` | 0.75 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `wind` | `#DDEEEE` | 0.65 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `radiation` | `#7CFF3A` | 0.75 | true | true | 0.5 | 2 | 0.1 | 0.8 | 2 |
| `poison` | `#8FC12A` | 0.75 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `swamp` | `#4E5A2C` | 0.9 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `rubble` | `#8C867C` | 1 | false | false | 0.5 | 2 | 0 | 0.8 | 1 |
| `thorns` | `#4F7A2A` | 0.95 | false | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `force` | `#5AC8FF` | 0.85 | false | true | 0.6 | 2 | 0.1 | 0.8 | 2 |
| `necrotic` | `#5B2A86` | 0.9 | true | false | 0.5 | 2 | 0 | 0.8 | 2 |
| `portal` | `#8A4DFF` | 0.9 | true | true | 0.6 | 2 | 0.1 | 0.8 | 2 |

---

## Other (unknown) keys

Lines with keys the application does not know (typos, settings of other versions) are not deleted. They are moved to a
section `# ---- Other ----` at the end of the file. Check this section if a setting you edited seems to have no effect –
the key is probably misspelled.

*Keywords:* unknown setting, typo, misspelled key, not working, ignored setting
