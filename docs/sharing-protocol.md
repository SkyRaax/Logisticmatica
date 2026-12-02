# Logisticmatica sharing protocol v8

Logisticmatica uses a server-authoritative Fabric play protocol. The server owns project membership,
permissions, placement transforms, schematic versions, substitutions and tracked-container state.
The server also owns a visible workflow status for every project.
Clients render and edit Litematica placements, but every shared mutation is validated by the server.

## Connection and transport

Both directions use one versioned envelope:

```text
protocol version | action/event id | request UUID | bounded binary body
```

The payload identifiers are `logisticmatica:sharing_c2s_v1` and
`logisticmatica:sharing_s2c_v1`. Fabric's large-payload registration is used with a 36 MiB envelope
limit; a compressed schematic itself is limited to 32 MiB. Strings and collection sizes are bounded
before allocation.
Server state is capped at 256 projects, 256 non-owner members per project, 65,536 tracked containers
per project and 262,144 globally. These high ceilings are abuse and memory-safety boundaries rather
than ordinary gameplay limits. Container state is no longer embedded in project-directory entries:
subscribed clients receive snapshots and changes in bounded packets, while each
container snapshot remains limited to 256 distinct item types. Upload-time marks have no distance or
loaded-chunk restriction.


On join, the client sends `HELLO`. The server replies with the protocol version, feature mask,
maximum schematic size, mod version and a persistent server UUID. It does not push either directory
as part of the handshake. The project directory is requested only when the Projects screen is opened
or a remembered active project must be restored; the online-player directory is requested only by the
player picker. The UUID namespaces the client's download cache so different servers cannot reuse one
another's project files. Projects without `VIEW` expose only directory metadata; their hash, file size,
substitutions, container counts and non-owner member roster are omitted.

## Messages

Client to server actions:

- `HELLO`, `LIST_PROJECTS`
- `CREATE_PROJECT`, `DOWNLOAD_PROJECT`, `UPDATE_SCHEMATIC`
- `UPDATE_TRANSFORM`, `UPDATE_SUBSTITUTIONS`
- `INVITE`, `RESPOND_INVITE`, `SET_PERMISSIONS`, `REMOVE_MEMBER`
- `DELETE_PROJECT`, `LEAVE_PROJECT`
- `TOGGLE_CONTAINER`, `REFRESH_CONTAINER`, `REMOVE_CONTAINER`
- `LIST_PLAYERS`, `SET_PUBLIC_ACCESS`, `REQUEST_ACCESS`, `RESPOND_ACCESS`
- `SUBSCRIBE_PROJECT`, `UNSUBSCRIBE_PROJECT`, `SET_PROJECT_STATUS`
- `GET_ACTIVITY`, `SET_ASSIGNMENT`, `REMOVE_ASSIGNMENT`, `REPORT_PROGRESS`, `MARK_AREA` (v8)

Server to client events:

- `HELLO`, `PROJECTS`, `PROJECT_CHANGED`, `PROJECT_REMOVED`, `PROJECT_DATA`
- `PLAYERS`
- translated `NOTICE` and `ERROR` responses with bounded formatting arguments
- `CONTAINER_SNAPSHOT`, `CONTAINERS_CHANGED`
- `ACTIVITY` (log and contributions on request), `ACTIVITY_EVENT` (one new log line, v8)

Project updates carry a monotonically increasing revision. Mutations that could overwrite another
editor's placement or schematic state include the expected revision; stale writes are rejected and
only that project's newest authoritative state is returned, at most once per player per second.
Containers use a separate monotonically increasing revision; volatile inventory refreshes therefore
do not invalidate placement edits. Pending changes for the same container are coalesced to its latest
state before transmission. Fabric play packets are ordered, so the client can accept a revision jump;
an over-bound queue is replaced by a fresh chunked snapshot.

## Permissions

Permissions are independent bit flags on each project:

| Capability | Allows |
|---|---|
| `VIEW` | See the accepted project and download its schematic |
| `MOVE` | Change dimension, origin, rotation or mirror |
| `UPDATE_SCHEMATIC` | Replace the shared `.litematic` blob |
| `SUBSTITUTE` | Change the shared block-substitution map |
| `MANAGE_CONTAINERS` | Bind/unbind server-readable containers |
| `INVITE` | Invite online players |
| `MANAGE_PERMISSIONS` | Edit or remove non-owner members |
| `DELETE` | Permanently delete the project |
| `UPDATE_STATUS` | Change the visible project workflow status |
| `MANAGE_ASSIGNMENTS` | Create, edit and remove delivery assignments (v8) |

Viewer, Supplier, Editor and Manager are user-facing convenience presets; the internal `BUILDER`
mask remains stable for wire and stored-data compatibility. These permissions control Logisticmatica
project data only, never physical building, breaking, opening or filling in the Minecraft world.
The UI also exposes every flag individually. The owner has all capabilities. Server operators can
administer projects through the
`logisticmatica.admin` permission node, backed by fabric-permissions-api with operator fallback.
Pending invitees and access requesters receive only project metadata, not the schematic,
substitutions, non-owner member list or container contents.

| Preset | Capabilities |
|---|---|
| Viewer | `VIEW` |
| Supplier | Viewer + `MANAGE_CONTAINERS` |
| Editor | Supplier + `MOVE`, `UPDATE_SCHEMATIC`, `SUBSTITUTE`, `UPDATE_STATUS`, `MANAGE_ASSIGNMENTS` |
| Manager | Editor + `INVITE`, `MANAGE_PERMISSIONS` |
| Owner | Every capability including `DELETE` |

The access-request screen presents these four member presets as an ordered lowest-to-highest scale,
shows the selected preset's cumulative capabilities, and names the requested role before submission.

`MANAGE_PERMISSIONS` and `DELETE` are owner-only grants: only the owner or a server admin may give
them, and a manager cannot change or remove a member who holds either of them.

Every project has one public-access policy:

| Public mode | Anonymous project permissions |
|---|---|
| Hidden (v8) | None; the project is not listed for non-members and its location is not sent |
| Request only | Metadata only; a player may request a role |
| Public Viewer | Viewer |
| Public Supplier | Supplier |
| Public Editor | Editor |

Directory and member labels use Viewer, Supplier and Editor consistently.

Public access never grants invitations, permission management or deletion. Accepted member rights
take precedence over the public preset. Invitations and access requests are distinct persisted
states so either side can cancel or respond without accidentally accepting the other flow.
Container capabilities govern Logisticmatica's shared marks and snapshots only; they never bypass
vanilla interaction rules or a server's claim/protection plugins.

## Schematic validation and storage

Uploads are parsed on the server as compressed NBT with a 256 MiB decompressed-data budget. Accepted
bytes are addressed by SHA-256 and written atomically to:

```text
<world>/data/logisticmatica/projects.json
<world>/data/logisticmatica/schematics/<sha256>.litematic
```

Downloaded bytes are checked against the advertised SHA-256 before the client writes or loads them.
Replacing a schematic writes a new content-addressed blob and changes only the project's hash and
revision; its UUID, transform, members, permissions, substitutions and containers remain intact.
The server package imports only vanilla Minecraft, Fabric and the bundled permissions API; it has no
Litematica or MaLiLib dependency.
`CREATE_PROJECT` also carries the uploader's existing schematic-bound container marks. The server
registers every eligible mark in the project's dimension, regardless of its distance from the
uploader. Loaded positions are canonicalized, validated and given a fresh vanilla inventory
snapshot immediately. Marks in unloaded chunks are registered with an empty server snapshot and
filled authoritatively as soon as their chunk is naturally loaded. Client-provided cached counts are
never trusted; duplicates and invalid loaded positions remain local and are reported as a partial
migration. Container state is streamed separately from directory metadata. The practical ceiling is
65,536 marks per project and 262,144 globally; bounded snapshot chunks prevent large projects from
creating one invalid response. Over-limit uploads are rejected before creation and never truncated.

## Placement and container synchronization

A downloaded placement uses the shared project UUID as its Litematica placement UUID. This provides
a stable mapping across reconnects. Remote transforms and substitutions are applied behind an echo
guard so Litematica events do not bounce the same mutation back to the server. Placements without
`MOVE` are locked locally, while the server still enforces the permission for every packet.
After a successful upload, the uploader's existing placement is rebound in place to the returned
project UUID and authoritative cache file, then activated. The unified Projects screen presents each
server project exactly once beside genuinely local placements and schematics; the source schematic
behind a rebound placement is not exposed as a duplicate row. The active server project is remembered
per server and dimension. Activating an unloaded project downloads and focuses it, while **Unfocus Project**
only clears Logisticmatica's material and container overlays and leaves other Litematica rendering
untouched. Accepted container marks are promoted to project-owned bindings; rejected marks remain
local and are reported as a partial migration. Persisted local snapshots remain the no-server
fallback. Promotion consumes the accepted local binding instead of retaining a hidden copy that could
reappear after Unfocus; owners affected by the older behavior are repaired by matching their original
or content-identical source file. An explicit Export Local Copy action writes an independent, server-named `.litematic` file;
shared cache files and shared placements cannot be uploaded as new projects implicitly.
For an owner, the destructive UI action is **End Sharing**, not deletion of local work. The client
subscribes for one final authoritative container snapshot, the server removes the project and sends
`PROJECT_REMOVED` to the owner and currently active subscribers, and the owner rebinds the existing placement
to its original local schematic when unchanged or to a newly exported authoritative local copy.
Server-owned container bindings become persistent local marks before the subscription is cleared.

For a shared schematic, the normal mark-container hotkey sends a server request instead of creating
a private client mark. The server canonicalizes double chests, requires the player to be in the same
dimension and within eight blocks. This proximity check applies only to a new manual mark, not to
upload-time promotion. A player can subscribe to exactly one active project. Unfocused players receive
no container reads, snapshots, deltas or live project updates. On subscription the server queues an
authoritative snapshot in chunks of at most 16 containers. Across the whole server no more than two
container sync packets are emitted per tick, guarded by a two-millisecond work budget and round-robin
fairness between players. Vanilla block-entity and block-state events enqueue only marked positions
from projects with an authorized active subscriber. This dirty queue coalesces duplicate positions,
is capped at 4,096 entries, processes at most eight positions per tick and shares the existing
750-microsecond scan budget. A rotating fallback still reads at most four registered positions every
four ticks, so missed modded inventory events eventually converge without turning every inventory
change into immediate work. Queue overflow drops new dirty hints safely because the fallback remains
authoritative. Changed contents are coalesced per player and container before transmission. Filled
shulker boxes and bundles
inside a tracked inventory are expanded from their vanilla data components to match Litematica's local
material accounting. Nested traversal is capped by depth and stack-work limits; an over-complex value
keeps the last valid snapshot instead of blocking the server thread.

Each container snapshot includes an authoritative availability state and last-transition timestamp.
The overview distinguishes Pending first scan, Synced, Chunk unloaded, Container missing and Contents
too complex. An unloaded chunk retains both its mark and last authoritative contents. A loaded position
without an inventory first becomes Missing with an empty material contribution; if a later scan still
finds it missing after a five-second grace period, the stale mark is removed and a removal delta is
sent. Too-complex nested contents retain the last valid material snapshot. Switching or clearing focus
unsubscribes and removes that project's projected bindings immediately; returning later starts with a
current snapshot. The container detail screen also exposes a two-step Force Delete action.
`REMOVE_CONTAINER` addresses the exact authoritative key, requires `MANAGE_CONTAINERS`, and has no
distance or loaded-chunk requirement, so a broken or already-removed world block cannot trap a server
mark. Local and orphaned client marks are removed directly. Independently, the client checks at most
64 local marks every five seconds and removes one only after three consecutive checks in a loaded
chunk confirm that it is no longer an inventory. Server projections and unloaded chunks are never
deleted by this client repair loop.

The material list, world highlights, floating content labels and look-at peek follow the explicit
Logisticmatica focus. Shared container totals use the project UUID scope, so authoritative server
snapshots count toward the focused material list exactly like local snapshots. Clearing focus hides
all overlays without deleting server data; removing a shared placement also removes its projected
server bindings locally until the placement is loaded again. The separate container overview screen
retains its explicit All/Focused selector. A global container-visual switch and a persistent toggle
per container control labels, highlights and peek only; hidden containers remain marked, synchronized
and included in material totals.

Container labels default to one narrow vertical list that grows upward. Their screen position and
size are derived from the current-frame camera matrices and perspective clip depth, so FOV changes,
zoom and viewport edges behave like a billboard in 3D space. Panels are allowed to leave the viewport
naturally instead of being clamped to its edge. The maximum visible item rows and the former column
layout remain configurable.
Every project persists one status: Planning, Collecting Materials, Ready to Build, Building, Paused,
Blocked or Completed. The status is visible even in directory metadata, so newcomers know whether
materials are still needed or work should stop before downloading the schematic. Editors can update
it; updates use the normal project revision and are sent only to the actor and currently active
subscribers. Other directory views obtain the current value on their next explicit refresh.

## Tick budgets and persistence backpressure

The server never waits for a client acknowledgement. Client mutations are queued onto the server
thread, validated and answered authoritatively, but pending inbound work is capped at 32 tasks per
player and execution at eight sharing actions per player and tick. Placement transforms are accepted
only from the client's focused shared placement, debounced for four client ticks and limited to one
in-flight mutation until the authoritative response arrives or times out.

Project changes are coalesced by project and delivered with a global budget of four project packets
per tick. Recipients are the actor and authorized players actively subscribed to that project, not all
online players. Container snapshots and deltas use their own stricter budget described above. This
keeps a large or slow subscriber from creating an unbounded packet burst for everyone else.

Persistent project state is marked dirty immediately but captured at most once every 100 server ticks.
The resulting immutable JSON bytes are written and atomically replaced on one daemon writer thread;
while a write is running, only the newest pending image is retained. Server shutdown performs a bounded
final flush. Consequently a frequently changing inventory no longer writes the complete project store
from the server tick that detected each change.

Administrators with the same `logisticmatica.admin` permission used for project administration can run
`/logisticmatica diagnostics`. Its bounded, read-only output reports projects, containers and status
counts; active subscriptions; dirty-queue size, coalescing and drops; dirty/fallback scan totals and
timings; pending snapshots/deltas/actions; emitted sync packets; oldest pending-snapshot and container
transition age; and the asynchronous persistence writer state.

## Activity, assignments and progress (v8)

The server keeps a bounded activity log per project (newest 100 entries) with the actor, a stable
`ActivityType` name and up to 8 short arguments, so clients translate every line in their own
language. Inventory changes in tracked containers are credited to the player who has that container
open; consecutive changes by the same player within 60 seconds merge into one line, and changes that
cancel each other out remove the line. Per-player contribution totals (deposited and taken) are kept
for up to 256 players.

Delivery assignments (at most 64 per project) name an item, an amount and an accepted member. Items
that member puts into a tracked container count towards the assignment automatically; a completed
assignment produces its own log line. The nil UUID in `REMOVE_ASSIGNMENT` clears every completed
assignment.

Clients with the project focused report build and collection progress in per mille
(`REPORT_PROGRESS`); the server stores the latest value with its time and shows it to every member.
`MARK_AREA` marks up to 512 container positions within 64 blocks of the player in one request.

New persisted sections (`assignments`, `contributions`, `activity`, progress fields) are optional on
load: a damaged entry in them is skipped on its own and never costs the project.

## Store safety (v8)

`projects.json` is written atomically off the server thread. On every successful start the file is
copied to `projects.json.bak1` (older copies shift up to `storeBackups`, default 3), and again every
`backupIntervalHours`. When the live file cannot be read it is kept as `projects.json.corrupt-*` and
the newest readable backup is loaded instead. When no backup is readable, the server starts empty and
blocks schematic-file cleanup until an admin runs `/logisticmatica cleanup`, so no data is deleted on
the basis of a damaged store. `/logisticmatica backup list` and `/logisticmatica backup restore <n>`
manage backups; a restore first saves the current state as `projects.json.before-restore-*`.

## Client notifications and persistence

Project detail screens expose per-project notification categories for placement transforms,
schematic replacements, substitutions, workflow status, container marks, live container contents,
access changes and delivery assignments. Container-content messages are disabled by default because the material list
already updates live; if enabled, each message names the exact net added and removed items.
Preferences are local to each client and server UUID. Server updates are compared with the previous
authoritative view and shown as concrete translated activity messages; internal scheduler wording is
not used by Logisticmatica's refresh action.

Persistence boundaries are explicit:

| State | Authority and storage |
|---|---|
| Material/container HUD options and hotkeys | Client `config/logisticmatica.json` |
| Local marks, cached contents and per-container visual visibility | Client per-world `config/logisticmatica/containers_*.json` |
| Local substitutions | Client `config/logisticmatica/substitutions.json` |
| Active shared project and notification preferences | Client `config/logisticmatica/shared/<server-uuid>/` |
| Shared transform, schematic hash, workflow status, substitutions, ACL, requests and authoritative containers | Server `<world>/data/logisticmatica/projects.json` plus schematic blobs |
| Blocks placed in the Minecraft world | The normal server world save, outside Logisticmatica |

Moving, rotating or mirroring a shared placement, changing shared substitutions, replacing its
schematic source and changing its project settings are persisted server-side. Editing a local
`.litematic` file or creative-build source does not silently overwrite a shared schematic: the owner
must deliberately use **Replace from Placement**, which keeps the project UUID, transform, ACL,
substitutions and containers while replacing the authoritative file.

## Compatibility

Protocol changes that break message layout must increment `ShareProtocol.VERSION`. A client and
server with different protocol versions reject sharing while leaving all non-sharing client features
usable. The stable `_v1` payload identifiers are transport channel names; compatibility is decided by
the version field inside every envelope.
