# DM Link (LAN remote control)

## Overview

DM Link lets a second DM PC (B) control a host PC (A) over the local network. Open the **DM Link** tab
(network icon at the right of the left sidebar tabs; hideable via Settings > DM controls tabs) on both PCs.
Both must run the same remote compatibility version (see [Compatibility](#compatibility)).

Both PCs use the normal DM interface, with independent cameras, tools and selections. Completed edits,
shared Undo/Redo, map and token libraries and settings synchronize. There is no video streaming, and
unfinished drawing previews stay local. Player windows and all audio output run only on A. A remains
authoritative when edits overlap.

DM Link is strictly opt-in. Standalone editing starts no remote listeners, discovery, polling, remote
library scans, synchronization snapshots or artwork hashing. Opening the DM Link tab alone does not host
or connect, and hosting must be started explicitly for every session. DM Link is a LAN feature, not an
Internet relay; no router ports are forwarded. It is separate from [Online Play](ONLINE_PLAY.md), which
serves players in browsers.

## Connecting

1. On A, choose **Host a session**, select its LAN interface and click **Start hosting**.
2. On B, choose **Connect to a session > Discover LAN hosts**. The first discovered host is selected
   automatically; pick another if needed, then click **Request control**.
3. A's session window opens a popup for the request. Click **Allow once** to connect, **Always allow**
   to remember that client (its future requests are granted automatically) or **Block** to ignore its
   future requests.

Nothing needs to be copied, and the discovered-host flow needs no pairing code or fingerprint check.
Repeat the same discover, request and approve steps for each new hosting session: host certificates
and credentials exist only for one hosting session.

Remembered clients are listed on A under **Allowed and blocked clients**, where they can be removed.
They are matched by client name and IP address, which are not authenticated.

Only one remote client is admitted. A new request from a reconnecting client is still offered while
the old connection seems alive, and allowing it closes the old connection.

Discover LAN hosts runs a 1.5-second IPv4 multicast search (group 239.255.77.84, UDP port 7074, TTL 1)
and shows at most 64 hosts. Only a hosting PC answers. A discovery reply contains the session name,
ports, compatibility version and the session certificate pin, never pairing codes or credentials.
If the interface does not support multicast, the LAN is IPv6-only or multicast is blocked, use the
manual route below; a discovery failure does not stop hosting.

```mermaid
sequenceDiagram
    participant B as B (connecting DM)
    participant A as A (host)
    A->>A: Start hosting (listeners and discovery responder)
    B->>A: Discover LAN hosts (UDP multicast, port 7074)
    A-->>B: Session name, ports, compatibility version, certificate pin
    B->>A: Request control over TLS 1.3, pinned to A's session certificate
    Note over A,B: Compatibility versions are compared. A mismatch is rejected before approval.
    A->>A: Approval popup with Allow once, Always allow or Block
    A-->>B: Approval grants a session credential
    B->>A: Connect with the credential
    A-->>B: Settings, workspace and library state (artwork over the asset channel)
    loop While connected
        B->>A: Edits as host-owned operations
        A-->>B: Accepted state and results
    end
    Note over A,B: Connection lost, edits pause until B chooses Reconnect
    B->>A: Reconnect with the same credential and recover the in-flight command
    B->>A: Disconnect restores B's local workspace
    A->>A: Revoke or Stop hosting ends access
```

## Security on a trusted LAN

The discovered-host flow is for a **trusted LAN**. Discovery names and certificate fingerprints are
unverified hints, not proof of identity: approve only an expected request on the intended A, checking
its claimed client name and source address.

Control and asset connections use TLS 1.3 and are strictly pinned to the selected session
certificate, but discovery alone does not protect B against an attacker impersonating A on the LAN.
Requests are rate-limited and expire, and no workspace data is exposed before A approves. The
approval is bound to the connection that made the request.

For independent host verification, or when discovery is blocked, expand the advanced manual controls:
copy A's connection details, verify the fingerprint separately, enter its short-lived pairing code and
connect. A still approves. The default ports are 7072 (control) and 7073 (artwork). Copied connection
details never contain pairing codes or reconnect credentials.

Access is remembered only if A picks **Always allow** or **Block**. Private keys, pairing codes and
reconnect credentials are never saved. The setup window remembers only explicitly submitted non-secret
values (session and client names, the host binding address, the last client destination and both
ports) in `remote-session/setup.properties` next to the settings file. Saved values never start
hosting, discovery or a connection by themselves.

## Windows private-LAN permission

In the packaged Windows app, **Start hosting** checks private-LAN permission. If needed, choose
**Allow private LAN access** and approve Windows' administrator prompt; no commands need to be copied.

- The permission is restricted to this executable, the selected control and artwork TCP ports and
  discovery UDP port 7074, inbound from the local subnet on Private networks.
- It is stored in Windows Firewall, not in the settings file, and persists across restarts and updates
  at the same location. Moving the app or changing ports may require permission again.
- **Private LAN access** also offers **Check access** and **Remove permission**. Check access looks at
  the network profile and the app's rules; it does not prove that B can reach A. Remove permission
  removes only the rules of this app location.
- Nothing changes without explicit consent; **Host without changes** uses existing permissions.
  Public network profiles are never changed or granted access. Only mark trusted networks Private in
  Windows Settings.

Development runs, shared Java runtimes and other operating systems do not configure Windows rules; use
the operating system's normal network permissions there. Configured rules do not prove reachability:
VPNs, security software and guest-network isolation can still block connections. Manual connection
still works if only multicast is blocked.

## Working while connected

**Settings.** While connected, B uses A's settings in memory; B's own `dmmt-settings.ini` is not
overwritten. A change made on B is a request to A and takes effect only after A accepts and saves it.
A conflicting change on A, or a failed save, is reported on B and keeps the previous value. Settings
of the [browser-local and machine-local kind](SETTINGS.md#remote-session-settings-ownership) stay on B.

**Libraries and files.** **Browse host** selects A's map and audio library folders; it lists folder
names only, never file contents, and creates no folders. Source-file pickers stay local to B. Imports
upload verified content to A, maps and tokens are created and saved in A's libraries, and exports
download to a destination chosen on B. Drag maps, multilevel maps or folders in B's map library onto a
folder or the library root to move them on A; multiple selected items move together, and B's local
library is not changed.

**Map and token editing.** Map context menus, tags, recents, multilevel management and token editing
target A. Equipped character lights use the token's normal light context-menu controls on B; edits
and resets are saved on A's campaign actor, apply across maps and use A's shared Undo/Redo. No
campaign files or player sheets are replaced on B.

**Saving.** Save (Ctrl+S) waits for completed edits and for A to store them. A new map asks on B for
a name and a folder in A's library. Switching away from an unsaved new host map offers Save, Discard or
Cancel.

**Audio.** Audio library, playback and preparation controls target A. Ambient audio, music and overlay
playback stay on A, but the audio editor and library preview on B download A's track and play it
locally so you can prepare the library from B. A "Downloading audio" popup with an MB counter blocks
the editor until the download finishes.

**Player screen and pointers.** Player monitor choices come from A's screens. `ping.durationMs` and
`laser.trailMs` also govern pings and the laser pointer seen across both PCs.

**Handouts.** Handouts share A's presentation and recent list without replacing B's local recent list;
`handout.recentMax` sets the size of both. Pasted handouts are saved on A. Disconnecting restores B's
own handouts without changing what A shows.

**Transfers.** Asset uploads and downloads show a temporary progress card (direction and MB counter)
at the bottom center of the map view, above the status bar.

**Errors.** Host map-artwork and operation failures appear on B in a **Remote control error** dialog.
Expand the details to read and select the original stack trace, or use **Copy details** to copy the
message and trace without closing the dialog. Repeated identical failures are shown once. Diagnostics
are bounded and sent only after approval; protocol payloads and authentication secrets are not
included.

Workspace failures pause edits without blocking library browsing or local import pickers. Correct the
reported artwork problem on A and reopen the map to republish it. Failed previews can be retried with
the library's Refresh action. Unchanged library polls keep the displayed list.

## Reconnecting and disconnecting

Connection loss pauses host-directed edits. Use **Reconnect** to recover the exact outcome of an
in-flight command instead of replaying it as a new action. Unsent commands are cancelled explicitly.
Expired receipts or a restarted host require resynchronization, and an unconfirmed command is then
reported as uncertain.

**Disconnect** restores B's original local workspace, settings, selections and history; B's local audio
stays stopped.

On A, **Revoke** removes B's access, while **Stop hosting** closes both listeners and ends the session.
After hosting restarts, rediscover A and request approval again. Only the optional manual route needs
newly copied and verified connection details.

## Limits and performance

Session storage has a 1 GiB per-asset limit, a 16 GiB stored-object limit and a 2 GiB staging limit.
Assets use a separate authenticated TLS channel, verified hashes, progress and bounded transfer
concurrency. Library catalogs are bounded and report oversized or inaccessible libraries explicitly
instead of showing an empty list. Browse host shows 128 folders per page and reports an error for very
large folders; enter a narrower absolute host path then.

Each PC renders its own DM view, so B needs enough graphics memory for the active map. A still performs
persistence, imports, image preparation, audio analysis and player rendering; a stronger B does not
offload those jobs.

Initial artwork and library transfers and large imports are the main bandwidth and disk costs.
Unchanged polls reuse accepted state, and library metadata is cached; use Refresh after changing
library files outside the app. Actual LAN latency and throughput depend on the machines, map sizes and
network.

## Compatibility

Compatibility is defined by a remote compatibility version (`RemoteCompatibility.VERSION`), not by an
application-content hash or release number. Different application builds and packaging can connect
when this version and the wire protocol match. A mismatch is rejected before approval, and the error
shows both versions. The version changes only with changes that break remote compatibility; the rule
for developers is in [Architecture](ARCHITECTURE.md).

An optional operation that an older host does not support is reported as an explicit operation error.
For example, an older host rejects an equipped character-light edit instead of accepting it as a
map-only light edit.
